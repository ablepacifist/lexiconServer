package lexicon.logic;

import com.fasterxml.jackson.databind.JsonNode;
import lexicon.data.IWeatherLocationDatabase;
import lexicon.logic.NationalWeatherServiceReader.AlertFacts;
import lexicon.logic.NationalWeatherServiceReader.HourFacts;
import lexicon.logic.NationalWeatherServiceReader.Observation;
import lexicon.logic.NationalWeatherServiceReader.PeriodFacts;
import lexicon.logic.NationalWeatherServiceReader.Point;
import lexicon.object.PrecipitationKind;
import lexicon.object.WeatherLocation;
import lexicon.object.WeatherReport;
import lexicon.object.WeatherUnits;
import lexicon.service.NationalWeatherServiceClient;
import lexicon.service.NationalWeatherServiceClient.NationalWeatherServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * The weather feature's rules. The only class that reads or writes the players' weather locations (with the alert
 * watcher) and the only one that asks the National Weather Service anything.
 *
 * Answers are kept for a while, so many players near each other cost one request, and when the National Weather
 * Service is down the last answer is shown, marked stale, for up to {@link #LONGEST_STALE}.
 */
@Service
public class WeatherManager implements WeatherManagerService {

    static final int HOURS_SHOWN = 48;

    /** How long each kind of answer is kept before it is fetched again. */
    static final Duration POINT_FRESH = Duration.ofHours(24);
    static final Duration OBSERVATION_FRESH = Duration.ofMinutes(10);
    static final Duration GRID_FRESH = Duration.ofMinutes(15);
    static final Duration FORECAST_FRESH = Duration.ofMinutes(30);
    static final Duration ALERTS_FRESH = Duration.ofMinutes(5);
    static final Duration LONGEST_STALE = Duration.ofHours(6);

    /** A station reading older than this is ignored, and this hour's forecast is shown instead. */
    static final Duration OLDEST_OBSERVATION = Duration.ofHours(2);

    /** An hour counts as wet when something is expected to fall and the chance is at least this. */
    static final int LIKELY_CHANCE = 40;

    private static final int MAX_CACHED_ANSWERS = 1_000;

    static final String NOT_COVERED = "The National Weather Service only covers the United States and its territories."
            + " Choose a place there.";
    static final String SERVICE_DOWN = "The National Weather Service isn't answering right now. Try again in a few minutes.";
    static final String WEATHER_OFF = "Weather is turned off for your account. Choose a weather location on the website"
            + " or in the app to turn it on.";

    private static final DateTimeFormatter CLOCK_TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US);
    private static final DateTimeFormatter HOUR_LABEL = DateTimeFormatter.ofPattern("h a", Locale.US);
    private static final DateTimeFormatter DAY_LABEL = DateTimeFormatter.ofPattern("EEE", Locale.US);
    private static final DateTimeFormatter DAY_AND_TIME = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.US);
    private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.US);
    private static final String[] COMPASS = {"N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
            "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW"};

    private final IWeatherLocationDatabase locationDatabase;
    private final NationalWeatherServiceClient weatherService;
    private final Clock clock;
    private final ExecutorService fetchers = Executors.newFixedThreadPool(4, runnable -> {
        Thread thread = new Thread(runnable, "weather-fetch");
        thread.setDaemon(true);
        return thread;
    });

    /** Answers from the National Weather Service, by what was asked. */
    private final Map<String, Stored> answers = new ConcurrentHashMap<>();

    private record Stored(JsonNode answer, Instant fetchedAt) {
    }

    /** An answer and when it was fetched; {@code stale} when a fresh one could not be had. */
    private record Fetched(JsonNode answer, Instant fetchedAt, boolean stale) {
    }

    @Autowired
    public WeatherManager(IWeatherLocationDatabase locationDatabase, NationalWeatherServiceClient weatherService) {
        this(locationDatabase, weatherService, Clock.systemDefaultZone());
    }

    WeatherManager(IWeatherLocationDatabase locationDatabase, NationalWeatherServiceClient weatherService, Clock clock) {
        this.locationDatabase = locationDatabase;
        this.weatherService = weatherService;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ settings

    @Override
    public Map<String, Object> getSettings(int playerId) {
        WeatherLocation location = locationDatabase.getLocation(playerId);
        Map<String, Object> response = success();
        response.put("enabled", location != null);
        if (location != null) {
            response.put("location", describe(location));
        }
        return response;
    }

    @Override
    public Map<String, Object> saveSettings(int playerId, Double latitude, Double longitude, String units,
                                            Boolean followDeviceLocation) {
        WeatherLocation saved = locationDatabase.getLocation(playerId);
        WeatherUnits chosenUnits;
        if (units == null) {
            chosenUnits = saved == null ? WeatherUnits.IMPERIAL : saved.units();
        } else {
            chosenUnits = parseUnits(units);
            if (chosenUnits == null) {
                return refused(400, "Choose IMPERIAL or METRIC units.");
            }
        }
        boolean follow = followDeviceLocation != null ? followDeviceLocation : saved != null && saved.followDeviceLocation();

        double chosenLatitude;
        double chosenLongitude;
        String placeName;
        if (latitude == null && longitude == null) {
            if (saved == null) {
                return refused(400, "Choose a place for the weather first.");
            }
            chosenLatitude = saved.latitude();
            chosenLongitude = saved.longitude();
            placeName = saved.placeName();
        } else {
            if (!isValidPosition(latitude, longitude)) {
                return refused(400, "That isn't a valid place on the map.");
            }
            chosenLatitude = round(latitude);
            chosenLongitude = round(longitude);
            try {
                Point point = point(chosenLatitude, chosenLongitude);
                placeName = point.placeName() != null ? point.placeName()
                        : String.format(Locale.ROOT, "%.2f, %.2f", chosenLatitude, chosenLongitude);
            } catch (NationalWeatherServiceException e) {
                return e.getStatusCode() == 404 ? refused(400, NOT_COVERED)
                        : refused(503, "The National Weather Service couldn't check that place right now."
                        + " Try again in a few minutes.");
            }
        }
        locationDatabase.saveLocation(new WeatherLocation(playerId, chosenLatitude, chosenLongitude, placeName,
                chosenUnits, follow, LocalDateTime.now(clock)));
        return getSettings(playerId);
    }

    @Override
    public Map<String, Object> turnOff(int playerId) {
        locationDatabase.deleteLocation(playerId);
        return getSettings(playerId);
    }

    // ------------------------------------------------------------------ the weather

    @Override
    public Map<String, Object> getWeather(int playerId, Double deviceLatitude, Double deviceLongitude) {
        WeatherLocation location = locationDatabase.getLocation(playerId);
        Map<String, Object> response = success();
        response.put("enabled", location != null);
        if (location == null) {
            return response;
        }
        try {
            ReportForPlace report = reportFor(location, deviceLatitude, deviceLongitude);
            response.put("weather", report.report);
            response.put("usingDeviceLocation", report.usingDeviceLocation);
            return response;
        } catch (NationalWeatherServiceException e) {
            return refused(503, SERVICE_DOWN);
        }
    }

    @Override
    public Map<String, Object> getSpokenWeather(int playerId, String question, Double deviceLatitude,
                                                Double deviceLongitude) {
        WeatherLocation location = locationDatabase.getLocation(playerId);
        Map<String, Object> response = success();
        response.put("enabled", location != null);
        if (location == null) {
            response.put("text", WEATHER_OFF);
            return response;
        }
        try {
            ReportForPlace report = reportFor(location, deviceLatitude, deviceLongitude);
            response.put("text", WeatherSpeech.answer(report.report, question, ZonedDateTime.now(clock.withZone(report.zone))));
            return response;
        } catch (NationalWeatherServiceException e) {
            response.put("text", SERVICE_DOWN);
            return response;
        }
    }

    /** The alerts in effect at a saved place, for the alert watcher. Throws when they can't be had. */
    List<AlertFacts> activeAlerts(WeatherLocation location) {
        Fetched alerts = fetch("alerts:" + positionKey(location.latitude(), location.longitude()), ALERTS_FRESH,
                () -> weatherService.activeAlerts(location.latitude(), location.longitude()));
        return NationalWeatherServiceReader.readAlerts(alerts.answer);
    }

    private record ReportForPlace(WeatherReport report, ZoneId zone, boolean usingDeviceLocation) {
    }

    private ReportForPlace reportFor(WeatherLocation location, Double deviceLatitude, Double deviceLongitude) {
        if (location.followDeviceLocation() && isValidPosition(deviceLatitude, deviceLongitude)) {
            double latitude = round(deviceLatitude);
            double longitude = round(deviceLongitude);
            try {
                Point point = point(latitude, longitude);
                return build(point, latitude, longitude, point.placeName(), location.units(), true);
            } catch (NationalWeatherServiceException e) {
                if (e.getStatusCode() != 404) {
                    throw e;
                }
                // Outside the area the National Weather Service covers: the saved place still works
            }
        }
        Point point = point(location.latitude(), location.longitude());
        return build(point, location.latitude(), location.longitude(), location.placeName(), location.units(), false);
    }

    private Point point(double latitude, double longitude) {
        Fetched fetched = fetch("point:" + positionKey(latitude, longitude), POINT_FRESH,
                () -> weatherService.point(latitude, longitude));
        return NationalWeatherServiceReader.readPoint(fetched.answer);
    }

    private ReportForPlace build(Point point, double latitude, double longitude, String placeName,
                                 WeatherUnits units, boolean usingDeviceLocation) {
        ZoneId zone = point.timeZone();
        String forecastUrl = point.forecastUrl() + (units == WeatherUnits.METRIC ? "?units=si" : "");

        // The four parts don't depend on each other, so they are fetched at the same time
        CompletableFuture<Fetched> grid = inBackground(() ->
                fetch(point.gridDataUrl(), GRID_FRESH, () -> weatherService.get(point.gridDataUrl())));
        CompletableFuture<Fetched> forecast = inBackground(() ->
                fetch(forecastUrl, FORECAST_FRESH, () -> weatherService.get(forecastUrl)));
        CompletableFuture<Fetched> alerts = inBackground(() ->
                fetch("alerts:" + positionKey(latitude, longitude), ALERTS_FRESH,
                        () -> weatherService.activeAlerts(latitude, longitude)));
        CompletableFuture<Fetched> observation = inBackground(() -> {
            Fetched stations = fetch(point.stationsUrl(), POINT_FRESH, () -> weatherService.get(point.stationsUrl()));
            List<String> stationIds = NationalWeatherServiceReader.readStationIds(stations.answer);
            if (stationIds.isEmpty()) {
                throw new NationalWeatherServiceException(404, "No weather station near this place");
            }
            String stationId = stationIds.get(0);
            return fetch("observation:" + stationId, OBSERVATION_FRESH, () -> weatherService.latestObservation(stationId));
        });

        Fetched gridAnswer = await(grid); // the hours are the heart of the report, so without them there is none
        Fetched forecastAnswer = awaitOrNull(forecast);
        Fetched alertsAnswer = awaitOrNull(alerts);
        Fetched observationAnswer = awaitOrNull(observation);

        Instant now = clock.instant();
        List<HourFacts> hours = NationalWeatherServiceReader.readHours(gridAnswer.answer, now, HOURS_SHOWN);
        Observation reading = observationAnswer == null ? null
                : NationalWeatherServiceReader.readObservation(observationAnswer.answer);
        if (reading != null && (reading.observedAt() == null
                || Duration.between(reading.observedAt(), now).compareTo(OLDEST_OBSERVATION) > 0)) {
            reading = null;
        }
        List<PeriodFacts> periods = forecastAnswer == null ? List.of()
                : NationalWeatherServiceReader.readPeriods(forecastAnswer.answer);
        List<AlertFacts> alertFacts = alertsAnswer == null ? List.of()
                : NationalWeatherServiceReader.readAlerts(alertsAnswer.answer);

        Units unitSet = Units.of(units);
        Map<LocalDate, SunDay> sunDays = new HashMap<>();
        List<WeatherReport.Hour> hourRows = new ArrayList<>();
        for (HourFacts hour : hours) {
            ZonedDateTime start = hour.start().atZone(zone);
            boolean daytime = sunDay(sunDays, start.toLocalDate(), latitude, longitude, zone).isDaytime(start);
            hourRows.add(hourRow(hour, start, daytime, unitSet));
        }

        HourFacts thisHour = hours.isEmpty() ? null : hours.get(0);
        ZonedDateTime localNow = now.atZone(zone);
        boolean daytimeNow = sunDay(sunDays, localNow.toLocalDate(), latitude, longitude, zone).isDaytime(localNow);
        WeatherReport.Current current = current(reading, thisHour, daytimeNow, unitSet, zone);
        PrecipitationKind fallingNow = current.precipitationKind();
        String summary = precipitationSummary(hours, fallingNow, localNow, unitSet);

        List<WeatherReport.Period> periodRows = periods.stream().map(period -> new WeatherReport.Period(
                period.name(), period.start() == null ? null : period.start().toString(), period.daytime(),
                period.temperature(), period.precipitationChance(), periodWind(period), period.shortForecast(),
                period.detailedForecast())).toList();
        List<WeatherReport.Alert> alertRows = alertFacts.stream().map(alert -> new WeatherReport.Alert(
                alert.event(), alert.headline(), alert.severity(), alert.description(), alert.instruction(),
                alert.starts() == null ? null : DAY_AND_TIME.format(alert.starts().atZoneSameInstant(zone)),
                alert.ends() == null ? null : DAY_AND_TIME.format(alert.ends().atZoneSameInstant(zone)),
                alert.sender())).toList();
        SunDay today = sunDay(sunDays, localNow.toLocalDate(), latitude, longitude, zone);
        WeatherReport.Sun sun = new WeatherReport.Sun(
                today.sunrise == null ? null : CLOCK_TIME.format(today.sunrise),
                today.sunset == null ? null : CLOCK_TIME.format(today.sunset));

        // A point is kept for a day and hardly ever changes, so only the weather parts count towards the report's age
        boolean stale = false;
        Instant updatedAt = gridAnswer.fetchedAt;
        for (Fetched part : new Fetched[]{gridAnswer, forecastAnswer, alertsAnswer, observationAnswer}) {
            if (part == null) {
                stale = true; // this part could not be had at all
            } else if (part.stale) {
                stale = true;
                if (part.fetchedAt.isBefore(updatedAt)) {
                    updatedAt = part.fetchedAt;
                }
            }
        }

        WeatherReport report = new WeatherReport(placeName, units, unitSet.temperatureUnit, unitSet.speedUnit,
                unitSet.amountUnit, CLOCK_TIME.format(updatedAt.atZone(zone)), stale, summary, current, hourRows,
                periodRows, alertRows, sun);
        return new ReportForPlace(report, zone, usingDeviceLocation);
    }

    // ------------------------------------------------------------------ building the rows

    private WeatherReport.Hour hourRow(HourFacts hour, ZonedDateTime start, boolean daytime, Units units) {
        Integer windSpeed = units.speed(hour.windSpeed());
        Integer windGust = units.speed(hour.windGust());
        String windDirection = compass(hour.windDegrees());
        String obscuring = NationalWeatherServiceReader.obscuringWeather(hour.conditions());
        return new WeatherReport.Hour(
                start.toOffsetDateTime().toString(),
                HOUR_LABEL.format(start),
                DAY_LABEL.format(start),
                units.temperature(hour.temperature()),
                units.temperature(hour.apparentTemperature()),
                roundToInteger(hour.humidity()),
                hour.precipitationChance(),
                NationalWeatherServiceReader.precipitationKind(hour.conditions()),
                NationalWeatherServiceReader.describePrecipitation(hour.conditions()),
                units.amount(hour.precipitationAmount()),
                units.amount(hour.snowAmount()),
                units.amount(hour.iceAmount()),
                windSpeed,
                windGust,
                windDirection,
                windText(windSpeed, windGust, windDirection, units),
                hour.skyCover(),
                obscuring != null ? obscuring : skyWords(hour.skyCover(), daytime),
                daytime);
    }

    /** The station's reading, with this hour's forecast for whatever it lacks; only the forecast when it is too old. */
    private WeatherReport.Current current(Observation reading, HourFacts thisHour, boolean daytime, Units units,
                                          ZoneId zone) {
        Double temperature = pick(reading == null ? null : reading.temperature(), thisHour == null ? null : thisHour.temperature());
        Double feelsLike = reading == null ? null
                : reading.windChill() != null ? reading.windChill()
                : reading.heatIndex() != null ? reading.heatIndex()
                : reading.temperature();
        feelsLike = pick(feelsLike, thisHour == null ? null : thisHour.apparentTemperature());
        Double humidity = pick(reading == null ? null : reading.humidity(), thisHour == null ? null : thisHour.humidity());
        Double dewpoint = pick(reading == null ? null : reading.dewpoint(), thisHour == null ? null : thisHour.dewpoint());
        Double windSpeedKmh = pick(reading == null ? null : reading.windSpeed(), thisHour == null ? null : thisHour.windSpeed());
        Double windGustKmh = reading != null ? reading.windGust() : thisHour == null ? null : thisHour.windGust();
        Double windDegrees = pick(reading == null ? null : reading.windDegrees(), thisHour == null ? null : thisHour.windDegrees());

        List<NationalWeatherServiceReader.Condition> falling = reading != null ? reading.conditions() : List.of();
        PrecipitationKind kind = NationalWeatherServiceReader.precipitationKind(falling);
        String precipitation = NationalWeatherServiceReader.describePrecipitation(falling);
        if (reading == null && thisHour != null && isWet(thisHour)) {
            // No station reading: what this hour's forecast says is falling
            kind = NationalWeatherServiceReader.precipitationKind(thisHour.conditions());
            precipitation = NationalWeatherServiceReader.describePrecipitation(thisHour.conditions());
        }

        String description = reading == null ? null : sentenceCase(reading.description());
        if (description == null) {
            description = precipitation != null ? precipitation
                    : thisHour == null ? null
                    : skyWords(thisHour.skyCover(), daytime);
        }
        Integer windSpeed = units.speed(windSpeedKmh);
        Integer windGust = units.speed(windGustKmh);
        String windDirection = compass(windDegrees);
        return new WeatherReport.Current(description, units.temperature(temperature), units.temperature(feelsLike),
                roundToInteger(humidity), units.temperature(dewpoint), windSpeed, windGust, windDirection,
                windText(windSpeed, windGust, windDirection, units), kind, precipitation,
                thisHour == null ? null : thisHour.precipitationChance(),
                reading == null ? null : CLOCK_TIME.format(reading.observedAt().atZone(zone)),
                reading == null ? null : reading.station());
    }

    /**
     * When precipitation starts or stops in the next two days, and how much snow falls, such as
     * "Snow likely starting around 6 AM tomorrow. About 6 inches of snow in the next two days."
     */
    static String precipitationSummary(List<HourFacts> hours, PrecipitationKind fallingNow, ZonedDateTime now,
                                       Units units) {
        if (hours.isEmpty()) {
            return null;
        }
        StringBuilder summary = new StringBuilder();
        boolean wetNow = fallingNow != PrecipitationKind.NONE || isWet(hours.get(0));
        if (wetNow) {
            PrecipitationKind kind = fallingNow != PrecipitationKind.NONE ? fallingNow
                    : NationalWeatherServiceReader.precipitationKind(hours.get(0).conditions());
            HourFacts end = hours.stream().skip(1).filter(hour -> !isWet(hour)).findFirst().orElse(null);
            summary.append(kindWords(kind)).append(end == null ? " for the next two days."
                    : " until about " + timePhrase(end.start().atZone(now.getZone()), now) + ".");
        } else {
            HourFacts start = hours.stream().filter(WeatherManager::isWet).findFirst().orElse(null);
            if (start == null) {
                summary.append("No precipitation expected in the next two days.");
            } else {
                summary.append(kindWords(NationalWeatherServiceReader.precipitationKind(start.conditions())))
                        .append(" likely starting around ").append(timePhrase(start.start().atZone(now.getZone()), now))
                        .append('.');
            }
        }
        double snowMillimetres = hours.stream().map(HourFacts::snowAmount)
                .filter(amount -> amount != null).mapToDouble(Double::doubleValue).sum();
        String snowTotal = units.snowTotal(snowMillimetres);
        if (snowTotal != null) {
            summary.append(" About ").append(snowTotal).append(" of snow in the next two days.");
        }
        return summary.toString();
    }

    static boolean isWet(HourFacts hour) {
        return hour.precipitationChance() != null && hour.precipitationChance() >= LIKELY_CHANCE
                && NationalWeatherServiceReader.precipitationKind(hour.conditions()) != PrecipitationKind.NONE;
    }

    /** "3 PM" today, "6 AM tomorrow", or "6 AM Thursday". */
    private static String timePhrase(ZonedDateTime time, ZonedDateTime now) {
        String hour = HOUR_LABEL.format(time);
        LocalDate day = time.toLocalDate();
        if (day.equals(now.toLocalDate())) {
            return hour;
        }
        if (day.equals(now.toLocalDate().plusDays(1))) {
            return hour + " tomorrow";
        }
        return hour + " " + WEEKDAY.format(time);
    }

    static String kindWords(PrecipitationKind kind) {
        return switch (kind) {
            case RAIN -> "Rain";
            case DRIZZLE -> "Drizzle";
            case SNOW -> "Snow";
            case RAIN_AND_SNOW -> "Rain and snow";
            case SLEET -> "Sleet";
            case FREEZING_RAIN -> "Freezing rain";
            case FREEZING_DRIZZLE -> "Freezing drizzle";
            case HAIL -> "Hail";
            case THUNDERSTORMS -> "Thunderstorms";
            case NONE -> "No precipitation";
        };
    }

    private static String periodWind(PeriodFacts period) {
        if (period.windSpeed() == null) {
            return null;
        }
        return period.windDirection() == null ? period.windSpeed() : period.windDirection() + " " + period.windSpeed();
    }

    static String windText(Integer speed, Integer gust, String direction, Units units) {
        if (speed == null) {
            return null;
        }
        if (speed < 1) {
            return "Calm";
        }
        StringBuilder text = new StringBuilder();
        if (direction != null) {
            text.append(direction).append(' ');
        }
        text.append(speed).append(' ').append(units.speedUnit);
        if (gust != null && gust > speed) {
            text.append(", gusts ").append(gust).append(' ').append(units.speedUnit);
        }
        return text.toString();
    }

    /** The National Weather Service's own words for how much of the sky is covered. */
    static String skyWords(Integer skyCover, boolean daytime) {
        if (skyCover == null) {
            return null;
        }
        if (skyCover <= 12) {
            return daytime ? "Sunny" : "Clear";
        }
        if (skyCover <= 37) {
            return daytime ? "Mostly sunny" : "Mostly clear";
        }
        if (skyCover <= 62) {
            return "Partly cloudy";
        }
        if (skyCover <= 87) {
            return "Mostly cloudy";
        }
        return "Cloudy";
    }

    static String compass(Double degrees) {
        if (degrees == null) {
            return null;
        }
        int index = (int) Math.round(((degrees % 360) + 360) % 360 / 22.5) % 16;
        return COMPASS[index];
    }

    /** "Light Snow and Fog" as "Light snow and fog". */
    private static String sentenceCase(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return NationalWeatherServiceReader.capitalize(text.trim().toLowerCase(Locale.ROOT));
    }

    // ------------------------------------------------------------------ units

    /** Conversion from the National Weather Service's metric units into the player's. */
    static final class Units {
        final WeatherUnits units;
        final String temperatureUnit;
        final String speedUnit;
        final String amountUnit;

        private Units(WeatherUnits units) {
            this.units = units;
            boolean imperial = units == WeatherUnits.IMPERIAL;
            this.temperatureUnit = imperial ? "°F" : "°C";
            this.speedUnit = imperial ? "mph" : "km/h";
            this.amountUnit = imperial ? "in" : "mm";
        }

        static Units of(WeatherUnits units) {
            return new Units(units);
        }

        Integer temperature(Double celsius) {
            if (celsius == null) {
                return null;
            }
            return (int) Math.round(units == WeatherUnits.IMPERIAL ? celsius * 9 / 5 + 32 : celsius);
        }

        Integer speed(Double kilometresPerHour) {
            if (kilometresPerHour == null) {
                return null;
            }
            return (int) Math.round(units == WeatherUnits.IMPERIAL ? kilometresPerHour / 1.609344 : kilometresPerHour);
        }

        /** Inches to two decimals, or millimetres to one. */
        Double amount(Double millimetres) {
            if (millimetres == null) {
                return null;
            }
            return units == WeatherUnits.IMPERIAL ? Math.round(millimetres / 25.4 * 100) / 100.0
                    : Math.round(millimetres * 10) / 10.0;
        }

        /** "6 inches" or "15 centimeters" of snow, or null when it is less than a tenth of an inch. */
        String snowTotal(double millimetres) {
            if (millimetres < 2.5) {
                return null;
            }
            if (units == WeatherUnits.IMPERIAL) {
                double inches = millimetres / 25.4;
                if (inches < 1) {
                    return String.format(Locale.ROOT, "%.1f inches", inches);
                }
                double halves = Math.round(inches * 2) / 2.0;
                String number = halves == Math.floor(halves) ? String.valueOf((long) halves) : String.valueOf(halves);
                return number + (halves == 1 ? " inch" : " inches");
            }
            long centimetres = Math.max(1, Math.round(millimetres / 10));
            return centimetres + (centimetres == 1 ? " centimeter" : " centimeters");
        }
    }

    // ------------------------------------------------------------------ the sun

    private static final class SunDay {
        final ZonedDateTime sunrise;
        final ZonedDateTime sunset;

        SunDay(ZonedDateTime sunrise, ZonedDateTime sunset) {
            this.sunrise = sunrise;
            this.sunset = sunset;
        }

        boolean isDaytime(ZonedDateTime time) {
            if (sunrise == null || sunset == null) {
                return sunrise == null && sunset == null && time.getMonthValue() >= 4 && time.getMonthValue() <= 9;
            }
            return !time.isBefore(sunrise) && time.isBefore(sunset);
        }
    }

    private static SunDay sunDay(Map<LocalDate, SunDay> days, LocalDate date, double latitude, double longitude,
                                 ZoneId zone) {
        return days.computeIfAbsent(date, day -> new SunDay(SunTimes.sunrise(day, latitude, longitude, zone),
                SunTimes.sunset(day, latitude, longitude, zone)));
    }

    // ------------------------------------------------------------------ fetching and keeping answers

    private Fetched fetch(String key, Duration freshFor, Supplier<JsonNode> request) {
        Instant now = clock.instant();
        Stored stored = answers.get(key);
        if (stored != null && stored.fetchedAt.plus(freshFor).isAfter(now)) {
            return new Fetched(stored.answer, stored.fetchedAt, false);
        }
        try {
            JsonNode answer = request.get();
            if (answers.size() >= MAX_CACHED_ANSWERS) {
                answers.values().removeIf(old -> old.fetchedAt.plus(LONGEST_STALE).isBefore(now));
            }
            answers.put(key, new Stored(answer, now));
            return new Fetched(answer, now, false);
        } catch (NationalWeatherServiceException e) {
            // A place outside the area is not an outage, so an old answer is no use there
            if (e.getStatusCode() != 404 && stored != null && stored.fetchedAt.plus(LONGEST_STALE).isAfter(now)) {
                return new Fetched(stored.answer, stored.fetchedAt, true);
            }
            throw e;
        }
    }

    private CompletableFuture<Fetched> inBackground(Supplier<Fetched> work) {
        return CompletableFuture.supplyAsync(work, fetchers);
    }

    private static Fetched await(CompletableFuture<Fetched> pending) {
        try {
            return pending.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    private static Fetched awaitOrNull(CompletableFuture<Fetched> pending) {
        try {
            return await(pending);
        } catch (NationalWeatherServiceException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ helpers

    static double round(double degrees) {
        return Math.round(degrees * 100) / 100.0;
    }

    private static String positionKey(double latitude, double longitude) {
        return String.format(Locale.ROOT, "%.2f,%.2f", latitude, longitude);
    }

    private static boolean isValidPosition(Double latitude, Double longitude) {
        return latitude != null && longitude != null && Double.isFinite(latitude) && Double.isFinite(longitude)
                && latitude >= -90 && latitude <= 90 && longitude >= -180 && longitude <= 180;
    }

    private static WeatherUnits parseUnits(String units) {
        for (WeatherUnits candidate : WeatherUnits.values()) {
            if (candidate.name().equalsIgnoreCase(units.trim())) {
                return candidate;
            }
        }
        return null;
    }

    private static Double pick(Double preferred, Double fallback) {
        return preferred != null ? preferred : fallback;
    }

    private static Integer roundToInteger(Double value) {
        return value == null ? null : (int) Math.round(value);
    }

    private static Map<String, Object> describe(WeatherLocation location) {
        Map<String, Object> description = new HashMap<>();
        description.put("latitude", location.latitude());
        description.put("longitude", location.longitude());
        description.put("placeName", location.placeName());
        description.put("units", location.units());
        description.put("followDeviceLocation", location.followDeviceLocation());
        return description;
    }

    private static Map<String, Object> success() {
        Map<String, Object> response = new HashMap<>();
        response.put("status", 200);
        response.put("success", true);
        return response;
    }

    private static Map<String, Object> refused(int httpStatus, String message) {
        Map<String, Object> response = new HashMap<>();
        response.put("status", httpStatus);
        response.put("success", false);
        response.put("message", message);
        return response;
    }
}
