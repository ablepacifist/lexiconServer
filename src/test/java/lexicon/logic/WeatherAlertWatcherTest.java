package lexicon.logic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lexicon.data.IWeatherLocationDatabase;
import lexicon.logic.WeatherFixtures.FakeWeatherService;
import lexicon.logic.WeatherFixtures.MovableClock;
import lexicon.object.Notification;
import lexicon.object.NotificationPrefs;
import lexicon.object.WeatherLocation;
import lexicon.object.WeatherUnits;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static lexicon.logic.WeatherFixtures.LATITUDE;
import static lexicon.logic.WeatherFixtures.LONGITUDE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** When a player is told about a weather alert, and when not. */
class WeatherAlertWatcherTest {

    private static final int PLAYER_ID = 4;
    /** The saved winter storm warning was sent at 6:58 UTC; this start is a few minutes before that. */
    private static final Instant STARTED_BEFORE_THE_WARNING = Instant.parse("2026-12-22T06:50:00Z");
    /** A start hours after the warning was sent, as after a restart. */
    private static final Instant STARTED_LONG_AFTER_THE_WARNING = Instant.parse("2026-12-22T14:30:00Z");
    /** Longer than the manager keeps alerts, so every check asks the service again. */
    private static final Duration BETWEEN_CHECKS = Duration.ofMinutes(6);

    private NotificationManagerService notificationManager;
    private FakeWeatherService weatherService;
    private NotificationPrefs prefs;
    private MovableClock clock;
    private WeatherAlertWatcher watcher;

    @BeforeEach
    void setUp() {
        notificationManager = mock(NotificationManagerService.class);
        prefs = new NotificationPrefs();
        prefs.setUserId(PLAYER_ID);
        when(notificationManager.getPrefs(PLAYER_ID)).thenReturn(prefs);
        weatherService = new FakeWeatherService();
        startServerAt(STARTED_BEFORE_THE_WARNING);
    }

    private void startServerAt(Instant startedAt) {
        IWeatherLocationDatabase locationDatabase = mock(IWeatherLocationDatabase.class);
        when(locationDatabase.getAllLocations()).thenReturn(List.of(new WeatherLocation(PLAYER_ID, LATITUDE, LONGITUDE,
                "Minneapolis, MN", WeatherUnits.IMPERIAL, false, LocalDateTime.of(2026, 12, 1, 12, 0))));
        clock = new MovableClock(startedAt);
        WeatherManager weatherManager = new WeatherManager(locationDatabase, weatherService, clock);
        watcher = new WeatherAlertWatcher(locationDatabase, weatherManager, notificationManager, clock);
    }

    private void checkAgainLater() {
        clock.advance(BETWEEN_CHECKS);
        watcher.checkAlerts();
    }

    @Test
    void aNewAlertIsToldOnceWhileItLasts() {
        watcher.checkAlerts();
        checkAgainLater();

        ArgumentCaptor<Notification> told = ArgumentCaptor.forClass(Notification.class);
        verify(notificationManager, times(1)).create(told.capture());
        Notification notification = told.getValue();
        assertEquals("weather_alert", notification.getType());
        assertEquals(PLAYER_ID, notification.getTargetUserId());
        assertEquals("Winter Storm Warning for Minneapolis, MN", notification.getTitle());
        assertTrue(notification.getBody().startsWith("Winter Storm Warning issued December 22"));
        assertEquals("/weather", notification.getLink());
        assertNull(notification.getFromUserId());
    }

    @Test
    void aReissuedAlertOfTheSameKindIsNotToldAgain() {
        watcher.checkAlerts();
        // The National Weather Service sends an update: the same event in a new message
        ObjectNode update = weatherService.alerts.deepCopy();
        ((ObjectNode) update.path("features").get(0).path("properties")).put("sent", "2026-12-22T09:00:00-06:00");
        weatherService.alerts = update;

        checkAgainLater();

        verify(notificationManager, times(1)).create(any());
    }

    @Test
    void anAlertThatEndsAndComesBackIsToldAgain() {
        JsonNode warning = weatherService.alerts;
        ObjectNode noAlerts = new ObjectMapper().createObjectNode();
        noAlerts.putArray("features");
        watcher.checkAlerts();
        weatherService.alerts = noAlerts;
        checkAgainLater();
        weatherService.alerts = warning;
        checkAgainLater();

        verify(notificationManager, times(2)).create(any());
    }

    @Test
    void afterARestartAnOldAlertIsNotToldAgain() {
        startServerAt(STARTED_LONG_AFTER_THE_WARNING);

        watcher.checkAlerts();
        checkAgainLater();

        verify(notificationManager, never()).create(any());
    }

    @Test
    void playersWhoTurnedWeatherAlertsOffAreNotTold() {
        prefs.setEnableWeatherAlert(false);

        watcher.checkAlerts();

        verify(notificationManager, never()).create(any());
    }

    @Test
    void anOutageTellsNothingAndRepeatsNothingAfterwards() {
        watcher.checkAlerts();
        weatherService.failWithStatus = 503;
        checkAgainLater();
        weatherService.failWithStatus = 0;
        checkAgainLater();

        verify(notificationManager, times(1)).create(any());
    }
}
