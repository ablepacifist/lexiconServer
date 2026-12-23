package lexicon.logic;

import lexicon.data.IWeatherLocationDatabase;
import lexicon.logic.NationalWeatherServiceReader.AlertFacts;
import lexicon.object.Notification;
import lexicon.object.WeatherLocation;
import lexicon.service.NationalWeatherServiceClient.NationalWeatherServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tells players about weather warnings, watches and advisories at their saved weather location, as a
 * {@code weather_alert} notification, which reaches their phone and browser like any other.
 *
 * The National Weather Service re-issues an alert every few hours with a new id, so a player is told once per kind of
 * alert ("Winter Storm Warning") while it lasts, and again only after it has ended. A watch that becomes a warning is a
 * new kind, so that is told too.
 */
@Service
public class WeatherAlertWatcher {

    static final String TYPE = "weather_alert";

    /** After a restart, alerts sent longer ago than this were most likely told about already. */
    static final Duration ALREADY_TOLD_AFTER_RESTART = Duration.ofHours(1);

    private static final Logger log = LoggerFactory.getLogger(WeatherAlertWatcher.class);
    private static final int MAX_BODY_LENGTH = 1000;

    private final IWeatherLocationDatabase locationDatabase;
    private final WeatherManager weatherManager;
    private final NotificationManagerService notificationManager;
    private final Clock clock;
    private final Instant startedAt;

    /** For each player, the kinds of alert they were told about that are still in effect. */
    private final Map<Integer, Set<String>> toldAbout = new ConcurrentHashMap<>();

    @Autowired
    public WeatherAlertWatcher(IWeatherLocationDatabase locationDatabase, WeatherManager weatherManager,
                               NotificationManagerService notificationManager) {
        this(locationDatabase, weatherManager, notificationManager, Clock.systemDefaultZone());
    }

    WeatherAlertWatcher(IWeatherLocationDatabase locationDatabase, WeatherManager weatherManager,
                        NotificationManagerService notificationManager, Clock clock) {
        this.locationDatabase = locationDatabase;
        this.weatherManager = weatherManager;
        this.notificationManager = notificationManager;
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 300_000)
    public void checkAlerts() {
        List<WeatherLocation> locations;
        try {
            locations = locationDatabase.getAllLocations();
        } catch (RuntimeException e) {
            log.warn("Could not read the weather locations: {}", e.getMessage());
            return;
        }
        toldAbout.keySet().retainAll(locations.stream().map(WeatherLocation::playerId).toList());
        for (WeatherLocation location : locations) {
            try {
                checkLocation(location);
            } catch (NationalWeatherServiceException e) {
                // Try again next round; what was told is kept, so nothing is repeated when it answers again
                log.debug("Weather alerts unavailable for player {}: {}", location.playerId(), e.getMessage());
            } catch (RuntimeException e) {
                log.warn("Weather alert check failed for player {}: {}", location.playerId(), e.getMessage());
            }
        }
    }

    private void checkLocation(WeatherLocation location) {
        List<AlertFacts> alerts = weatherManager.activeAlerts(location);
        int playerId = location.playerId();
        boolean firstCheckSinceStart = !toldAbout.containsKey(playerId);
        Set<String> told = toldAbout.computeIfAbsent(playerId, id -> ConcurrentHashMap.newKeySet());

        Map<String, AlertFacts> byEvent = new HashMap<>();
        for (AlertFacts alert : alerts) {
            byEvent.putIfAbsent(alert.event(), alert); // the list is most severe first
        }
        told.retainAll(byEvent.keySet()); // an alert that ended may be told about again if it comes back

        boolean wantsAlerts = notificationManager.getPrefs(playerId).isTypeEnabled(TYPE);
        for (Map.Entry<String, AlertFacts> entry : byEvent.entrySet()) {
            String event = entry.getKey();
            if (told.contains(event)) {
                continue;
            }
            told.add(event);
            if (!wantsAlerts || (firstCheckSinceStart && wasSentBeforeRestart(alerts, event))) {
                continue;
            }
            notify(playerId, entry.getValue(), location.placeName());
        }
    }

    /** True when every alert of this kind was sent well before the server started, so it was told about already. */
    private boolean wasSentBeforeRestart(List<AlertFacts> alerts, String event) {
        Instant cutoff = startedAt.minus(ALREADY_TOLD_AFTER_RESTART);
        return alerts.stream()
                .filter(alert -> alert.event().equals(event))
                .allMatch(alert -> alert.sent() != null && alert.sent().toInstant().isBefore(cutoff));
    }

    private void notify(int playerId, AlertFacts alert, String placeName) {
        Notification notification = new Notification();
        notification.setType(TYPE);
        notification.setTargetUserId(playerId);
        notification.setTitle(alert.event() + (placeName == null ? "" : " for " + placeName));
        String body = alert.headline() != null ? alert.headline() : alert.event();
        notification.setBody(body.length() > MAX_BODY_LENGTH ? body.substring(0, MAX_BODY_LENGTH) : body);
        notification.setSource("weather");
        notification.setLink("/weather");
        notification.setCreatedAt(LocalDateTime.now(clock));
        notificationManager.create(notification);
    }
}
