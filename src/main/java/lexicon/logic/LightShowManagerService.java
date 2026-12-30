package lexicon.logic;

import lexicon.object.LightColor;
import lexicon.object.LightShowSettings;

import java.util.List;
import java.util.Map;

/**
 * Lights that move by themselves: saved scenes, following music and video, and following a game. Every method needs
 * {@code MANAGE_LIGHTS}; answers carry their HTTP code in {@code status}.
 */
public interface LightShowManagerService {

    /** Saves a moving scene, or with no colors what the lights show right now. */
    Map<String, Object> saveScene(int playerId, String name, List<LightColor> colors, Double secondsPerColor);

    Map<String, Object> updateScene(int playerId, int sceneId, String name, List<LightColor> colors,
                                    Double secondsPerColor);

    Map<String, Object> deleteScene(int playerId, int sceneId);

    /** Puts the lights in a still scene back to how they were saved. */
    Map<String, Object> applyScene(int playerId, int sceneId);

    /**
     * Starts a show, or changes the one that is running.
     *
     * @param deviceName from a device that asks the lights to sync to itself, which may not have played anything
     *                   yet; otherwise null
     */
    Map<String, Object> startShow(int playerId, LightShowSettings settings, String deviceName);

    /** Stops the show and puts the lights back to how they were before it. */
    Map<String, Object> stopShow(int playerId);

    /** What a device is playing, for lights that sync to it. */
    Map<String, Object> reportPlayback(int playerId, String deviceId, String deviceName, int mediaId,
                                       double positionSeconds, boolean playing);
}
