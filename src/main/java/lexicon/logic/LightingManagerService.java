package lexicon.logic;

import lexicon.object.LightCommand;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/** The smart lights. Every method needs {@code MANAGE_LIGHTS}; answers carry their HTTP code in {@code status}. */
public interface LightingManagerService {

    /** The group name that means every light. */
    String ALL_LIGHTS = "all";

    Map<String, Object> listLights(int playerId);

    Map<String, Object> setLight(int playerId, int deviceId, LightCommand command);

    Map<String, Object> setGroup(int playerId, String groupName, LightCommand command);

    /** Renames a light and puts it in a group; a blank group takes it out of its group. */
    Map<String, Object> updateLight(int playerId, int deviceId, String name, String groupName);

    Map<String, Object> removeLight(int playerId, int deviceId);

    /** Lets new Zigbee bulbs join for a few minutes. */
    Map<String, Object> allowPairing(int playerId);

    /** Live changes, or null when the player may not see the lights. */
    SseEmitter openUpdates(int playerId);
}
