package lexicon.logic;

import lexicon.data.INotificationDatabase;
import lexicon.object.Notification;
import lexicon.object.NotificationPrefs;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** What a notification turns into for a player's push devices (browsers and Android phones alike). */
class NotificationManagerPushTest {

    private static final int PLAYER_ID = 7;

    private INotificationDatabase notificationDatabase;
    private PushNotificationService pushService;
    private NotificationManager notificationManager;

    @BeforeEach
    void setUp() {
        notificationDatabase = mock(INotificationDatabase.class);
        pushService = mock(PushNotificationService.class);
        when(pushService.isEnabled()).thenReturn(true);
        when(pushService.buildPayload(any(), any(), any(), any())).thenCallRealMethod();
        when(notificationDatabase.insert(any())).thenReturn(1L);
        notificationManager = new NotificationManager(notificationDatabase, pushService);
    }

    private static NotificationPrefs prefs(boolean messagesOn) {
        NotificationPrefs prefs = new NotificationPrefs();
        prefs.setUserId(PLAYER_ID);
        prefs.setEnableMessage(messagesOn);
        prefs.setEnablePush(true);
        return prefs;
    }

    private static Notification messageFor(int targetUserId) {
        Notification notification = new Notification();
        notification.setType("message");
        notification.setTitle("New message");
        notification.setBody("Line one\nline two");
        notification.setTargetUserId(targetUserId);
        return notification;
    }

    @Test
    void pushCarriesTheNotificationTypeForThePhonesChannel() {
        when(notificationDatabase.getPrefs(PLAYER_ID)).thenReturn(prefs(true));

        notificationManager.create(messageFor(PLAYER_ID));

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(pushService, timeout(2000)).sendToUser(eq(PLAYER_ID), payload.capture());
        assertTrue(payload.getValue().contains("\"data\":{\"type\":\"message\"}"), payload.getValue());
        assertTrue(payload.getValue().contains("\"body\":\"Line one\\nline two\""), payload.getValue());
    }

    @Test
    void aTypeThePlayerTurnedOffIsNotPushed() throws Exception {
        when(notificationDatabase.getPrefs(PLAYER_ID)).thenReturn(prefs(false));

        notificationManager.create(messageFor(PLAYER_ID));

        Thread.sleep(300); // push runs on a background thread
        verify(pushService, never()).sendToUser(anyInt(), anyString());
    }
}
