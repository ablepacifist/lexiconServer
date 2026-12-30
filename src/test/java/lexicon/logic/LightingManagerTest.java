package lexicon.logic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lexicon.data.HSQLLightingDatabase;
import lexicon.object.LightCommand;
import lexicon.object.LightState;
import lexicon.object.Permission;
import lexicon.service.LightMqttClient;
import lexicon.service.LightUpdateBroadcaster;
import lexicon.service.TapoLightDriver;
import lexicon.service.ZigbeeLightDriver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** The rules for the lights, on the real table in the private in-memory test database. */
class LightingManagerTest {

    private static final int ADMIN_ID = 1;
    private static final int PLAYER_ID = 2;
    private static final LightCommand TURN_ON = new LightCommand(true, null, null, null, null, null);
    private static final LightCommand BLUE = new LightCommand(null, null, 240, 100, null, null);

    private HSQLLightingDatabase database;
    private LightMqttClient mqttClient;
    private LightingManager manager;

    @BeforeEach
    void setUp() {
        database = new HSQLLightingDatabase();
        database.initializeSchema();
        mqttClient = mock(LightMqttClient.class);
        when(mqttClient.isConnected()).thenReturn(true);
        manager = newManager();
    }

    @AfterEach
    void tearDown() {
        database.getDevices().forEach(device -> database.deleteDevice(device.id()));
    }

    private LightingManager newManager() {
        PermissionManagerService permissionManager = mock(PermissionManagerService.class);
        when(permissionManager.hasPermission(ADMIN_ID, Permission.MANAGE_LIGHTS)).thenReturn(true);
        LightingManager created = new LightingManager(database, permissionManager, mqttClient,
                mock(LightUpdateBroadcaster.class), List.of(new TapoLightDriver(), new ZigbeeLightDriver()));
        created.attach(mock(LightingManager.ShowControl.class));
        created.start();
        return created;
    }

    private void receive(String topic, String payload) throws Exception {
        JsonNode node = new ObjectMapper().readTree(payload);
        manager.onMessage(topic, node);
    }

    private void addLampAndTwoWhiteBulbs() throws Exception {
        receive("home/lights/lamp/state",
                "{\"reachable\":true,\"on\":false,\"brightness\":30,\"hs\":[0,100],\"color_temp\":0}");
        String bulb = "{\"ieee_address\":\"%s\",\"friendly_name\":\"%s\",\"definition\":{\"vendor\":\"Philips\","
                + "\"exposes\":[{\"type\":\"light\",\"features\":[{\"name\":\"brightness\"}]}]}}";
        receive("zigbee2mqtt/bridge/devices", "[" + bulb.formatted("0xa", "0xa") + "," + bulb.formatted("0xb", "0xb") + "]");
        receive("zigbee2mqtt/0xa/availability", "{\"state\":\"online\"}");
        receive("zigbee2mqtt/0xb/availability", "{\"state\":\"offline\"}");
        clearInvocations(mqttClient);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> light(String name) {
        return ((List<Map<String, Object>>) manager.listLights(ADMIN_ID).get("lights")).stream()
                .filter(light -> name.equals(light.get("name"))).findFirst().orElseThrow();
    }

    private int idOf(String name) {
        return (int) light(name).get("id");
    }

    @Test
    void onlyAnAdminMayDoAnything() throws Exception {
        addLampAndTwoWhiteBulbs();
        int lampId = idOf("lamp");
        for (Map<String, Object> response : List.of(
                manager.listLights(PLAYER_ID), manager.setLight(PLAYER_ID, lampId, TURN_ON),
                manager.setGroup(PLAYER_ID, "all", TURN_ON), manager.updateLight(PLAYER_ID, lampId, "x", null),
                manager.removeLight(PLAYER_ID, lampId), manager.allowPairing(PLAYER_ID))) {
            assertEquals(403, response.get("status"));
            assertFalse(response.containsKey("lights"));
        }
        assertNull(manager.openUpdates(PLAYER_ID));
        verify(mqttClient, never()).publish(anyString(), any());
    }

    @Test
    void lightsAreStoredOnceWithTheirOwnNames() throws Exception {
        addLampAndTwoWhiteBulbs();
        addLampAndTwoWhiteBulbs();
        assertEquals(List.of("lamp", "Philips light", "Philips light 2"),
                database.getDevices().stream().map(device -> device.name()).toList());
        assertEquals(new LightState(false, 30, 0, 100, null), light("lamp").get("state"));
        assertEquals(true, light("Philips light").get("reachable"));
        assertEquals(false, light("Philips light 2").get("reachable"));
    }

    @Test
    void namesAndGroupsSurviveARestart() throws Exception {
        addLampAndTwoWhiteBulbs();
        assertEquals(200, manager.updateLight(ADMIN_ID, idOf("lamp"), " Desk ", "Office").get("status"));
        assertEquals(400, manager.updateLight(ADMIN_ID, idOf("Desk"), " ", null).get("status"));
        assertEquals(400, manager.updateLight(ADMIN_ID, idOf("Desk"), "Desk", "All").get("status"));
        assertEquals(400, manager.updateLight(ADMIN_ID, idOf("Desk"), "Desk", "Living/Dining").get("status"));
        manager = newManager();
        assertEquals("Office", light("Desk").get("groupName"));
        assertEquals(false, light("Desk").get("reachable"));
        assertEquals(200, manager.setGroup(ADMIN_ID, "office", TURN_ON).get("status"));
        verify(mqttClient).publish(eq("home/lights/lamp/set"), any());
    }

    @Test
    void aGroupSkipsLightsThatCannotDoIt() throws Exception {
        addLampAndTwoWhiteBulbs();
        Map<String, Object> response = manager.setGroup(ADMIN_ID, "all", BLUE);
        assertEquals(List.of("Philips light", "Philips light 2"), response.get("skipped"));
        verify(mqttClient, times(1)).publish(anyString(), any());

        assertEquals(409, manager.setLight(ADMIN_ID, idOf("Philips light"), BLUE).get("status"));
        LightCommand dimBlue = new LightCommand(null, 50, 240, 100, null, null);
        assertEquals(200, manager.setLight(ADMIN_ID, idOf("Philips light"), dimBlue).get("status"));
        verify(mqttClient).publish("zigbee2mqtt/0xa/set", Map.of("brightness", 127));
    }

    @Test
    void aLostHubIsReportedAndNothingLooksReachable() throws Exception {
        addLampAndTwoWhiteBulbs();
        when(mqttClient.isConnected()).thenReturn(false);
        assertEquals(503, manager.setLight(ADMIN_ID, idOf("lamp"), TURN_ON).get("status"));
        assertEquals(503, manager.allowPairing(ADMIN_ID).get("status"));
        assertEquals(false, light("lamp").get("reachable"));
    }

    @Test
    void aRemovedZigbeeBulbLeavesTheNetworkAndStaysGone() throws Exception {
        addLampAndTwoWhiteBulbs();
        assertEquals(200, manager.removeLight(ADMIN_ID, idOf("Philips light")).get("status"));
        verify(mqttClient).publish("zigbee2mqtt/bridge/request/device/remove", Map.of("id", "0xa"));
        receive("zigbee2mqtt/0xa", "{\"state\":\"ON\"}");
        assertEquals(2, database.getDevices().size());
    }
}
