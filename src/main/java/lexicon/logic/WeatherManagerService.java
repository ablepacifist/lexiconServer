package lexicon.logic;

import java.util.Map;

/**
 * The weather feature: each player's weather location, and the weather from the National Weather Service for it.
 * A player without a location has the weather turned off.
 *
 * Every method answers with a map holding the HTTP {@code status}, plus {@code message} when it was refused.
 */
public interface WeatherManagerService {

    /** {@code enabled}, and when it is, the saved {@code location}. */
    Map<String, Object> getSettings(int playerId);

    /**
     * Saves the player's weather settings, which turns the weather on. Any value left null keeps what was saved; a
     * player without settings yet must send a latitude and longitude. The place must be one the National Weather
     * Service covers (the United States and its territories).
     *
     * @param units "IMPERIAL" or "METRIC"
     */
    Map<String, Object> saveSettings(int playerId, Double latitude, Double longitude, String units,
                                     Boolean followDeviceLocation);

    /** Removes the player's location, which turns the weather off. */
    Map<String, Object> turnOff(int playerId);

    /**
     * {@code enabled}, and when it is, the {@code weather} report. The device's position is used only when the player
     * chose to follow it, and only inside the National Weather Service's area; otherwise the saved place is.
     */
    Map<String, Object> getWeather(int playerId, Double deviceLatitude, Double deviceLongitude);

    /** The weather as one short spoken answer to {@code question}, in {@code text}, for Lexi to say as it is. */
    Map<String, Object> getSpokenWeather(int playerId, String question, Double deviceLatitude, Double deviceLongitude);
}
