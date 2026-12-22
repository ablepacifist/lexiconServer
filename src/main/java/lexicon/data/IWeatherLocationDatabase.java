package lexicon.data;

import lexicon.object.WeatherLocation;

import java.util.List;

/** The players' weather locations. Only the service layer (WeatherManager and WeatherAlertWatcher) should call this. */
public interface IWeatherLocationDatabase {

    /** The player's weather location, or null when the player has the weather turned off. */
    WeatherLocation getLocation(int playerId);

    /** Every saved location, for the weather alert check. */
    List<WeatherLocation> getAllLocations();

    /** Insert or replace the player's location. */
    void saveLocation(WeatherLocation location);

    /** Remove the player's location, which turns the weather off for them. */
    void deleteLocation(int playerId);
}
