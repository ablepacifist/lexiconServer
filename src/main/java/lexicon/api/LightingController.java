package lexicon.api;

import lexicon.logic.LightingManagerService;
import lexicon.object.LightCommand;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;
import java.util.function.IntFunction;

/** The smart lights. {@link LightingManagerService} decides who may use them. */
@RestController
@RequestMapping("/api/lights")
public class LightingController {

    private final LightingManagerService lightingManager;

    public LightingController(LightingManagerService lightingManager) {
        this.lightingManager = lightingManager;
    }

    public record UpdateLightRequest(String name, String groupName) {
    }

    public record LightStateRequest(Boolean on, Integer brightness, Integer hue, Integer saturation,
                                    Integer colorTemperatureKelvin, Double transitionSeconds) {
        LightCommand toCommand() {
            return new LightCommand(on, brightness, hue, saturation, colorTemperatureKelvin, transitionSeconds);
        }
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> listLights() {
        return respondToPlayer(lightingManager::listLights);
    }

    @PutMapping("/devices/{deviceId}/state")
    public ResponseEntity<Map<String, Object>> setLight(@PathVariable int deviceId,
                                                        @RequestBody LightStateRequest request) {
        return respondToPlayer(playerId -> lightingManager.setLight(playerId, deviceId, request.toCommand()));
    }

    @PutMapping("/groups/{groupName}/state")
    public ResponseEntity<Map<String, Object>> setGroup(@PathVariable String groupName,
                                                        @RequestBody LightStateRequest request) {
        return respondToPlayer(playerId -> lightingManager.setGroup(playerId, groupName, request.toCommand()));
    }

    @PutMapping("/devices/{deviceId}")
    public ResponseEntity<Map<String, Object>> updateLight(@PathVariable int deviceId,
                                                           @RequestBody UpdateLightRequest request) {
        return respondToPlayer(playerId ->
                lightingManager.updateLight(playerId, deviceId, request.name(), request.groupName()));
    }

    @DeleteMapping("/devices/{deviceId}")
    public ResponseEntity<Map<String, Object>> removeLight(@PathVariable int deviceId) {
        return respondToPlayer(playerId -> lightingManager.removeLight(playerId, deviceId));
    }

    @PostMapping("/pairing")
    public ResponseEntity<Map<String, Object>> allowPairing() {
        return respondToPlayer(lightingManager::allowPairing);
    }

    @GetMapping(value = "/updates", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> openUpdates() {
        LexiconPrincipal caller = LexiconPrincipal.current();
        SseEmitter emitter = caller == null || caller.getUserId() == null
                ? null : lightingManager.openUpdates(caller.getUserId());
        return emitter == null ? ResponseEntity.status(403).build() : ResponseEntity.ok(emitter);
    }

    private static ResponseEntity<Map<String, Object>> respondToPlayer(IntFunction<Map<String, Object>> action) {
        LexiconPrincipal caller = LexiconPrincipal.current();
        if (caller == null || caller.getUserId() == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "message", "Sign in first."));
        }
        try {
            Map<String, Object> response = action.apply(caller.getUserId());
            return ResponseEntity.status((int) response.get("status")).body(response);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }
}
