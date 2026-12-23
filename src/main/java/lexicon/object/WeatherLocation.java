package lexicon.object;

import java.time.LocalDateTime;

/**
 * Where a player wants the weather for. A player without one has the weather feature turned off.
 *
 * @param latitude             rounded to two decimals (about a kilometre); the forecast grid is 2.5 km wide anyway
 * @param placeName            the nearest town as the National Weather Service names it, such as "Rosemount, MN"
 * @param followDeviceLocation when true, the app asks for the weather where the phone is, and this place is the fallback
 */
public record WeatherLocation(int playerId, double latitude, double longitude, String placeName, WeatherUnits units,
                              boolean followDeviceLocation, LocalDateTime updatedAt) {
}
