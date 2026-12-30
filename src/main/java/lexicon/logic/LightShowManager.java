package lexicon.logic;

import jakarta.annotation.PreDestroy;
import lexicon.data.ILightingDatabase;
import lexicon.object.LightColor;
import lexicon.object.LightCommand;
import lexicon.object.LightDevice;
import lexicon.object.LightScene;
import lexicon.object.LightShowMode;
import lexicon.object.LightShowSettings;
import lexicon.object.LightState;
import lexicon.object.SyncDevice;
import lexicon.service.GameLightFeed;
import lexicon.service.MediaLightReader;
import lexicon.service.PlaybackTracker;
import lexicon.service.SyncSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static lexicon.logic.LightingManager.result;

/** Runs one show at a time. Shares the {@link LightingManager}'s lock, so a show and a tap never mix. */
@Service
public class LightShowManager implements LightShowManagerService, LightingManager.ShowControl {

    private static final Logger log = LoggerFactory.getLogger(LightShowManager.class);
    private static final int TICK_MILLIS = 50;
    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_DEVICE_LENGTH = 64;
    private static final int MAX_COLORS = 12;
    private static final double DEFAULT_SECONDS_PER_COLOR = 5;
    /** Every hue once, for music without a chosen scene. */
    private static final List<LightColor> ALL_HUES = IntStream.range(0, 9)
            .mapToObj(step -> new LightColor(step * 80 % 360, 100, 100)).toList();

    private final LightingManager lighting;
    private final ILightingDatabase database;
    private final MediaLightReader mediaReader;
    private final GameLightFeed gameFeed;
    private final PlaybackTracker playbackTracker;
    private final List<SyncSource> syncSources;
    private final ScheduledExecutorService clock;

    private final Map<Integer, LightScene> scenes = new LinkedHashMap<>();
    private LightShow show;
    private ScheduledFuture<?> ticking;
    /** The timing makes up for a device's speakers, so the next show that follows it starts with it too. */
    private final Map<String, Integer> timingMillisByDevice = new HashMap<>();
    private volatile List<SyncDevice> lastDescribedDevices = List.of();
    private final Map<Integer, LightState> statesBeforeShow = new HashMap<>();
    private final Map<Integer, LightCommand> lastSent = new HashMap<>();
    private final Map<Integer, Long> lastSentAt = new HashMap<>();

    @Autowired
    public LightShowManager(LightingManager lighting, ILightingDatabase database, MediaLightReader mediaReader,
                            PlaybackTracker playbackTracker, GameLightFeed gameFeed, List<SyncSource> syncSources) {
        this(lighting, database, mediaReader, playbackTracker, gameFeed, syncSources,
                Executors.newSingleThreadScheduledExecutor(task -> {
                    Thread thread = new Thread(task, "light-show");
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    LightShowManager(LightingManager lighting, ILightingDatabase database, MediaLightReader mediaReader,
                     PlaybackTracker playbackTracker, GameLightFeed gameFeed, List<SyncSource> syncSources,
                     ScheduledExecutorService clock) {
        this.clock = clock;
        this.lighting = lighting;
        this.database = database;
        this.mediaReader = mediaReader;
        this.playbackTracker = playbackTracker;
        this.gameFeed = gameFeed;
        this.syncSources = syncSources;
        database.getScenes().forEach(scene -> scenes.put(scene.id(), scene));
        gameFeed.onConnectionChange(lighting::broadcastLights);
        lighting.attach(this);
    }

    @Override
    public Map<String, Object> describe() {
        Map<String, Object> description = new HashMap<>();
        description.put("scenes", List.copyOf(scenes.values()));
        description.put("syncDevices", syncDevices());
        if (show != null) {
            LightShowSettings settings = show.settings;
            Map<String, Object> running = new LinkedHashMap<>();
            running.put("mode", settings.mode());
            running.put("sceneId", settings.sceneId());
            running.put("deviceId", settings.deviceId());
            running.put("groupName", settings.groupName());
            running.put("brightness", settings.brightness());
            running.put("secondsPerColor", settings.secondsPerColor());
            running.put("timingMillis", settings.timingMillis());
            description.put("show", running);
        }
        return description;
    }

    @Override
    public Map<String, Object> saveScene(int playerId, String name, List<LightColor> colors, Double secondsPerColor) {
        return change(playerId, () -> {
            LightScene scene = database.insertScene(sceneFrom(0, name, colors, secondsPerColor, null));
            scenes.put(scene.id(), scene);
            Map<String, Object> response = result(201, "Scene saved.");
            response.put("sceneId", scene.id());
            return response;
        });
    }

    @Override
    public Map<String, Object> updateScene(int playerId, int sceneId, String name, List<LightColor> colors,
                                           Double secondsPerColor) {
        return change(playerId, () -> {
            LightScene existing = scenes.get(sceneId);
            if (existing == null) {
                return result(404, "Scene not found.");
            }
            LightScene updated = sceneFrom(sceneId, name, colors, secondsPerColor, existing);
            database.updateScene(updated);
            scenes.put(sceneId, updated);
            if (show != null && Objects.equals(show.settings.sceneId(), sceneId)) {
                stopAndRestore();
            }
            return result(200, "Scene saved.");
        });
    }

    @Override
    public Map<String, Object> deleteScene(int playerId, int sceneId) {
        return change(playerId, () -> {
            if (!scenes.containsKey(sceneId)) {
                return result(404, "Scene not found.");
            }
            if (show != null && Objects.equals(show.settings.sceneId(), sceneId)) {
                stopAndRestore();
            }
            database.deleteScene(sceneId);
            scenes.remove(sceneId);
            return result(200, "Scene deleted.");
        });
    }

    @Override
    public Map<String, Object> applyScene(int playerId, int sceneId) {
        return change(playerId, () -> {
            LightScene scene = scenes.get(sceneId);
            if (scene == null || scene.savedLights() == null) {
                return result(404, "Scene not found.");
            }
            stop();
            return lighting.restore(scene.savedLights());
        });
    }

    @Override
    public Map<String, Object> startShow(int playerId, LightShowSettings wanted, String deviceName) {
        return change(playerId, () -> {
            LightScene scene = scenes.get(wanted.sceneId());
            boolean needsScene = wanted.mode() == LightShowMode.SCENE || wanted.sceneId() != null;
            if (needsScene && (scene == null || scene.colors() == null)) {
                return result(404, "Scene not found.");
            }
            SyncSource source = null;
            if (wanted.mode() != LightShowMode.SCENE) {
                if (wanted.mode() == LightShowMode.PLAYBACK && deviceName != null) {
                    requireDevice(wanted.deviceId(), deviceName);
                    playbackTracker.introduce(wanted.deviceId(), deviceName, System.currentTimeMillis());
                }
                source = sourceOf(wanted);
                if (source == null) {
                    return result(409, "That device isn't connected.");
                }
            }
            LightShowSettings settings = wanted.withDefaults(show == null ? 100 : show.settings.brightness(),
                    scene == null ? DEFAULT_SECONDS_PER_COLOR : scene.secondsPerColor(),
                    timingMillisByDevice.getOrDefault(wanted.deviceId(), 0));
            List<LightDevice> lights = lighting.membersOf(settings.groupName());
            if (lights.stream().noneMatch(lighting::isReachable)) {
                return result(409, "None of those lights can be reached.");
            }
            timingMillisByDevice.put(settings.deviceId(), settings.timingMillis());
            if (show != null && isSameShow(show.settings, settings)) {
                show.settings = settings;
                return result(200, "OK");
            }
            Map<Integer, LightState> before = lighting.statesOf(lights);
            before.putAll(statesBeforeShow); // from the show this one replaces, not that show's colors
            if (show != null) {
                List<Integer> members = lights.stream().map(LightDevice::id).toList();
                Map<Integer, LightState> leftBehind = new HashMap<>(statesBeforeShow);
                leftBehind.keySet().removeAll(members);
                before.keySet().retainAll(members);
                stop();
                lighting.restore(leftBehind);
            }
            statesBeforeShow.putAll(before);
            List<LightColor> colors = scene == null ? ALL_HUES : scene.colors();
            show = switch (settings.mode()) {
                case SCENE -> new LightShow.Scene(settings, colors);
                case PLAYBACK -> new LightShow.Playback(settings, colors, source, mediaReader);
                case GAME -> new LightShow.Game(settings, gameFeed);
            };
            gameFeed.setWanted(settings.mode() == LightShowMode.GAME ? settings.deviceId() : null);
            ticking = clock.scheduleAtFixedRate(this::tickSafely, 0, TICK_MILLIS, TimeUnit.MILLISECONDS);
            return result(200, "OK");
        });
    }

    private static boolean isSameShow(LightShowSettings running, LightShowSettings wanted) {
        return running.mode() == wanted.mode() && Objects.equals(running.sceneId(), wanted.sceneId())
                && Objects.equals(running.deviceId(), wanted.deviceId())
                && running.groupName().equalsIgnoreCase(wanted.groupName());
    }

    private List<SyncDevice> syncDevices() {
        long nowMillis = System.currentTimeMillis();
        return syncSources.stream().flatMap(source -> source.devices(nowMillis).stream()).toList();
    }

    /** Where the wanted device can be followed, or null when it isn't there. */
    private SyncSource sourceOf(LightShowSettings wanted) {
        return syncSources.stream().filter(source -> source.devices(System.currentTimeMillis()).stream()
                .anyMatch(device -> device.id().equals(wanted.deviceId()) && device.mode() == wanted.mode()
                        && device.available())).findFirst().orElse(null);
    }

    private static void requireDevice(String deviceId, String deviceName) {
        if (deviceId == null || deviceId.isBlank() || deviceId.length() > MAX_DEVICE_LENGTH
                || deviceName == null || deviceName.isBlank() || deviceName.length() > MAX_DEVICE_LENGTH) {
            throw new IllegalArgumentException("A device needs an id and a name.");
        }
    }

    /** Tells open pages when a device plays something else, also when it stopped without saying so. */
    @Scheduled(fixedDelay = 5_000)
    public void broadcastDeviceChanges() {
        List<SyncDevice> devices = syncDevices();
        if (!devices.equals(lastDescribedDevices)) {
            lastDescribedDevices = devices;
            lighting.broadcastLights();
        }
    }

    @Override
    public Map<String, Object> stopShow(int playerId) {
        return change(playerId, () -> {
            stopAndRestore();
            return result(200, "OK");
        });
    }

    @Override
    public Map<String, Object> reportPlayback(int playerId, String deviceId, String deviceName, int mediaId,
                                              double positionSeconds, boolean playing) {
        return lighting.asAdmin(playerId, () -> {
            requireDevice(deviceId, deviceName);
            if (!(positionSeconds >= 0 && positionSeconds < 1_000_000)) {
                throw new IllegalArgumentException("Not a place in a song or video.");
            }
            playbackTracker.report(deviceId, deviceName, mediaId, positionSeconds, playing,
                    System.currentTimeMillis());
            broadcastDeviceChanges();
            return result(200, "OK");
        });
    }

    /** A show also ends when someone takes over one of its lights by hand; the other lights stay as they are. */
    @Override
    public void lightsTaken(List<LightDevice> lights) {
        if (show != null && lighting.membersOf(show.settings.groupName()).stream().anyMatch(lights::contains)) {
            stop();
            lighting.broadcastLights();
        }
    }

    private void tickSafely() {
        try {
            tick(System.currentTimeMillis());
        } catch (RuntimeException e) {
            log.warn("A step of the light show failed: {}", e.toString()); // thrown on, it would end the show
        }
    }

    void tick(long nowMillis) {
        synchronized (lighting) {
            if (show == null) {
                return;
            }
            List<LightDevice> lights = lighting.membersOf(show.settings.groupName());
            for (int index = 0; index < lights.size(); index++) {
                LightDevice light = lights.get(index);
                if (!lighting.isReachable(light)
                        || nowMillis - lastSentAt.getOrDefault(light.id(), 0L) < show.frameMillis()) {
                    continue;
                }
                LightColor color = show.colorFor(index, light.supportsColor(), nowMillis)
                        .dimmedTo(show.settings.brightness() / 100.0);
                LightCommand command = new LightCommand(null, color.brightness(),
                        light.supportsColor() ? color.hue() : null, light.supportsColor() ? color.saturation() : null,
                        null, show.transitionSeconds());
                lastSentAt.put(light.id(), nowMillis);
                if (!command.equals(lastSent.put(light.id(), command))) {
                    lighting.sendFrame(light, command);
                }
            }
        }
    }

    private void stop() {
        if (show != null) {
            ticking.cancel(false);
            show = null;
            statesBeforeShow.clear();
            lastSent.clear();
            lastSentAt.clear();
            gameFeed.setWanted(null);
        }
    }

    private void stopAndRestore() {
        Map<Integer, LightState> before = new HashMap<>(statesBeforeShow);
        stop();
        lighting.restore(before);
    }

    @PreDestroy
    public void shutDown() {
        clock.shutdownNow();
    }

    private Map<String, Object> change(int playerId, Supplier<Map<String, Object>> action) {
        return lighting.asAdmin(playerId, () -> {
            synchronized (lighting) {
                Map<String, Object> response = action.get();
                lighting.broadcastLights();
                return response;
            }
        });
    }

    private LightScene sceneFrom(int id, String name, List<LightColor> colors, Double secondsPerColor,
                                 LightScene existing) {
        String newName = name == null ? "" : name.trim();
        if (newName.isEmpty() || newName.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("Give the scene a name of up to " + MAX_NAME_LENGTH + " characters.");
        }
        if (colors == null) {
            return LightScene.still(id, newName, existing != null && existing.savedLights() != null
                    ? existing.savedLights() : lighting.statesOf(lighting.membersOf(LightingManagerService.ALL_LIGHTS)));
        }
        if (colors.size() < 2 || colors.size() > MAX_COLORS || colors.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Choose 2 to " + MAX_COLORS + " colors.");
        }
        if (secondsPerColor == null || !(secondsPerColor >= 1 && secondsPerColor <= 600)) {
            throw new IllegalArgumentException("Seconds per color must be from 1 to 600.");
        }
        return LightScene.moving(id, newName, secondsPerColor, colors);
    }
}
