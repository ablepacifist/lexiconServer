package lexicon.api;

import lexicon.logic.WeatherManagerService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.function.IntFunction;

/**
 * The weather for the signed-in player, and their weather settings. Thin by design: every rule is in
 * {@link WeatherManagerService}; this only works out who is calling.
 */
@RestController
@RequestMapping("/api/weather")
public class WeatherController {

    private final WeatherManagerService weatherManager;

    public WeatherController(WeatherManagerService weatherManager) {
        this.weatherManager = weatherManager;
    }

    public record SaveSettingsRequest(Double latitude, Double longitude, String units, Boolean followDeviceLocation) {
    }

    /** The weather report. The app sends the phone's position; it is used only if the player chose that. */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getWeather(@RequestParam(required = false) Double latitude,
                                                          @RequestParam(required = false) Double longitude) {
        return respondToPlayer(playerId -> weatherManager.getWeather(playerId, latitude, longitude));
    }

    /** One spoken answer to a weather question, for Lexi. */
    @GetMapping("/spoken")
    public ResponseEntity<Map<String, Object>> getSpokenWeather(@RequestParam(required = false) String question,
                                                                @RequestParam(required = false) Double latitude,
                                                                @RequestParam(required = false) Double longitude) {
        return respondToPlayer(playerId -> weatherManager.getSpokenWeather(playerId, question, latitude, longitude));
    }

    @GetMapping("/settings")
    public ResponseEntity<Map<String, Object>> getSettings() {
        return respondToPlayer(weatherManager::getSettings);
    }

    @PutMapping("/settings")
    public ResponseEntity<Map<String, Object>> saveSettings(@RequestBody SaveSettingsRequest request) {
        return respondToPlayer(playerId -> weatherManager.saveSettings(playerId, request.latitude(),
                request.longitude(), request.units(), request.followDeviceLocation()));
    }

    /** Turns the weather off for the player. */
    @DeleteMapping("/settings")
    public ResponseEntity<Map<String, Object>> turnOff() {
        return respondToPlayer(weatherManager::turnOff);
    }

    private static ResponseEntity<Map<String, Object>> respondToPlayer(IntFunction<Map<String, Object>> action) {
        LexiconPrincipal caller = LexiconPrincipal.current();
        if (caller == null || caller.getUserId() == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "message", "Sign in first."));
        }
        Map<String, Object> response = action.apply(caller.getUserId());
        return ResponseEntity.status((int) response.get("status")).body(response);
    }
}
