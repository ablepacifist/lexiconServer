package lexicon.logic;

import com.fasterxml.jackson.databind.ObjectMapper;
import lexicon.data.HSQLLightingDatabase;
import lexicon.data.IMediaDatabase;
import lexicon.object.LightColor;
import lexicon.object.LightCommand;
import lexicon.object.LightScene;
import lexicon.object.LightShowMode;
import lexicon.object.LightShowSettings;
import lexicon.object.MediaFile;
import lexicon.object.Permission;
import lexicon.object.SoundTimeline;
import lexicon.object.SyncDevice;
import lexicon.service.GameLightFeed;
import lexicon.service.LightMqttClient;
import lexicon.service.LightUpdateBroadcaster;
import lexicon.service.MediaLightReader;
import lexicon.service.PictureColors;
import lexicon.service.PlaybackTracker;
import lexicon.service.TapoLightDriver;
import lexicon.service.ZigbeeLightDriver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Moving lights, on a color lamp and a white-only bulb, with the clock in the test's hands. */
class LightShowManagerTest {

    private static final int ADMIN_ID = 1;
    private static final int PLAYER_ID = 2;
    private static final String LAMP = "home/lights/lamp/set";
    private static final String WHITE_BULB = "zigbee2mqtt/0xa/set";
    private static final List<LightColor> RED_AND_GREEN =
            List.of(new LightColor(0, 100, 100), new LightColor(120, 100, 100));

    private HSQLLightingDatabase database;
    private LightMqttClient mqttClient;
    private MediaLightReader mediaReader;
    private GameLightFeed gameFeed;
    private LightingManager lighting;
    private LightShowManager manager;
    private int sceneId;

    @BeforeEach
    void setUp() throws Exception {
        database = new HSQLLightingDatabase();
        database.initializeSchema();
        mqttClient = mock(LightMqttClient.class);
        when(mqttClient.isConnected()).thenReturn(true);
        PermissionManagerService permissionManager = mock(PermissionManagerService.class);
        when(permissionManager.hasPermission(ADMIN_ID, Permission.MANAGE_LIGHTS)).thenReturn(true);
        lighting = new LightingManager(database, permissionManager, mqttClient, mock(LightUpdateBroadcaster.class),
                List.of(new TapoLightDriver(), new ZigbeeLightDriver()));
        mediaReader = mock(MediaLightReader.class);
        gameFeed = new GameLightFeed();
        IMediaDatabase mediaDatabase = mock(IMediaDatabase.class);
        MediaFile song = new MediaFile();
        song.setTitle("A song");
        when(mediaDatabase.getMediaFile(7)).thenReturn(song);
        ScheduledExecutorService clock = mock(ScheduledExecutorService.class);
        doReturn(mock(ScheduledFuture.class)).when(clock).scheduleAtFixedRate(any(), anyLong(), anyLong(), any());
        PlaybackTracker playbackTracker = new PlaybackTracker(mediaDatabase);
        manager = new LightShowManager(lighting, database, mediaReader, playbackTracker, gameFeed,
                List.of(playbackTracker, gameFeed), clock);
        lighting.start();
        receive("home/lights/lamp/state",
                "{\"reachable\":true,\"on\":true,\"brightness\":30,\"hs\":[200,80],\"color_temp\":0}");
        receive("zigbee2mqtt/bridge/devices", "[{\"ieee_address\":\"0xa\",\"friendly_name\":\"0xa\",\"definition\":"
                + "{\"vendor\":\"Philips\",\"exposes\":[{\"type\":\"light\",\"features\":[{\"name\":\"brightness\"}]}]}}]");
        receive("zigbee2mqtt/0xa", "{\"state\":\"OFF\",\"brightness\":254}");
        clearInvocations(mqttClient);
        sceneId = (int) manager.saveScene(ADMIN_ID, "Test", RED_AND_GREEN, 10.0).get("sceneId");
    }

    @AfterEach
    void tearDown() {
        database.getDevices().forEach(device -> database.deleteDevice(device.id()));
        database.deleteScene(sceneId);
    }

    private void receive(String topic, String payload) throws Exception {
        lighting.onMessage(topic, new ObjectMapper().readTree(payload));
    }

    private static LightShowSettings settings(LightShowMode mode, Integer sceneId) {
        String deviceId = switch (mode) {
            case SCENE -> null;
            case PLAYBACK -> "lexi";
            case GAME -> "game-alison";
        };
        return new LightShowSettings(mode, sceneId, deviceId, "all", null, null, null);
    }

    private static LightShowSettings following(String deviceId) {
        return new LightShowSettings(LightShowMode.PLAYBACK, null, deviceId, "all", null, null, null);
    }

    @SuppressWarnings("unchecked")
    private SyncDevice device(String id) {
        return ((List<SyncDevice>) lighting.listLights(ADMIN_ID).get("syncDevices")).stream()
                .filter(device -> device.id().equals(id)).findFirst().orElseThrow();
    }

    private void start(LightShowSettings settings) {
        assertEquals(200, manager.startShow(ADMIN_ID, settings, null).get("status"));
        clearInvocations(mqttClient);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> framesFor(String topic) {
        ArgumentCaptor<Object> payloads = ArgumentCaptor.forClass(Object.class);
        verify(mqttClient, atLeast(0)).publishFrame(eq(topic), payloads.capture());
        return payloads.getAllValues().stream().map(payload -> (Map<String, Object>) payload).toList();
    }

    private Map<String, Object> lastFrameFor(String topic) {
        List<Map<String, Object>> frames = framesFor(topic);
        return frames.get(frames.size() - 1);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> show() {
        return (Map<String, Object>) lighting.listLights(ADMIN_ID).get("show");
    }

    @Test
    void onlyAnAdminMayDoAnything() {
        for (Map<String, Object> response : List.of(
                manager.saveScene(PLAYER_ID, "x", RED_AND_GREEN, 5.0),
                manager.updateScene(PLAYER_ID, sceneId, "x", RED_AND_GREEN, 5.0),
                manager.deleteScene(PLAYER_ID, sceneId), manager.applyScene(PLAYER_ID, sceneId),
                manager.startShow(PLAYER_ID, settings(LightShowMode.SCENE, sceneId), null), manager.stopShow(PLAYER_ID),
                manager.reportPlayback(PLAYER_ID, "phone", "Phone", 7, 0, true))) {
            assertEquals(403, response.get("status"));
        }
        assertNull(show());
    }

    @Test
    void theStarterScenesAreThereAndAreNotAddedTwice() {
        List<String> names = database.getScenes().stream().map(LightScene::name).toList();
        assertTrue(names.containsAll(List.of("Rainbow", "Sunset", "Ocean", "Northern lights", "Fireplace", "Party")));
        database.initializeSchema();
        assertEquals(names, database.getScenes().stream().map(LightScene::name).toList());
    }

    @Test
    void aSceneFadesByItselfAndWhiteBulbsMoveAlong() {
        start(settings(LightShowMode.SCENE, sceneId));
        for (long now = 1_000_000; now <= 1_010_000; now += 50) {
            manager.tick(now);
        }
        List<Map<String, Object>> lamp = framesFor(LAMP);
        assertEquals(0, lamp.get(0).get("hue"));
        assertEquals(120, lamp.get(lamp.size() - 1).get("hue"));
        for (int step = 1; step < lamp.size(); step++) {
            int change = (int) lamp.get(step).get("hue") - (int) lamp.get(step - 1).get("hue");
            assertTrue(change > 0 && change <= 7, "jumped " + change + " degrees");
        }
        assertTrue(lamp.size() >= 19 && lamp.size() <= 21, lamp.size() + " steps in 10 seconds");
        // The white bulb is one color ahead: from bright green to darker red
        List<Map<String, Object>> white = framesFor(WHITE_BULB);
        assertFalse(white.get(0).containsKey("color"));
        assertTrue((int) white.get(0).get("brightness") > (int) white.get(white.size() - 1).get("brightness") + 80);
    }

    @Test
    void speedAndBrightnessChangeWithoutStartingOver() {
        start(settings(LightShowMode.SCENE, sceneId));
        manager.tick(1_000_000);
        manager.tick(1_005_000);
        assertEquals(60, lastFrameFor(LAMP).get("hue"));
        manager.startShow(
                ADMIN_ID, new LightShowSettings(LightShowMode.SCENE, sceneId, null, "all", 50, 5.0, 0), null);
        manager.tick(1_006_000);
        assertEquals(84, lastFrameFor(LAMP).get("hue"));
        assertEquals(50, lastFrameFor(LAMP).get("brightness"));

        manager.startShow(ADMIN_ID, settings(LightShowMode.PLAYBACK, null), null);
        assertEquals(50, show().get("brightness"));
        manager.stopShow(ADMIN_ID);
        manager.startShow(ADMIN_ID, settings(LightShowMode.SCENE, sceneId), null);
        assertEquals(100, show().get("brightness"));
        assertEquals(10.0, show().get("secondsPerColor"));
    }

    @Test
    void everyDeviceKeepsItsOwnTiming() {
        manager.startShow(ADMIN_ID, new LightShowSettings(
                LightShowMode.PLAYBACK, null, "lexi", "all", null, null, 300), null);
        manager.startShow(ADMIN_ID, following("phone"), "Phone");
        assertEquals(0, show().get("timingMillis"));
        manager.startShow(ADMIN_ID, settings(LightShowMode.PLAYBACK, null), null);
        assertEquals(300, show().get("timingMillis"));
    }

    @Test
    void stoppingPutsEveryLightBack() {
        start(settings(LightShowMode.SCENE, sceneId));
        manager.tick(1_000_000);
        assertEquals(200, manager.stopShow(ADMIN_ID).get("status"));
        ArgumentCaptor<Object> lamp = ArgumentCaptor.forClass(Object.class);
        verify(mqttClient).publish(eq(LAMP), lamp.capture());
        assertTrue(((Map<?, ?>) lamp.getValue()).entrySet().containsAll(
                Map.of("power", true, "brightness", 30, "hue", 200, "saturation", 80).entrySet()));
        verify(mqttClient).publish(WHITE_BULB, Map.of("state", "OFF"));
        assertNull(show());
        clearInvocations(mqttClient);
        manager.tick(1_001_000);
        verify(mqttClient, never()).publishFrame(anyString(), any());
    }

    @Test
    void aTapOrLexisVoiceEndsTheShow() throws Exception {
        start(settings(LightShowMode.SCENE, sceneId));
        lighting.setGroup(ADMIN_ID, "all", new LightCommand(false, null, null, null, null, null));
        assertNull(show());
        verify(mqttClient, times(2)).publish(anyString(), any());

        manager.startShow(ADMIN_ID, settings(LightShowMode.SCENE, sceneId), null);
        assertNotNull(show());
        receive(LAMP, "{\"cid\":\"1\",\"power\":false}");
        assertNull(show());
    }

    @Test
    void musicPulsesTheBrightnessWhileTheColorDrifts() {
        float[] loudThenQuiet = new float[100];
        Arrays.fill(loudThenQuiet, 0, 50, 1f);
        int[] fourBeatsAtTwoSeconds = new int[100];
        Arrays.fill(fourBeatsAtTwoSeconds, 50, 100, 4);
        SoundTimeline timeline = new SoundTimeline(loudThenQuiet, loudThenQuiet, fourBeatsAtTwoSeconds);
        when(mediaReader.soundAt(eq(7), anyLong()))
                .thenAnswer(call -> new MediaLightReader.Sound(timeline, call.<Long>getArgument(1)));
        start(settings(LightShowMode.PLAYBACK, sceneId));
        long now = System.currentTimeMillis();
        manager.tick(now);
        assertEquals(30, lastFrameFor(LAMP).get("brightness")); // resting: nothing plays yet
        assertNull(device("lexi").playing());

        manager.reportPlayback(ADMIN_ID, "lexi", "Lexi Pi", 7, 0.5, true);
        assertEquals("A song", device("lexi").playing());
        manager.tick(now + 250);
        assertEquals(100, lastFrameFor(LAMP).get("brightness"));
        assertEquals(0, lastFrameFor(LAMP).get("hue"));
        manager.tick(now + 2_500);
        assertEquals(60, lastFrameFor(LAMP).get("hue")); // half of a color step, so no jump
        assertEquals(4, lastFrameFor(LAMP).get("brightness"));
        assertEquals(20, lastFrameFor(WHITE_BULB).get("brightness")); // of 254
        manager.tick(now + 4_500);
        assertEquals(30, lastFrameFor(LAMP).get("brightness")); // the song is over

        manager.reportPlayback(ADMIN_ID, "lexi", "Lexi Pi", 7, 3, false);
        assertNull(device("lexi").playing());
    }

    @Test
    void theLightsOnlyFollowTheChosenDevice() {
        when(mediaReader.soundAt(anyInt(), anyLong())).thenReturn(new MediaLightReader.Sound(
                new SoundTimeline(new float[] {1}, new float[] {1}, new int[] {0}), 0));
        assertEquals(409, manager.startShow(ADMIN_ID, following("phone"), null).get("status"));
        assertEquals(409, manager.startShow(ADMIN_ID, settings(LightShowMode.GAME, null), null).get("status"));
        assertThrows(IllegalArgumentException.class, () -> following(null));
        assertThrows(IllegalArgumentException.class, () -> manager.startShow(ADMIN_ID, following("phone"), " "));

        assertEquals(200, manager.startShow(ADMIN_ID, following("phone"), "Phone").get("status"));
        assertEquals("phone", show().get("deviceId"));
        long now = System.currentTimeMillis();
        manager.reportPlayback(ADMIN_ID, "lexi", "Lexi Pi", 7, 0, true);
        manager.tick(now);
        assertEquals(30, lastFrameFor(LAMP).get("brightness"));
        manager.reportPlayback(ADMIN_ID, "phone", "Phone", 7, 0, true);
        manager.tick(now + 250);
        assertEquals(100, lastFrameFor(LAMP).get("brightness"));
    }

    @Test
    void aVideoLendsTheLightsItsColors() {
        when(mediaReader.soundAt(anyInt(), anyLong())).thenReturn(new MediaLightReader.Sound(
                new SoundTimeline(new float[] {1}, new float[] {1}, new int[] {0}), 0));
        when(mediaReader.pictureAt(eq(7), anyLong())).thenReturn(
                new LightColor[] {new LightColor(210, 90, 80), new LightColor(30, 90, 80)});
        start(settings(LightShowMode.PLAYBACK, null));
        manager.reportPlayback(ADMIN_ID, "lexi", "Lexi Pi", 7, 0, true);
        manager.tick(System.currentTimeMillis());
        assertEquals(Map.of("frame", true, "hue", 210, "saturation", 90, "brightness", 80), lastFrameFor(LAMP));
    }

    @Test
    void aGameIsOnlyWatchedWhileTheLightsFollowIt() {
        List<String> told = new ArrayList<>();
        assertFalse(device("game-alison").available());
        gameFeed.connect("pc", "Alison", told::add);
        assertTrue(device("game-alison").available());
        List<String> otherPcTold = new ArrayList<>();
        gameFeed.connect("other", "Laptop", otherPcTold::add);
        start(settings(LightShowMode.GAME, null));
        byte[] redScreen = new byte[1 + PictureColors.BYTES];
        redScreen[0] = (byte) 255;
        for (int pixel = 1; pixel < redScreen.length; pixel += 3) {
            redScreen[pixel] = (byte) 255;
        }
        gameFeed.receive("pc", redScreen, 1_000_000);
        gameFeed.receive("other", new byte[1 + PictureColors.BYTES], 1_000_000);
        manager.tick(1_000_000);
        assertEquals(Map.of("frame", true, "hue", 0, "saturation", 100, "brightness", 100), lastFrameFor(LAMP));
        manager.tick(1_010_000); // the PC went quiet
        assertEquals(30, lastFrameFor(LAMP).get("brightness"));
        manager.stopShow(ADMIN_ID);
        assertEquals(List.of("stop", "start", "stop"), told);
        assertEquals(List.of("stop"), otherPcTold);
        assertThrows(IllegalArgumentException.class, () -> gameFeed.receive("pc", new byte[5], 0));
    }

    @Test
    void aSavedLookBringsTheLightsBack() throws Exception {
        int lookId = (int) manager.saveScene(ADMIN_ID, "Evening", null, null).get("sceneId");
        try {
            receive("home/lights/lamp/state",
                    "{\"reachable\":true,\"on\":true,\"brightness\":90,\"hs\":[0,100],\"color_temp\":0}");
            clearInvocations(mqttClient);
            assertEquals(200, manager.applyScene(ADMIN_ID, lookId).get("status"));
            ArgumentCaptor<Object> lamp = ArgumentCaptor.forClass(Object.class);
            verify(mqttClient).publish(eq(LAMP), lamp.capture());
            assertEquals(200, ((Map<?, ?>) lamp.getValue()).get("hue"));
            assertEquals(404, manager.startShow(ADMIN_ID, settings(LightShowMode.SCENE, lookId), null).get("status"));
            assertEquals(404, manager.applyScene(ADMIN_ID, sceneId).get("status"));
        } finally {
            manager.deleteScene(ADMIN_ID, lookId);
        }
    }

    @Test
    void aSceneNeedsANameAndColors() {
        assertThrows(IllegalArgumentException.class, () -> manager.saveScene(ADMIN_ID, " ", RED_AND_GREEN, 5.0));
        assertThrows(IllegalArgumentException.class,
                () -> manager.saveScene(ADMIN_ID, "One", RED_AND_GREEN.subList(0, 1), 5.0));
        assertThrows(IllegalArgumentException.class, () -> manager.saveScene(ADMIN_ID, "Fast", RED_AND_GREEN, 0.1));
        assertEquals(404, manager.updateScene(ADMIN_ID, -1, "x", RED_AND_GREEN, 5.0).get("status"));
        assertEquals(200, manager.updateScene(ADMIN_ID, sceneId, "Slower", RED_AND_GREEN, 60.0).get("status"));
        assertTrue(database.getScenes().stream().anyMatch(scene -> scene.name().equals("Slower")
                && scene.secondsPerColor() == 60 && scene.colors().equals(RED_AND_GREEN)));
    }
}
