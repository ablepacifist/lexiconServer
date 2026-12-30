package lexicon.api;

import lexicon.logic.LightShowManagerService;
import lexicon.object.LightColor;
import lexicon.object.LightShowMode;
import lexicon.object.LightShowSettings;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

import static lexicon.api.LightingController.respondToPlayer;

/** Scenes and lights that move by themselves. {@link LightShowManagerService} decides who may use them. */
@RestController
@RequestMapping("/api/lights")
public class LightShowController {

    private final LightShowManagerService lightShowManager;

    public LightShowController(LightShowManagerService lightShowManager) {
        this.lightShowManager = lightShowManager;
    }

    /** Without colors, the scene is what the lights show right now. */
    public record SceneRequest(String name, List<LightColor> colors, Double secondsPerColor) {
    }

    /** @param deviceName only from a device that asks the lights to sync to itself */
    public record ShowRequest(LightShowMode mode, Integer sceneId, String deviceId, String deviceName,
                              String groupName, Integer brightness, Double secondsPerColor, Integer timingMillis) {
        LightShowSettings toSettings() {
            return new LightShowSettings(
                    mode, sceneId, deviceId, groupName, brightness, secondsPerColor, timingMillis);
        }
    }

    public record PlaybackRequest(String deviceId, String deviceName, int mediaId, double positionSeconds,
                                  boolean playing) {
    }

    @PostMapping("/scenes")
    public ResponseEntity<Map<String, Object>> saveScene(@RequestBody SceneRequest request) {
        return respondToPlayer(playerId -> lightShowManager.saveScene(
                playerId, request.name(), request.colors(), request.secondsPerColor()));
    }

    @PutMapping("/scenes/{sceneId}")
    public ResponseEntity<Map<String, Object>> updateScene(@PathVariable int sceneId,
                                                           @RequestBody SceneRequest request) {
        return respondToPlayer(playerId -> lightShowManager.updateScene(
                playerId, sceneId, request.name(), request.colors(), request.secondsPerColor()));
    }

    @DeleteMapping("/scenes/{sceneId}")
    public ResponseEntity<Map<String, Object>> deleteScene(@PathVariable int sceneId) {
        return respondToPlayer(playerId -> lightShowManager.deleteScene(playerId, sceneId));
    }

    @PostMapping("/scenes/{sceneId}/apply")
    public ResponseEntity<Map<String, Object>> applyScene(@PathVariable int sceneId) {
        return respondToPlayer(playerId -> lightShowManager.applyScene(playerId, sceneId));
    }

    @PutMapping("/show")
    public ResponseEntity<Map<String, Object>> startShow(@RequestBody ShowRequest request) {
        return respondToPlayer(playerId -> lightShowManager.startShow(
                playerId, request.toSettings(), request.deviceName()));
    }

    @DeleteMapping("/show")
    public ResponseEntity<Map<String, Object>> stopShow() {
        return respondToPlayer(lightShowManager::stopShow);
    }

    @PostMapping("/playback")
    public ResponseEntity<Map<String, Object>> reportPlayback(@RequestBody PlaybackRequest request) {
        return respondToPlayer(playerId -> lightShowManager.reportPlayback(playerId, request.deviceId(),
                request.deviceName(), request.mediaId(), request.positionSeconds(), request.playing()));
    }
}
