package lexicon.logic;

import lexicon.data.HSQLWeatherLocationDatabase;
import lexicon.logic.WeatherFixtures.FakeWeatherService;
import lexicon.logic.WeatherFixtures.MovableClock;
import lexicon.object.PrecipitationKind;
import lexicon.object.WeatherReport;
import lexicon.object.WeatherUnits;
import lexicon.utils.DatabaseConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;

import static lexicon.logic.WeatherFixtures.LATITUDE;
import static lexicon.logic.WeatherFixtures.LONGITUDE;
import static lexicon.logic.WeatherFixtures.NOW;
import static org.junit.jupiter.api.Assertions.*;

/** The weather rules, on the real table in the private in-memory test database and saved weather answers. */
class WeatherManagerTest {

    private static final int PLAYER_ID = 9101;
    private static final int OTHER_PLAYER_ID = 9102;

    private HSQLWeatherLocationDatabase locationDatabase;
    private FakeWeatherService weatherService;
    private MovableClock clock;
    private WeatherManager weatherManager;

    @BeforeEach
    void setUp() throws SQLException {
        addPlayer(PLAYER_ID, "weather-tester");
        addPlayer(OTHER_PLAYER_ID, "weather-other");
        locationDatabase = new HSQLWeatherLocationDatabase();
        locationDatabase.initializeSchema();
        weatherService = new FakeWeatherService();
        clock = new MovableClock(NOW);
        weatherManager = new WeatherManager(locationDatabase, weatherService, clock);
    }

    @AfterEach
    void tearDown() throws SQLException {
        try (Connection connection = connect(); PreparedStatement statement =
                connection.prepareStatement("DELETE FROM PUBLIC.PLAYERS WHERE id IN (?, ?)")) {
            statement.setInt(1, PLAYER_ID);
            statement.setInt(2, OTHER_PLAYER_ID);
            statement.executeUpdate(); // the locations go with them
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(DatabaseConfig.url(), "SA", DatabaseConfig.password());
    }

    private static void addPlayer(int id, String username) throws SQLException {
        try (Connection connection = connect(); PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO PUBLIC.PLAYERS (id, username, password) VALUES (?, ?, 'x')")) {
            statement.setInt(1, id);
            statement.setString(2, username);
            statement.executeUpdate();
        }
    }

    private static void assertStatus(int expected, Map<String, Object> response) {
        assertEquals(expected, response.get("status"), () -> "response was " + response);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> location(Map<String, Object> response) {
        return (Map<String, Object>) response.get("location");
    }

    private WeatherReport weatherFor(int playerId) {
        Map<String, Object> response = weatherManager.getWeather(playerId, null, null);
        assertStatus(200, response);
        return (WeatherReport) response.get("weather");
    }

    private void saveMinneapolis() {
        assertStatus(200, weatherManager.saveSettings(PLAYER_ID, LATITUDE, LONGITUDE, null, null));
    }

    // ------------------------------------------------------------------ settings

    @Test
    void weatherIsOffUntilAPlaceIsChosen() {
        Map<String, Object> settings = weatherManager.getSettings(PLAYER_ID);
        assertStatus(200, settings);
        assertEquals(false, settings.get("enabled"));

        Map<String, Object> weather = weatherManager.getWeather(PLAYER_ID, LATITUDE, LONGITUDE);
        assertStatus(200, weather);
        assertEquals(false, weather.get("enabled"));
        assertNull(weather.get("weather"));
        assertTrue(weatherService.requests.isEmpty(), "nothing is asked for a player without weather");
    }

    @Test
    void choosingAPlaceRoundsItAndNamesTheNearestTown() {
        Map<String, Object> saved = weatherManager.saveSettings(PLAYER_ID, 44.98432, -93.26871, null, null);

        assertStatus(200, saved);
        assertEquals(true, saved.get("enabled"));
        assertEquals(44.98, location(saved).get("latitude"));
        assertEquals(-93.27, location(saved).get("longitude"));
        assertEquals("Minneapolis, MN", location(saved).get("placeName"));
        assertEquals(WeatherUnits.IMPERIAL, location(saved).get("units"));
        assertEquals(false, location(saved).get("followDeviceLocation"));
    }

    @Test
    void aFirstSaveNeedsAPlace() {
        assertStatus(400, weatherManager.saveSettings(PLAYER_ID, null, null, "METRIC", true));
        assertEquals(false, weatherManager.getSettings(PLAYER_ID).get("enabled"));
    }

    @Test
    void changingUnitsOrFollowingTheDeviceKeepsThePlace() {
        saveMinneapolis();

        Map<String, Object> saved = weatherManager.saveSettings(PLAYER_ID, null, null, "metric", true);

        assertStatus(200, saved);
        assertEquals(WeatherUnits.METRIC, location(saved).get("units"));
        assertEquals(true, location(saved).get("followDeviceLocation"));
        assertEquals("Minneapolis, MN", location(saved).get("placeName"));
    }

    @Test
    void badValuesAreRefused() {
        assertStatus(400, weatherManager.saveSettings(PLAYER_ID, 95.0, LONGITUDE, null, null));
        assertStatus(400, weatherManager.saveSettings(PLAYER_ID, LATITUDE, null, null, null));
        assertStatus(400, weatherManager.saveSettings(PLAYER_ID, LATITUDE, LONGITUDE, "KELVIN", null));
        assertEquals(false, weatherManager.getSettings(PLAYER_ID).get("enabled"));
    }

    @Test
    void aPlaceOutsideTheServicesAreaIsRefused() {
        weatherService.latitudeOutsideArea = 51.51;

        Map<String, Object> refused = weatherManager.saveSettings(PLAYER_ID, 51.51, -0.13, null, null);

        assertStatus(400, refused);
        assertEquals(WeatherManager.NOT_COVERED, refused.get("message"));
    }

    @Test
    void aPlaceCannotBeCheckedWhileTheServiceIsDown() {
        weatherService.failWithStatus = 500;
        assertStatus(503, weatherManager.saveSettings(PLAYER_ID, LATITUDE, LONGITUDE, null, null));
    }

    @Test
    void turningOffRemovesThePlace() {
        saveMinneapolis();

        Map<String, Object> off = weatherManager.turnOff(PLAYER_ID);

        assertStatus(200, off);
        assertEquals(false, off.get("enabled"));
        assertEquals(false, weatherManager.getWeather(PLAYER_ID, null, null).get("enabled"));
    }

    @Test
    void eachPlayerHasTheirOwnPlace() {
        saveMinneapolis();
        assertEquals(false, weatherManager.getSettings(OTHER_PLAYER_ID).get("enabled"));
    }

    // ------------------------------------------------------------------ the report

    @Test
    void theReportIsInThePlayersUnitsAndReadyToShow() {
        saveMinneapolis();

        WeatherReport report = weatherFor(PLAYER_ID);

        assertEquals("Minneapolis, MN", report.place());
        assertEquals("°F", report.temperatureUnit());
        assertEquals("mph", report.speedUnit());
        assertEquals("in", report.amountUnit());
        assertFalse(report.stale());
        assertEquals("8:30 AM", report.updatedAt());

        WeatherReport.Current current = report.current();
        assertEquals("Cloudy", current.description());
        assertEquals(40, current.temperature()); // 4.4 °C
        assertEquals(35, current.feelsLike()); // the wind chill, 1.7 °C
        assertEquals(76, current.humidity());
        assertEquals(7, current.windSpeed()); // 11.16 km/h
        assertEquals("E", current.windDirection());
        assertEquals("E 7 mph", current.wind());
        assertEquals(PrecipitationKind.NONE, current.precipitationKind());
        assertNull(current.precipitation());
        assertEquals(20, current.precipitationChance());
        assertEquals("7:53 AM", current.observedAt());
        assertEquals("KMSP", current.station());

        assertEquals(48, report.hourly().size());
        WeatherReport.Hour first = report.hourly().get(0);
        assertEquals("2026-12-22T08:00-06:00", first.time());
        assertEquals("8 AM", first.timeLabel());
        assertEquals("Tue", first.dayLabel());
        assertEquals(PrecipitationKind.DRIZZLE, first.precipitationKind());
        assertEquals("Patchy light drizzle", first.precipitation());
        assertTrue(first.daytime());

        assertEquals("Snow likely starting around 8 AM tomorrow. About 4.5 inches of snow in the next two days.",
                report.summary());
        assertEquals("Today", report.daily().get(0).name());
        assertEquals("NNE 0 to 10 mph", report.daily().get(0).wind());

        assertEquals(1, report.alerts().size());
        assertEquals("Winter Storm Warning", report.alerts().get(0).event());
        assertEquals("Wed 6:00 AM", report.alerts().get(0).starts());
        assertEquals("Thu 6:00 AM", report.alerts().get(0).ends());

        assertNotNull(report.sun().sunrise());
        assertNotNull(report.sun().sunset());
    }

    @Test
    void nightHoursAreNotDaytime() {
        saveMinneapolis();

        WeatherReport report = weatherFor(PLAYER_ID);

        WeatherReport.Hour midnight = report.hourly().stream()
                .filter(hour -> hour.time().startsWith("2026-12-23T00:00")).findFirst().orElseThrow();
        assertFalse(midnight.daytime());
    }

    @Test
    void metricUnitsUseTheMetricForecast() {
        assertStatus(200, weatherManager.saveSettings(PLAYER_ID, LATITUDE, LONGITUDE, "METRIC", null));

        WeatherReport report = weatherFor(PLAYER_ID);

        assertEquals("°C", report.temperatureUnit());
        assertEquals(4, report.current().temperature());
        assertEquals(11, report.current().windSpeed());
        assertTrue(report.summary().endsWith("About 12 centimeters of snow in the next two days."), report.summary());
        assertEquals(1, weatherService.count("https://api.weather.gov/gridpoints/MPX/108,72/forecast?units=si"));
    }

    @Test
    void answersAreKeptSoNearbyPlayersCostOneRequest() {
        saveMinneapolis();
        assertStatus(200, weatherManager.saveSettings(OTHER_PLAYER_ID, LATITUDE, LONGITUDE, null, null));

        weatherFor(PLAYER_ID);
        weatherFor(OTHER_PLAYER_ID);

        assertEquals(1, weatherService.requests.stream()
                .filter("https://api.weather.gov/gridpoints/MPX/108,72"::equals).count(), "the grid was fetched once");
        assertEquals(1, weatherService.count("point:"));
        assertEquals(1, weatherService.count("observation:"));
        assertEquals(1, weatherService.count("alerts:"));
    }

    @Test
    void whenTheServiceIsDownTheLastAnswerIsShownAsStale() {
        saveMinneapolis();
        weatherFor(PLAYER_ID);
        clock.advance(Duration.ofMinutes(40));
        weatherService.failWithStatus = 503;

        WeatherReport report = weatherFor(PLAYER_ID);

        assertTrue(report.stale());
        assertEquals("8:30 AM", report.updatedAt());
        assertEquals(48, report.hourly().size());
    }

    @Test
    void withNothingKeptAnOutageIsReported() {
        saveMinneapolis();
        weatherService.failWithStatus = 503;
        clock.advance(Duration.ofDays(2)); // even the point is too old to use

        Map<String, Object> response = weatherManager.getWeather(PLAYER_ID, null, null);

        assertStatus(503, response);
        assertEquals(WeatherManager.SERVICE_DOWN, response.get("message"));
    }

    @Test
    void theDevicesPositionIsUsedOnlyWhenThePlayerChoseIt() {
        saveMinneapolis();

        weatherManager.getWeather(PLAYER_ID, 45.1, -93.5);
        assertEquals(0, weatherService.count("point:45.1"), "the phone's position is ignored");

        weatherManager.saveSettings(PLAYER_ID, null, null, null, true);
        Map<String, Object> following = weatherManager.getWeather(PLAYER_ID, 45.1234, -93.5678);

        assertEquals(true, following.get("usingDeviceLocation"));
        assertEquals(1, weatherService.count("point:45.12,-93.57"), "rounded before it is sent anywhere");
    }

    @Test
    void aDeviceOutsideTheAreaFallsBackToTheSavedPlace() {
        assertStatus(200, weatherManager.saveSettings(PLAYER_ID, LATITUDE, LONGITUDE, null, true));
        weatherService.latitudeOutsideArea = 51.51;

        Map<String, Object> response = weatherManager.getWeather(PLAYER_ID, 51.51, -0.13);

        assertStatus(200, response);
        assertEquals(false, response.get("usingDeviceLocation"));
        assertEquals("Minneapolis, MN", ((WeatherReport) response.get("weather")).place());
    }

    @Test
    void aMissingStationReadingFallsBackToThisHoursForecast() {
        saveMinneapolis();
        clock.advance(Duration.ofHours(3)); // the saved reading is now too old

        WeatherReport.Current current = weatherFor(PLAYER_ID).current();

        assertNull(current.observedAt());
        assertNotNull(current.temperature());
        assertNotNull(current.description());
    }

    // ------------------------------------------------------------------ spoken

    @Test
    void lexiGetsOneSpokenAnswer() {
        saveMinneapolis();

        String text = (String) weatherManager.getSpokenWeather(PLAYER_ID, "what's the weather", null, null).get("text");

        assertTrue(text.startsWith("In Minneapolis it's 40 degrees and cloudy. It feels like 35."), text);
        assertTrue(text.contains("Wind east at 7 miles per hour."), text);
        assertTrue(text.contains("Snow likely starting around 8 AM tomorrow."), text);
        assertTrue(text.contains("Today's high is 43"), text);
        assertTrue(text.endsWith("There's a winter storm warning in effect."), text);
    }

    @Test
    void lexiAnswersForTheDayAsked() {
        saveMinneapolis();

        String tomorrow = (String) weatherManager.getSpokenWeather(PLAYER_ID, "will it snow tomorrow", null, null)
                .get("text");
        String tonight = (String) weatherManager.getSpokenWeather(PLAYER_ID, "how cold is it tonight", null, null)
                .get("text");

        assertTrue(tomorrow.startsWith("Wednesday: "), tomorrow);
        assertTrue(tonight.startsWith("Tonight: "), tonight);
    }

    @Test
    void lexiSaysHowToTurnWeatherOn() {
        Map<String, Object> response = weatherManager.getSpokenWeather(PLAYER_ID, "what's the weather", null, null);

        assertStatus(200, response);
        assertEquals(WeatherManager.WEATHER_OFF, response.get("text"));
    }
}
