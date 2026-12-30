package lexicon.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import lexicon.object.LightCommand;
import lexicon.object.LightReport;
import lexicon.object.LightState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** What each brand's messages mean, using messages captured from the real bulbs' bridges. */
class LightDriverTest {

    private static final String WHITE = "0x0017880110067e13";
    private static final String COLOR = "0x0017880110060001";
    private static final String DEVICE_LIST = """
            [{"ieee_address":"0x449f","friendly_name":"Coordinator","type":"Coordinator","definition":null},
             {"ieee_address":"%s","friendly_name":"%s","definition":{"vendor":"Philips","exposes":[
               {"type":"light","features":[{"name":"state"},{"name":"brightness"}]},{"type":"enum","name":"effect"}]}},
             {"ieee_address":"%s","friendly_name":"desk","definition":{"vendor":"Philips","exposes":[
               {"type":"light","features":[{"name":"state"},{"name":"color_temp"},{"name":"color_xy"}]}]}}]
            """.formatted(WHITE, WHITE, COLOR);

    private final ZigbeeLightDriver zigbee = new ZigbeeLightDriver();
    private final TapoLightDriver tapo = new TapoLightDriver();

    private static JsonNode json(String text) throws Exception {
        return new ObjectMapper().readTree(text);
    }

    private static LightCommand command(Boolean on, Integer brightness, Integer hue, Integer saturation, Integer kelvin) {
        return new LightCommand(on, brightness, hue, saturation, kelvin, null);
    }

    @Test
    void zigbeeListsOnlyLightsAndTheirAbilities() throws Exception {
        List<LightReport> reports = zigbee.read("zigbee2mqtt/bridge/devices", json(DEVICE_LIST));
        assertEquals(List.of(
                new LightReport(WHITE, "Philips light", false, false, null, null),
                new LightReport(COLOR, "desk", true, true, null, null)), reports);
    }

    @Test
    void zigbeeStateIsFoundByFriendlyNameAndScaledToPercent() throws Exception {
        zigbee.read("zigbee2mqtt/bridge/devices", json(DEVICE_LIST));
        LightReport report = zigbee.read("zigbee2mqtt/desk", json("""
                {"state":"ON","brightness":127,"color_mode":"xy","color_temp":370,
                 "color":{"hue":240,"saturation":100,"x":0.1,"y":0.1}}""")).get(0);
        assertEquals(COLOR, report.address());
        assertEquals(new LightState(true, 50, 240, 100, null), report.state());

        LightReport white = zigbee.read("zigbee2mqtt/desk",
                json("{\"state\":\"OFF\",\"brightness\":254,\"color_mode\":\"color_temp\",\"color_temp\":370}")).get(0);
        assertEquals(new LightState(false, 100, null, null, 2703), white.state());
    }

    @Test
    void zigbeeAvailabilityAndRemovalChangeReachability() throws Exception {
        assertTrue(zigbee.read("zigbee2mqtt/desk/availability", json("{\"state\":\"offline\"}")).isEmpty());
        zigbee.read("zigbee2mqtt/bridge/devices", json(DEVICE_LIST));
        assertEquals(List.of(LightReport.reachability(COLOR, false)),
                zigbee.read("zigbee2mqtt/desk/availability", json("{\"state\":\"offline\"}")));
        assertEquals(2, zigbee.read("zigbee2mqtt/bridge/devices", json("[]")).size());
        assertTrue(zigbee.read("zigbee2mqtt/desk", json("{\"state\":\"ON\"}")).isEmpty());
    }

    @Test
    void zigbeeCommandUsesZigbeeUnits() {
        LightDriver.OutgoingMessage message = zigbee.command(WHITE,
                new LightCommand(true, 100, null, null, 2700, 1.5));
        assertEquals("zigbee2mqtt/" + WHITE + "/set", message.topic());
        assertEquals(Map.of("state", "ON", "brightness", 254, "color_temp", 370, "transition", 1.5), message.payload());
    }

    @Test
    void tapoStateAndBridgeStatusAreRead() throws Exception {
        LightReport report = tapo.read("home/lights/lamp/state", json("""
                {"reachable":true,"on":false,"brightness":30,"hs":[0,100],"color_temp":0,"ts":1}""")).get(0);
        assertEquals(new LightReport("lamp", "lamp", true, true, true,
                new LightState(false, 30, 0, 100, null)), report);
        assertTrue(tapo.read("home/lights/bridge/status", TextNode.valueOf("online")).isEmpty());
        assertEquals(List.of(LightReport.reachability("lamp", false)),
                tapo.read("home/lights/bridge/status", TextNode.valueOf("offline")));
        assertEquals(List.of(LightReport.reachability("lamp", false)),
                tapo.read("home/lights/lamp/state", json("{\"reachable\":false}")));
    }

    @Test
    void tapoCommandMatchesTheBridgesFormat() {
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) tapo.command("lamp", command(true, 40, 120, 80, null)).payload();
        assertNotNull(payload.remove("cid"));
        assertEquals(Map.of("power", true, "brightness", 40, "hue", 120, "saturation", 80), payload);
        assertEquals(2500, ((Map<?, ?>) tapo.command("lamp", command(null, null, null, null, 2000)).payload()).get("color_temp"));
    }

    @Test
    void impossibleCommandsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> command(null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> command(null, 0, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> command(null, null, 10, null, null));
        assertThrows(IllegalArgumentException.class, () -> command(null, null, 10, 10, 3000));
        assertThrows(IllegalArgumentException.class, () -> new LightCommand(true, null, null, null, null, Double.NaN));
    }

    @Test
    void framesAreMarkedForTheTapoBridgeAndFadeOnZigbee() {
        LightCommand step = new LightCommand(null, 50, 240, 100, null, 0.5);
        assertEquals(new LightDriver.OutgoingMessage("home/lights/lamp/set",
                Map.of("frame", true, "brightness", 50, "hue", 240, "saturation", 100)), tapo.frame("lamp", step));
        assertEquals(0.5, ((Map<?, ?>) zigbee.frame(WHITE, step).payload()).get("transition"));
    }

    @Test
    void noticesWhenLexiCommandsATapoBulb() {
        assertEquals("lamp", tapo.commandedElsewhere("home/lights/lamp/set"));
        assertNull(tapo.commandedElsewhere("home/lights/lamp/state"));
        assertNull(zigbee.commandedElsewhere("zigbee2mqtt/desk"));
    }
}
