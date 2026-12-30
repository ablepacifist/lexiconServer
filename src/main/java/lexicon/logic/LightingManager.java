package lexicon.logic;

import com.fasterxml.jackson.databind.JsonNode;
import lexicon.data.ILightingDatabase;
import lexicon.object.LightCommand;
import lexicon.object.LightDevice;
import lexicon.object.LightReport;
import lexicon.object.LightState;
import lexicon.object.Permission;
import lexicon.service.LightDriver;
import lexicon.service.LightDriver.OutgoingMessage;
import lexicon.service.LightMqttClient;
import lexicon.service.LightUpdateBroadcaster;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class LightingManager implements LightingManagerService {

    private static final Logger log = LoggerFactory.getLogger(LightingManager.class);
    private static final int PAIRING_SECONDS = 240;
    private static final int MAX_NAME_LENGTH = 100;
    /** A group is addressed by its name in the URL, and Spring's firewall refuses these there. */
    private static final Pattern NOT_ALLOWED_IN_A_URL = Pattern.compile("[/\\\\%;]");

    private final ILightingDatabase database;
    private final PermissionManagerService permissionManager;
    private final LightMqttClient mqttClient;
    private final LightUpdateBroadcaster broadcaster;
    private final Map<String, LightDriver> driversByType;

    private final Map<Integer, LightDevice> devices = new LinkedHashMap<>();
    private final Map<Integer, LightState> states = new HashMap<>();
    private final Map<Integer, Boolean> reachable = new HashMap<>();
    private ShowControl showControl;

    /** How the lights that move by themselves hear about the rest. Called with this manager locked. */
    interface ShowControl {
        /** Someone set these lights by hand, so a show must let go of them. */
        void lightsTaken(List<LightDevice> lights);

        /** What the Lights page needs to know about scenes and the running show. */
        Map<String, Object> describe();
    }

    public LightingManager(ILightingDatabase database, PermissionManagerService permissionManager,
                           LightMqttClient mqttClient, LightUpdateBroadcaster broadcaster, List<LightDriver> drivers) {
        this.database = database;
        this.permissionManager = permissionManager;
        this.mqttClient = mqttClient;
        this.broadcaster = broadcaster;
        this.driversByType = drivers.stream().collect(Collectors.toMap(LightDriver::type, Function.identity()));
    }

    void attach(ShowControl control) {
        showControl = control;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        synchronized (this) {
            database.getDevices().forEach(device -> devices.put(device.id(), device));
        }
        List<String> topics = driversByType.values().stream()
                .flatMap(driver -> driver.subscriptions().stream()).toList();
        mqttClient.start(topics, this::onMessage, this::onConnectionChange);
    }

    synchronized void onMessage(String topic, JsonNode payload) {
        boolean changed = false;
        for (LightDriver driver : driversByType.values()) {
            for (LightReport report : driver.read(topic, payload)) {
                changed |= apply(driver, report);
            }
            LightDevice commanded = findByAddress(driver.type(), driver.commandedElsewhere(topic));
            if (commanded != null) {
                showControl.lightsTaken(List.of(commanded));
            }
        }
        if (changed) {
            broadcastLights();
        }
    }

    private synchronized void onConnectionChange() {
        if (mqttClient.isConnected()) {
            // Anything may have been switched while we were away
            devices.values().forEach(device ->
                    publishAll(driversByType.get(device.type()).requestState(device.address())));
        }
        broadcastLights();
    }

    private boolean apply(LightDriver driver, LightReport report) {
        LightDevice device = findByAddress(driver.type(), report.address());
        boolean changed = false;
        if (device == null) {
            if (report.supportsColor() == null) {
                return false; // not enough to introduce a light, e.g. one that was just removed
            }
            device = database.insertDevice(new LightDevice(0, driver.type(), report.address(),
                    unusedName(report.suggestedName()), null, report.supportsColor(), report.supportsColorTemperature()));
            devices.put(device.id(), device);
            log.info("New {} light: {}", driver.type(), device.name());
            publishAll(driver.requestState(device.address()));
            changed = true;
        } else if (report.supportsColor() != null && (report.supportsColor() != device.supportsColor()
                || report.supportsColorTemperature() != device.supportsColorTemperature())) {
            device = new LightDevice(device.id(), device.type(), device.address(), device.name(), device.groupName(),
                    report.supportsColor(), report.supportsColorTemperature());
            database.updateDevice(device);
            devices.put(device.id(), device);
            changed = true;
        }
        if (report.state() != null) {
            changed |= !report.state().equals(states.put(device.id(), report.state()));
        }
        // A light that reports its state is there, even if nothing said so outright
        Boolean nowReachable = report.reachable() != null ? report.reachable()
                : report.state() != null ? Boolean.TRUE : null;
        if (nowReachable != null) {
            changed |= !nowReachable.equals(reachable.put(device.id(), nowReachable));
        }
        return changed;
    }

    @Override
    public synchronized Map<String, Object> listLights(int playerId) {
        return asAdmin(playerId, () -> {
            Map<String, Object> response = result(200, "OK");
            response.putAll(describeLights());
            return response;
        });
    }

    @Override
    public synchronized Map<String, Object> setLight(int playerId, int deviceId, LightCommand command) {
        return asAdmin(playerId, () -> {
            LightDevice device = devices.get(deviceId);
            return device == null ? result(404, "Light not found.") : takeAndSend(List.of(device), command);
        });
    }

    @Override
    public synchronized Map<String, Object> setGroup(int playerId, String groupName, LightCommand command) {
        return asAdmin(playerId, () -> {
            List<LightDevice> members = membersOf(groupName);
            return members.isEmpty() ? result(404, "No lights in that group.") : takeAndSend(members, command);
        });
    }

    synchronized List<LightDevice> membersOf(String groupName) {
        return devices.values().stream()
                .filter(device -> ALL_LIGHTS.equalsIgnoreCase(groupName)
                        || groupName.equalsIgnoreCase(device.groupName()))
                .toList();
    }

    synchronized boolean isReachable(LightDevice device) {
        return mqttClient.isConnected() && Boolean.TRUE.equals(reachable.get(device.id()));
    }

    /** What these lights show now, to go back to later. */
    synchronized Map<Integer, LightState> statesOf(List<LightDevice> lights) {
        Map<Integer, LightState> current = new HashMap<>();
        lights.forEach(light -> current.put(light.id(), states.getOrDefault(light.id(), LightState.UNKNOWN)));
        return current;
    }

    /** Puts lights back to how they were; ones that are gone or never told their state are left alone. */
    synchronized Map<String, Object> restore(Map<Integer, LightState> earlierStates) {
        List<LightDevice> lights = devices.values().stream().filter(device -> isReachable(device)
                && earlierStates.getOrDefault(device.id(), LightState.UNKNOWN).on() != null).toList();
        lights.forEach(light -> send(List.of(light), LightCommand.toReach(earlierStates.get(light.id()))));
        return lights.isEmpty() ? result(409, "None of those lights can be reached.") : result(200, "OK");
    }

    /** One small step of a show. */
    synchronized void sendFrame(LightDevice light, LightCommand command) {
        OutgoingMessage message = driversByType.get(light.type()).frame(light.address(), command);
        mqttClient.publishFrame(message.topic(), message.payload());
    }

    private Map<String, Object> takeAndSend(List<LightDevice> targets, LightCommand command) {
        showControl.lightsTaken(targets);
        return send(targets, command);
    }

    private Map<String, Object> send(List<LightDevice> targets, LightCommand command) {
        if (!mqttClient.isConnected()) {
            return result(503, "The light hub on the Pi is not connected.");
        }
        List<String> skipped = new ArrayList<>();
        for (LightDevice device : targets) {
            LightCommand supported = Boolean.FALSE.equals(reachable.get(device.id()))
                    ? null : withoutUnsupportedColor(device, command);
            if (supported == null) {
                skipped.add(device.name());
            } else {
                OutgoingMessage message = driversByType.get(device.type()).command(device.address(), supported);
                mqttClient.publish(message.topic(), message.payload());
            }
        }
        if (skipped.size() == targets.size()) {
            return result(409, "Not reachable or not able to do that: " + String.join(", ", skipped) + ".");
        }
        Map<String, Object> response = result(200, "OK");
        response.put("skipped", skipped);
        return response;
    }

    /** The part of the command this light can do, or null when nothing is left. */
    private static LightCommand withoutUnsupportedColor(LightDevice device, LightCommand command) {
        boolean dropColor = command.hue() != null && !device.supportsColor();
        boolean dropTemperature = command.colorTemperatureKelvin() != null && !device.supportsColorTemperature();
        if (!dropColor && !dropTemperature) {
            return command;
        }
        if (command.on() == null && command.brightness() == null) {
            return null;
        }
        return new LightCommand(command.on(), command.brightness(), null, null, null, command.transitionSeconds());
    }

    @Override
    public synchronized Map<String, Object> updateLight(int playerId, int deviceId, String name, String groupName) {
        return asAdmin(playerId, () -> {
            LightDevice device = devices.get(deviceId);
            if (device == null) {
                return result(404, "Light not found.");
            }
            String newName = name == null ? "" : name.trim();
            String newGroup = groupName == null || groupName.isBlank() ? null : groupName.trim();
            if (newName.isEmpty() || newName.length() > MAX_NAME_LENGTH) {
                return result(400, "Give the light a name of up to " + MAX_NAME_LENGTH + " characters.");
            }
            if (newGroup != null && (newGroup.length() > MAX_NAME_LENGTH || ALL_LIGHTS.equalsIgnoreCase(newGroup))) {
                return result(400, "Choose another group name.");
            }
            if (newGroup != null && NOT_ALLOWED_IN_A_URL.matcher(newGroup).find()) {
                return result(400, "A group name can't contain / \\ % or ;");
            }
            LightDevice updated = new LightDevice(device.id(), device.type(), device.address(), newName, newGroup,
                    device.supportsColor(), device.supportsColorTemperature());
            database.updateDevice(updated);
            devices.put(deviceId, updated);
            broadcastLights();
            return result(200, "Light updated.");
        });
    }

    @Override
    public synchronized Map<String, Object> removeLight(int playerId, int deviceId) {
        return asAdmin(playerId, () -> {
            LightDevice device = devices.get(deviceId);
            if (device == null) {
                return result(404, "Light not found.");
            }
            List<OutgoingMessage> messages = driversByType.get(device.type()).remove(device.address());
            if (!messages.isEmpty() && !mqttClient.isConnected()) {
                return result(503, "The light hub on the Pi is not connected.");
            }
            publishAll(messages);
            database.deleteDevice(deviceId);
            devices.remove(deviceId);
            states.remove(deviceId);
            reachable.remove(deviceId);
            broadcastLights();
            return result(200, "Light removed.");
        });
    }

    @Override
    public Map<String, Object> allowPairing(int playerId) {
        return asAdmin(playerId, () -> {
            if (!mqttClient.isConnected()) {
                return result(503, "The light hub on the Pi is not connected.");
            }
            driversByType.values().forEach(driver -> publishAll(driver.allowPairing(PAIRING_SECONDS)));
            Map<String, Object> response = result(200, "Switch the new bulb on near the Pi.");
            response.put("seconds", PAIRING_SECONDS);
            return response;
        });
    }

    @Override
    public synchronized SseEmitter openUpdates(int playerId) {
        return mayManageLights(playerId) ? broadcaster.open(describeLights()) : null;
    }

    void broadcastLights() {
        broadcaster.broadcast(this::describeLights);
    }

    private synchronized Map<String, Object> describeLights() {
        boolean connected = mqttClient.isConnected();
        List<Map<String, Object>> lights = devices.values().stream().map(device -> {
            Map<String, Object> light = new LinkedHashMap<>();
            light.put("id", device.id());
            light.put("name", device.name());
            light.put("type", device.type());
            light.put("groupName", device.groupName());
            light.put("supportsColor", device.supportsColor());
            light.put("supportsColorTemperature", device.supportsColorTemperature());
            light.put("reachable", connected && Boolean.TRUE.equals(reachable.get(device.id())));
            light.put("state", states.getOrDefault(device.id(), LightState.UNKNOWN));
            return light;
        }).toList();
        List<String> groups = devices.values().stream().map(LightDevice::groupName)
                .filter(Objects::nonNull).distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
        Map<String, Object> description = new HashMap<>(showControl.describe());
        description.putAll(Map.of("hubConnected", connected, "lights", lights, "groups", groups));
        return description;
    }

    private LightDevice findByAddress(String type, String address) {
        return devices.values().stream()
                .filter(device -> device.type().equals(type) && device.address().equals(address))
                .findFirst().orElse(null);
    }

    private void publishAll(List<OutgoingMessage> messages) {
        messages.forEach(message -> mqttClient.publish(message.topic(), message.payload()));
    }

    boolean mayManageLights(int playerId) {
        return permissionManager.hasPermission(playerId, Permission.MANAGE_LIGHTS);
    }

    Map<String, Object> asAdmin(int playerId, Supplier<Map<String, Object>> action) {
        return mayManageLights(playerId) ? action.get() : result(403, "Only an admin can control the lights.");
    }

    /** Bulbs of one model all suggest the same name, so later ones get a number. */
    private String unusedName(String suggestedName) {
        String base = suggestedName.substring(0, Math.min(suggestedName.length(), MAX_NAME_LENGTH - 5));
        String name = base;
        for (int number = 2; isNameUsed(name); number++) {
            name = base + " " + number;
        }
        return name;
    }

    private boolean isNameUsed(String name) {
        return devices.values().stream().anyMatch(device -> device.name().equalsIgnoreCase(name));
    }

    static Map<String, Object> result(int status, String message) {
        Map<String, Object> response = new HashMap<>();
        response.put("status", status);
        response.put("success", status < 400);
        response.put("message", message);
        return response;
    }
}
