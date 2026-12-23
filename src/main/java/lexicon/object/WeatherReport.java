package lexicon.object;

import java.util.List;

/**
 * The weather for one place, ready to show as it is: numbers are already in the player's units and rounded, times are
 * already written in the place's own time zone. A null number means the National Weather Service did not give one.
 *
 * @param temperatureUnit "°F" or "°C"
 * @param speedUnit       "mph" or "km/h"
 * @param amountUnit      "in" or "mm", for rain, snow and ice amounts
 * @param updatedAt       when the oldest part of this report was fetched, such as "8:53 AM"
 * @param stale           true when the National Weather Service did not answer for part of the report, so that part
 *                        is older than usual or missing
 * @param summary         one or two sentences about precipitation in the next two days
 */
public record WeatherReport(String place, WeatherUnits units, String temperatureUnit, String speedUnit,
                            String amountUnit, String updatedAt, boolean stale, String summary, Current current,
                            List<Hour> hourly, List<Period> daily, List<Alert> alerts, Sun sun) {

    /**
     * Conditions now, from the nearest weather station, filled in from this hour's forecast where the station has no
     * reading.
     *
     * @param precipitation        what is falling now, such as "Light snow"; null when nothing is
     * @param precipitationChance  the chance of precipitation this hour, in percent
     * @param wind                 such as "NW 12 mph, gusts 25 mph", or "Calm"
     * @param observedAt           when the station measured this, such as "8:53 AM"; null when it is this hour's forecast
     */
    public record Current(String description, Integer temperature, Integer feelsLike, Integer humidity,
                          Integer dewpoint, Integer windSpeed, Integer windGust, String windDirection, String wind,
                          PrecipitationKind precipitationKind, String precipitation, Integer precipitationChance,
                          String observedAt, String station) {
    }

    /**
     * One hour of the forecast.
     *
     * @param time          the start of the hour, ISO-8601 with the place's offset
     * @param timeLabel     such as "3 PM"
     * @param dayLabel      such as "Tue"
     * @param precipitation such as "Chance of light snow"; null when none is expected
     * @param sky           such as "Mostly cloudy" or "Fog"
     */
    public record Hour(String time, String timeLabel, String dayLabel, Integer temperature, Integer feelsLike,
                       Integer humidity, Integer precipitationChance, PrecipitationKind precipitationKind,
                       String precipitation, Double precipitationAmount, Double snowAmount, Double iceAmount,
                       Integer windSpeed, Integer windGust, String windDirection, String wind, Integer skyCover,
                       String sky, boolean daytime) {
    }

    /** A day or a night of the National Weather Service's seven-day forecast, in its own words. */
    public record Period(String name, String startTime, boolean daytime, Integer temperature,
                         Integer precipitationChance, String wind, String shortForecast, String detailedForecast) {
    }

    /**
     * A warning, watch or advisory in effect for the place.
     *
     * @param starts such as "Wed 6:00 AM"
     * @param ends   such as "Thu 6:00 AM"; null when the National Weather Service gives no end
     */
    public record Alert(String event, String headline, String severity, String description, String instruction,
                        String starts, String ends, String sender) {
    }

    /** Today's sunrise and sunset, such as "7:49 AM"; null where the sun does not rise or set that day. */
    public record Sun(String sunrise, String sunset) {
    }
}
