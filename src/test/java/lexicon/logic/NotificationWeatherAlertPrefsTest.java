package lexicon.logic;

import lexicon.data.HSQLNotificationDatabase;
import lexicon.object.NotificationPrefs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** The weather alert switch, on the real notification table in the private in-memory test database. */
class NotificationWeatherAlertPrefsTest {

    private static final int PLAYER_ID = 9201;

    private HSQLNotificationDatabase notificationDatabase;
    private NotificationManager notificationManager;

    @BeforeEach
    void setUp() {
        notificationDatabase = new HSQLNotificationDatabase();
        notificationDatabase.initializeSchema();
        notificationManager = new NotificationManager(notificationDatabase, mock(PushNotificationService.class));
    }

    private NotificationPrefs prefsWithWeatherAlert(Boolean weatherAlert) {
        NotificationPrefs prefs = new NotificationPrefs();
        prefs.setUserId(PLAYER_ID);
        prefs.setEnableWeatherAlert(weatherAlert);
        return prefs;
    }

    @Test
    void weatherAlertsAreOnByDefault() {
        NotificationPrefs prefs = notificationManager.getPrefs(PLAYER_ID);

        assertTrue(prefs.getEnableWeatherAlert());
        assertTrue(prefs.isTypeEnabled("weather_alert"));
    }

    @Test
    void theSwitchIsSaved() {
        notificationManager.updatePrefs(prefsWithWeatherAlert(false));

        assertFalse(notificationManager.getPrefs(PLAYER_ID).getEnableWeatherAlert());
        assertFalse(notificationManager.getPrefs(PLAYER_ID).isTypeEnabled("weather_alert"));

        notificationManager.updatePrefs(prefsWithWeatherAlert(true));
        assertTrue(notificationManager.getPrefs(PLAYER_ID).getEnableWeatherAlert());
    }

    @Test
    void aClientThatDoesNotKnowTheSwitchLeavesItAlone() {
        notificationManager.updatePrefs(prefsWithWeatherAlert(false));

        // The voice chat and older app versions send their switches without this one
        NotificationPrefs fromOlderClient = prefsWithWeatherAlert(null);
        fromOlderClient.setEnableMusic(true);
        notificationManager.updatePrefs(fromOlderClient);

        NotificationPrefs saved = notificationManager.getPrefs(PLAYER_ID);
        assertTrue(saved.isEnableMusic());
        assertFalse(saved.getEnableWeatherAlert());
    }

    @Test
    void initializingTwiceKeepsTheColumn() {
        notificationDatabase.initializeSchema();
        notificationManager.updatePrefs(prefsWithWeatherAlert(false));
        assertFalse(notificationManager.getPrefs(PLAYER_ID).getEnableWeatherAlert());
    }
}
