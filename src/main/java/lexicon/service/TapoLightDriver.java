package lexicon.service;

import com.fasterxml.jackson.databind.JsonNode;
import lexicon.object.LightCommand;
import lexicon.object.LightReport;
import lexicon.object.LightState;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Tapo bulbs, through Lexi's lights bridge on the Pi, which holds the TP-Link login. */
@Component
public class TapoLightDriver implements LightDriver {

    private static final String ROOT = "home/lights/";
    private static final String BRIDGE_STATUS = ROOT + "bridge/status";
    private static final String COMMAND = "/set";
    private static final int LOWEST_KELVIN = 2500;

    private final Set<String> knownAddresses = ConcurrentHashMap.newKeySet();

    @Override
    public String type() {
        return "TAPO";
    }

    @Override
    public List<String> subscriptions() {
        return List.of(ROOT + "+/state", ROOT + "+" + COMMAND, BRIDGE_STATUS);
    }

    @Override
    public List<LightReport> read(String topic, JsonNode payload) {
        if (topic.equals(BRIDGE_STATUS)) {
            // When it comes back online the bridge sends every bulb's state itself
            return "offline".equals(payload.asText())
                    ? knownAddresses.stream().map(address -> LightReport.reachability(address, false)).toList()
                    : List.of();
        }
        if (!topic.startsWith(ROOT) || !topic.endsWith("/state") || !payload.isObject()) {
            return List.of();
        }
        String address = topic.substring(ROOT.length(), topic.length() - "/state".length());
        knownAddresses.add(address);
        if (!payload.path("reachable").asBoolean()) {
            return List.of(LightReport.reachability(address, false));
        }
        JsonNode color = payload.path("hs");
        int kelvin = payload.path("color_temp").asInt(); // 0 while the bulb is showing a color
        boolean showsColor = color.size() == 2 && kelvin == 0;
        LightState state = new LightState(
                payload.path("on").asBoolean(),
                payload.hasNonNull("brightness") ? payload.get("brightness").asInt() : null,
                showsColor ? color.get(0).asInt() : null,
                showsColor ? color.get(1).asInt() : null,
                kelvin > 0 ? kelvin : null);
        return List.of(new LightReport(address, address, color.size() == 2, payload.has("color_temp"), true, state));
    }

    @Override
    public OutgoingMessage command(String address, LightCommand command) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cid", UUID.randomUUID().toString());
        putIfSet(payload, "power", command.on());
        putIfSet(payload, "brightness", command.brightness());
        putIfSet(payload, "hue", command.hue());
        putIfSet(payload, "saturation", command.saturation());
        if (command.colorTemperatureKelvin() != null) {
            payload.put("color_temp", Math.max(LOWEST_KELVIN, command.colorTemperatureKelvin()));
        }
        return new OutgoingMessage(ROOT + address + COMMAND, payload);
    }

    /** The bridge sends a frame straight to the bulb, without an answer, and drops it when a newer one is waiting. */
    @Override
    public OutgoingMessage frame(String address, LightCommand command) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("frame", true);
        putIfSet(payload, "brightness", command.brightness());
        putIfSet(payload, "hue", command.hue());
        putIfSet(payload, "saturation", command.saturation());
        return new OutgoingMessage(ROOT + address + COMMAND, payload);
    }

    @Override
    public String commandedElsewhere(String topic) {
        return topic.startsWith(ROOT) && topic.endsWith(COMMAND)
                ? topic.substring(ROOT.length(), topic.length() - COMMAND.length()) : null;
    }

    private static void putIfSet(Map<String, Object> payload, String key, Object value) {
        if (value != null) {
            payload.put(key, value);
        }
    }
}
