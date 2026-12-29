package lexicon.service;

import com.fasterxml.jackson.databind.JsonNode;
import lexicon.object.LightCommand;
import lexicon.object.LightReport;
import lexicon.object.LightState;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Hue and other Zigbee bulbs, through Zigbee2MQTT and the USB dongle on the Pi. */
@Component
public class ZigbeeLightDriver implements LightDriver {

    private static final String ROOT = "zigbee2mqtt/";
    private static final String DEVICE_LIST = ROOT + "bridge/devices";
    private static final String BRIDGE_STATE = ROOT + "bridge/state";
    private static final String AVAILABILITY = "/availability";
    private static final int FULL_BRIGHTNESS = 254;
    private static final int MIREDS_PER_KELVIN = 1_000_000;

    /** Zigbee2MQTT names topics after a bulb's friendly name, which can change; its address cannot. */
    private final Map<String, String> addressByFriendlyName = new ConcurrentHashMap<>();

    @Override
    public String type() {
        return "ZIGBEE";
    }

    @Override
    public List<String> subscriptions() {
        return List.of(DEVICE_LIST, BRIDGE_STATE, ROOT + "+", ROOT + "+" + AVAILABILITY);
    }

    @Override
    public List<LightReport> read(String topic, JsonNode payload) {
        if (topic.equals(DEVICE_LIST)) {
            return readDeviceList(payload);
        }
        if (topic.equals(BRIDGE_STATE)) {
            return "offline".equals(payload.path("state").asText())
                    ? addressByFriendlyName.values().stream()
                            .map(address -> LightReport.reachability(address, false)).toList()
                    : List.of();
        }
        if (!topic.startsWith(ROOT)) {
            return List.of();
        }
        boolean isAvailability = topic.endsWith(AVAILABILITY);
        String friendlyName = topic.substring(ROOT.length(),
                topic.length() - (isAvailability ? AVAILABILITY.length() : 0));
        String address = addressByFriendlyName.get(friendlyName);
        if (address == null || !payload.isObject()) {
            return List.of();
        }
        if (isAvailability) {
            return List.of(LightReport.reachability(address, "online".equals(payload.path("state").asText())));
        }
        return payload.has("state")
                ? List.of(new LightReport(address, null, null, null, null, readState(payload)))
                : List.of();
    }

    private List<LightReport> readDeviceList(JsonNode devices) {
        List<LightReport> reports = new ArrayList<>();
        Map<String, String> found = new LinkedHashMap<>();
        for (JsonNode device : devices) {
            Set<String> features = lightFeatures(device.path("definition").path("exposes"));
            if (features.isEmpty()) {
                continue; // the dongle itself, a remote, or a bulb still being interviewed
            }
            String address = device.path("ieee_address").asText();
            String friendlyName = device.path("friendly_name").asText();
            found.put(friendlyName, address);
            String name = friendlyName.equals(address)
                    ? device.path("definition").path("vendor").asText("Zigbee") + " light" : friendlyName;
            reports.add(new LightReport(address, name,
                    features.contains("color_xy") || features.contains("color_hs"),
                    features.contains("color_temp"), null, null));
        }
        addressByFriendlyName.values().stream()
                .filter(address -> !found.containsValue(address))
                .forEach(address -> reports.add(LightReport.reachability(address, false)));
        addressByFriendlyName.putAll(found);
        addressByFriendlyName.keySet().retainAll(found.keySet());
        return reports;
    }

    private static Set<String> lightFeatures(JsonNode exposes) {
        Set<String> names = new HashSet<>();
        for (JsonNode expose : exposes) {
            if ("light".equals(expose.path("type").asText())) {
                expose.path("features").forEach(feature -> names.add(feature.path("name").asText()));
            }
        }
        return names;
    }

    private static LightState readState(JsonNode payload) {
        boolean showsWhite = "color_temp".equals(payload.path("color_mode").asText());
        JsonNode color = payload.path("color");
        boolean showsColor = !showsWhite && color.hasNonNull("hue") && color.hasNonNull("saturation");
        int mireds = payload.path("color_temp").asInt();
        return new LightState(
                "ON".equals(payload.get("state").asText()),
                payload.hasNonNull("brightness")
                        ? Math.max(1, Math.round(payload.get("brightness").asInt() * 100f / FULL_BRIGHTNESS)) : null,
                showsColor ? color.get("hue").asInt() : null,
                showsColor ? color.get("saturation").asInt() : null,
                !showsColor && mireds > 0 ? Math.round((float) MIREDS_PER_KELVIN / mireds) : null);
    }

    @Override
    public OutgoingMessage command(String address, LightCommand command) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (command.on() != null) {
            payload.put("state", command.on() ? "ON" : "OFF");
        }
        if (command.brightness() != null) {
            payload.put("brightness", Math.max(1, Math.round(command.brightness() * FULL_BRIGHTNESS / 100f)));
        }
        if (command.hue() != null) {
            payload.put("color", Map.of("hue", command.hue(), "saturation", command.saturation()));
        }
        if (command.colorTemperatureKelvin() != null) {
            payload.put("color_temp", Math.round((float) MIREDS_PER_KELVIN / command.colorTemperatureKelvin()));
        }
        if (command.transitionSeconds() != null) {
            payload.put("transition", command.transitionSeconds());
        }
        return new OutgoingMessage(ROOT + address + "/set", payload);
    }

    @Override
    public List<OutgoingMessage> requestState(String address) {
        return List.of(new OutgoingMessage(ROOT + address + "/get", Map.of("state", "")));
    }

    @Override
    public List<OutgoingMessage> allowPairing(int seconds) {
        return List.of(new OutgoingMessage(ROOT + "bridge/request/permit_join", Map.of("time", seconds)));
    }

    @Override
    public List<OutgoingMessage> remove(String address) {
        return List.of(new OutgoingMessage(ROOT + "bridge/request/device/remove", Map.of("id", address)));
    }
}
