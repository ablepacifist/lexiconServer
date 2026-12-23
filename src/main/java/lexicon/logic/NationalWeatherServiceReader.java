package lexicon.logic;

import com.fasterxml.jackson.databind.JsonNode;
import lexicon.object.PrecipitationKind;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns the National Weather Service's answers into plain facts, still in its own metric units (°C, km/h, mm).
 * No HTTP and no state, so every rule here can be tested on saved answers.
 */
final class NationalWeatherServiceReader {

    private NationalWeatherServiceReader() {
    }

    /** What the API knows about a point: its forecast grid square, the links for it and the nearest town. */
    record Point(String gridKey, String forecastUrl, String gridDataUrl, String stationsUrl, String placeName,
                 ZoneId timeZone) {
    }

    /** One item of the API's weather list, such as coverage "chance", weather "snow", intensity "light". */
    record Condition(String coverage, String weather, String intensity) {
    }

    /** A station's reading. Any number can be null: stations often leave a field out. */
    record Observation(Instant observedAt, String station, String description, Double temperature, Double dewpoint,
                       Double humidity, Double windSpeed, Double windGust, Double windDegrees, Double windChill,
                       Double heatIndex, List<Condition> conditions) {
    }

    /** One hour of the gridded forecast. Amounts are this hour's share of the API's longer periods. */
    record HourFacts(Instant start, Double temperature, Double apparentTemperature, Double humidity, Double dewpoint,
                     Integer precipitationChance, List<Condition> conditions, Double precipitationAmount,
                     Double snowAmount, Double iceAmount, Double windSpeed, Double windGust, Double windDegrees,
                     Integer skyCover) {
    }

    /** A day or night of the seven-day forecast, already in the units it was asked for. */
    record PeriodFacts(String name, OffsetDateTime start, boolean daytime, Integer temperature,
                       Integer precipitationChance, String windSpeed, String windDirection, String shortForecast,
                       String detailedForecast) {
    }

    record AlertFacts(String event, String headline, String severity, String description, String instruction,
                      OffsetDateTime sent, OffsetDateTime starts, OffsetDateTime ends, String sender) {
    }

    // ------------------------------------------------------------------ points and stations

    static Point readPoint(JsonNode answer) {
        JsonNode properties = answer.path("properties");
        JsonNode town = properties.path("relativeLocation").path("properties");
        String city = text(town, "city");
        String state = text(town, "state");
        String placeName = city == null ? null : state == null ? city : city + ", " + state;
        String timeZone = text(properties, "timeZone");
        return new Point(
                text(properties, "gridId") + "/" + properties.path("gridX").asInt() + "," + properties.path("gridY").asInt(),
                text(properties, "forecast"),
                text(properties, "forecastGridData"),
                text(properties, "observationStations"),
                placeName,
                timeZone == null ? ZoneId.of("America/Chicago") : ZoneId.of(timeZone));
    }

    /** Station ids, nearest first. */
    static List<String> readStationIds(JsonNode answer) {
        List<String> stationIds = new ArrayList<>();
        for (JsonNode feature : answer.path("features")) {
            String stationId = text(feature.path("properties"), "stationIdentifier");
            if (stationId != null) {
                stationIds.add(stationId);
            }
        }
        return stationIds;
    }

    // ------------------------------------------------------------------ the station's reading

    static Observation readObservation(JsonNode answer) {
        JsonNode properties = answer.path("properties");
        String timestamp = text(properties, "timestamp");
        List<Condition> conditions = new ArrayList<>();
        for (JsonNode presentWeather : properties.path("presentWeather")) {
            Condition condition = observedCondition(presentWeather);
            if (condition != null) {
                conditions.add(condition);
            }
        }
        String stationUrl = text(properties, "station");
        return new Observation(
                timestamp == null ? null : OffsetDateTime.parse(timestamp).toInstant(),
                stationUrl == null ? null : stationUrl.substring(stationUrl.lastIndexOf('/') + 1),
                text(properties, "textDescription"),
                measurement(properties, "temperature"),
                measurement(properties, "dewpoint"),
                measurement(properties, "relativeHumidity"),
                measurement(properties, "windSpeed"),
                measurement(properties, "windGust"),
                measurement(properties, "windDirection"),
                measurement(properties, "windChill"),
                measurement(properties, "heatIndex"),
                conditions);
    }

    /**
     * A station reports weather in METAR words ("rain" with modifier "freezing"); this gives the forecast's words
     * ("freezing_rain"), so both can be described and classified the same way.
     */
    private static Condition observedCondition(JsonNode presentWeather) {
        String weather = text(presentWeather, "weather");
        if (weather == null) {
            return null;
        }
        String modifier = text(presentWeather, "modifier");
        String forecastWord = switch (weather) {
            case "rain" -> "freezing".equals(modifier) ? "freezing_rain"
                    : "showers".equals(modifier) ? "rain_showers" : "rain";
            case "drizzle" -> "freezing".equals(modifier) ? "freezing_drizzle" : "drizzle";
            case "snow", "snow_grains" -> "blowing".equals(modifier) || "low_drifting".equals(modifier)
                    ? "blowing_snow" : "showers".equals(modifier) ? "snow_showers" : "snow";
            case "ice_pellets" -> "sleet";
            case "hail", "small_hail" -> "hail";
            case "fog_mist", "fog" -> "freezing".equals(modifier) ? "freezing_fog" : "fog";
            default -> weather;
        };
        if ("thunderstorms".equals(modifier)) {
            forecastWord = "thunderstorms";
        }
        return new Condition(null, forecastWord, text(presentWeather, "intensity"));
    }

    // ------------------------------------------------------------------ the gridded forecast

    /** {@code hours} hours of forecast, starting with the hour that {@code from} falls in. */
    static List<HourFacts> readHours(JsonNode answer, Instant from, int hours) {
        JsonNode properties = answer.path("properties");
        Instant firstHour = from.truncatedTo(ChronoUnit.HOURS);
        Map<Instant, Double> temperature = spreadValues(properties.path("temperature"), false);
        Map<Instant, Double> apparent = spreadValues(properties.path("apparentTemperature"), false);
        Map<Instant, Double> humidity = spreadValues(properties.path("relativeHumidity"), false);
        Map<Instant, Double> dewpoint = spreadValues(properties.path("dewpoint"), false);
        Map<Instant, Double> chance = spreadValues(properties.path("probabilityOfPrecipitation"), false);
        Map<Instant, Double> precipitation = spreadValues(properties.path("quantitativePrecipitation"), true);
        Map<Instant, Double> snow = spreadValues(properties.path("snowfallAmount"), true);
        Map<Instant, Double> ice = spreadValues(properties.path("iceAccumulation"), true);
        Map<Instant, Double> windSpeed = spreadValues(properties.path("windSpeed"), false);
        Map<Instant, Double> windGust = spreadValues(properties.path("windGust"), false);
        Map<Instant, Double> windDirection = spreadValues(properties.path("windDirection"), false);
        Map<Instant, Double> skyCover = spreadValues(properties.path("skyCover"), false);
        Map<Instant, List<Condition>> weather = spreadConditions(properties.path("weather"));

        List<HourFacts> result = new ArrayList<>();
        for (int index = 0; index < hours; index++) {
            Instant hour = firstHour.plus(index, ChronoUnit.HOURS);
            if (!temperature.containsKey(hour)) {
                continue; // past the end of the forecast
            }
            result.add(new HourFacts(hour, temperature.get(hour), apparent.get(hour), humidity.get(hour),
                    dewpoint.get(hour), toInteger(chance.get(hour)), weather.getOrDefault(hour, List.of()),
                    precipitation.get(hour), snow.get(hour), ice.get(hour), windSpeed.get(hour), windGust.get(hour),
                    windDirection.get(hour), toInteger(skyCover.get(hour))));
        }
        return result;
    }

    /**
     * The API gives each value for a period such as "2026-12-22T03:00:00+00:00/PT3H". This gives every hour of it the
     * value, or, for an amount that falls over the period, an equal share.
     */
    private static Map<Instant, Double> spreadValues(JsonNode series, boolean amountOverPeriod) {
        Map<Instant, Double> byHour = new HashMap<>();
        for (JsonNode entry : series.path("values")) {
            JsonNode value = entry.path("value");
            if (value.isNull() || !value.isNumber()) {
                continue;
            }
            List<Instant> hoursCovered = hoursOf(text(entry, "validTime"));
            double share = amountOverPeriod ? value.asDouble() / hoursCovered.size() : value.asDouble();
            hoursCovered.forEach(hour -> byHour.put(hour, share));
        }
        return byHour;
    }

    private static Map<Instant, List<Condition>> spreadConditions(JsonNode series) {
        Map<Instant, List<Condition>> byHour = new HashMap<>();
        for (JsonNode entry : series.path("values")) {
            List<Condition> conditions = new ArrayList<>();
            for (JsonNode item : entry.path("value")) {
                String weather = text(item, "weather");
                if (weather != null) {
                    conditions.add(new Condition(text(item, "coverage"), weather, text(item, "intensity")));
                }
            }
            hoursOf(text(entry, "validTime")).forEach(hour -> byHour.put(hour, conditions));
        }
        return byHour;
    }

    /** The whole hours an ISO-8601 interval such as "2026-12-22T03:00:00+00:00/P1DT2H" covers. */
    static List<Instant> hoursOf(String validTime) {
        if (validTime == null || !validTime.contains("/")) {
            return List.of();
        }
        String[] parts = validTime.split("/", 2);
        Instant start = OffsetDateTime.parse(parts[0]).toInstant().truncatedTo(ChronoUnit.HOURS);
        long hourCount = Math.max(1, Duration.parse(parts[1]).toHours());
        List<Instant> hours = new ArrayList<>();
        for (long index = 0; index < hourCount; index++) {
            hours.add(start.plus(index, ChronoUnit.HOURS));
        }
        return hours;
    }

    // ------------------------------------------------------------------ the seven-day forecast

    static List<PeriodFacts> readPeriods(JsonNode answer) {
        List<PeriodFacts> periods = new ArrayList<>();
        for (JsonNode period : answer.path("properties").path("periods")) {
            JsonNode temperature = period.path("temperature");
            JsonNode chance = period.path("probabilityOfPrecipitation").path("value");
            String start = text(period, "startTime");
            periods.add(new PeriodFacts(
                    text(period, "name"),
                    start == null ? null : OffsetDateTime.parse(start),
                    period.path("isDaytime").asBoolean(),
                    temperature.isNumber() ? temperature.asInt() : null,
                    chance.isNumber() ? chance.asInt() : null,
                    text(period, "windSpeed"),
                    text(period, "windDirection"),
                    text(period, "shortForecast"),
                    text(period, "detailedForecast")));
        }
        return periods;
    }

    // ------------------------------------------------------------------ alerts

    private static final List<String> SEVERITY_ORDER = List.of("Extreme", "Severe", "Moderate", "Minor", "Unknown");

    /** The alerts in effect, the most severe first. */
    static List<AlertFacts> readAlerts(JsonNode answer) {
        List<AlertFacts> alerts = new ArrayList<>();
        for (JsonNode feature : answer.path("features")) {
            JsonNode properties = feature.path("properties");
            String event = text(properties, "event");
            if (event == null) {
                continue;
            }
            OffsetDateTime onset = time(properties, "onset");
            OffsetDateTime ends = time(properties, "ends");
            alerts.add(new AlertFacts(
                    event,
                    text(properties, "headline"),
                    text(properties, "severity"),
                    text(properties, "description"),
                    text(properties, "instruction"),
                    time(properties, "sent"),
                    onset != null ? onset : time(properties, "effective"),
                    ends != null ? ends : time(properties, "expires"),
                    text(properties, "senderName")));
        }
        alerts.sort(Comparator.comparingInt(alert -> severityRank(alert.severity())));
        return alerts;
    }

    private static int severityRank(String severity) {
        int rank = SEVERITY_ORDER.indexOf(severity);
        return rank < 0 ? SEVERITY_ORDER.size() : rank;
    }

    // ------------------------------------------------------------------ describing precipitation

    /** Weather words that are something falling, in the order the most important one wins. */
    private static final Map<String, PrecipitationKind> FALLING = Map.ofEntries(
            Map.entry("thunderstorms", PrecipitationKind.THUNDERSTORMS),
            Map.entry("freezing_rain", PrecipitationKind.FREEZING_RAIN),
            Map.entry("freezing_drizzle", PrecipitationKind.FREEZING_DRIZZLE),
            Map.entry("freezing_spray", PrecipitationKind.FREEZING_DRIZZLE),
            Map.entry("sleet", PrecipitationKind.SLEET),
            Map.entry("ice_pellets", PrecipitationKind.SLEET),
            Map.entry("hail", PrecipitationKind.HAIL),
            Map.entry("snow", PrecipitationKind.SNOW),
            Map.entry("snow_showers", PrecipitationKind.SNOW),
            Map.entry("rain", PrecipitationKind.RAIN),
            Map.entry("rain_showers", PrecipitationKind.RAIN),
            Map.entry("drizzle", PrecipitationKind.DRIZZLE));

    private static final List<PrecipitationKind> KIND_PRIORITY = List.of(
            PrecipitationKind.THUNDERSTORMS, PrecipitationKind.FREEZING_RAIN, PrecipitationKind.FREEZING_DRIZZLE,
            PrecipitationKind.SLEET, PrecipitationKind.HAIL, PrecipitationKind.RAIN_AND_SNOW, PrecipitationKind.SNOW,
            PrecipitationKind.RAIN, PrecipitationKind.DRIZZLE);

    static boolean isFalling(Condition condition) {
        return FALLING.containsKey(condition.weather());
    }

    static PrecipitationKind precipitationKind(List<Condition> conditions) {
        Set<PrecipitationKind> kinds = new LinkedHashSet<>();
        for (Condition condition : conditions) {
            PrecipitationKind kind = FALLING.get(condition.weather());
            if (kind != null) {
                kinds.add(kind);
            }
        }
        if (kinds.contains(PrecipitationKind.RAIN) && kinds.contains(PrecipitationKind.SNOW)) {
            kinds.add(PrecipitationKind.RAIN_AND_SNOW);
        }
        return KIND_PRIORITY.stream().filter(kinds::contains).findFirst().orElse(PrecipitationKind.NONE);
    }

    /**
     * Words for what is falling, such as "Chance of light snow" or "Rain and snow likely"; null when nothing is.
     * The first falling item gives the coverage and intensity, the others are added by name.
     */
    static String describePrecipitation(List<Condition> conditions) {
        List<Condition> falling = conditions.stream().filter(NationalWeatherServiceReader::isFalling).toList();
        if (falling.isEmpty()) {
            return null;
        }
        Condition first = falling.get(0);
        StringBuilder what = new StringBuilder();
        String intensity = intensityWords(first.intensity());
        if (intensity != null) {
            what.append(intensity).append(' ');
        }
        what.append(weatherWords(first.weather()));
        Set<String> others = new LinkedHashSet<>();
        for (Condition other : falling.subList(1, falling.size())) {
            if (!other.weather().equals(first.weather())) {
                others.add(weatherWords(other.weather()));
            }
        }
        others.forEach(other -> what.append(" and ").append(other));
        return capitalize(withCoverage(first.coverage(), what.toString()));
    }

    /** Fog, haze, smoke or blowing snow, which the sky's description shows instead of clouds; null when none. */
    static String obscuringWeather(List<Condition> conditions) {
        for (Condition condition : conditions) {
            switch (condition.weather()) {
                case "fog", "freezing_fog", "ice_fog", "haze", "smoke", "blowing_snow", "blowing_dust",
                     "blowing_sand", "dust", "volcanic_ash" -> {
                    return capitalize(weatherWords(condition.weather()));
                }
                default -> {
                }
            }
        }
        return null;
    }

    private static String withCoverage(String coverage, String what) {
        if (coverage == null) {
            return what;
        }
        return switch (coverage) {
            case "slight_chance" -> "slight chance of " + what;
            case "chance" -> "chance of " + what;
            case "likely" -> what + " likely";
            case "definite" -> what;
            default -> coverage.replace('_', ' ') + " " + what; // patchy, areas, scattered, isolated, periods of...
        };
    }

    private static String intensityWords(String intensity) {
        if (intensity == null || "moderate".equals(intensity)) {
            return null;
        }
        return intensity.replace('_', ' ');
    }

    private static String weatherWords(String weather) {
        return weather.replace('_', ' ');
    }

    static String capitalize(String text) {
        return text == null || text.isEmpty() ? text : text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1);
    }

    // ------------------------------------------------------------------ JSON helpers

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    /** A {"unitCode": ..., "value": ...} reading; null when the value is missing. */
    private static Double measurement(JsonNode node, String field) {
        JsonNode value = node.path(field).path("value");
        return value.isNumber() ? value.asDouble() : null;
    }

    private static OffsetDateTime time(JsonNode node, String field) {
        String value = text(node, field);
        return value == null ? null : OffsetDateTime.parse(value);
    }

    private static Integer toInteger(Double value) {
        return value == null ? null : (int) Math.round(value);
    }
}
