package lexicon.logic;

import lexicon.data.HSQLRecordingDatabase;
import lexicon.object.Permission;
import lexicon.object.RecordingStatus;
import lexicon.object.TranscriptSegment;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static lexicon.object.RecordingType.DND_SESSION;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The rules for recordings, on the real tables in the private in-memory test database. */
class RecordingManagerTest {

    private static final int OWNER_ID = 1;
    private static final int PLAYER_ID = 2;
    private static final String TYPE = "DND_SESSION";
    private static final LocalDateTime STARTED_AT = LocalDateTime.of(2026, 12, 15, 18, 0);
    private static final LocalDateTime ENDED_AT = STARTED_AT.plusHours(1);
    private static final String SUMMARY = "## Story\nThe mine was entered.";

    private HSQLRecordingDatabase recordingDatabase;
    private RecordingManager recordingManager;

    @BeforeEach
    void setUp() {
        recordingDatabase = new HSQLRecordingDatabase();
        recordingDatabase.initializeSchema();
        PermissionManagerService permissionManager = mock(PermissionManagerService.class);
        when(permissionManager.hasPermission(OWNER_ID, Permission.MANAGE_RECORDINGS)).thenReturn(true);
        recordingManager = new RecordingManager(recordingDatabase, permissionManager);
    }

    @AfterEach
    void tearDown() {
        recordingDatabase.getRecordingsWithoutSummaryText()
                .forEach(recording -> recordingDatabase.deleteRecording(recording.id()));
        recordingDatabase.setVocabulary(DND_SESSION, "");
    }

    private static long epochMillis(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static void assertStatus(int expectedStatus, Map<String, Object> response) {
        assertEquals(expectedStatus, response.get("status"), () -> "response was " + response);
    }

    private long startRecording(String recorderKey) {
        return (long) recordingManager.startRecording(TYPE, recorderKey, epochMillis(STARTED_AT)).get("recordingId");
    }

    private long createRecordingAwaitingSummary(String recorderKey) {
        long recordingId = startRecording(recorderKey);
        assertStatus(200, recordingManager.addTranscriptSegment(recordingId, 0, 0, "You enter the mine."));
        assertStatus(200, recordingManager.endRecording(recordingId, epochMillis(ENDED_AT)));
        return recordingId;
    }

    private long createSummarizedRecording(String recorderKey) {
        long recordingId = createRecordingAwaitingSummary(recorderKey);
        assertStatus(200, recordingManager.saveSummary(recordingId, SUMMARY));
        return recordingId;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> recordingsSeenBy(int playerId) {
        return (List<Map<String, Object>>) recordingManager.listRecordings(playerId, TYPE).get("recordings");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> nextAwaitingSummary() {
        return (Map<String, Object>) recordingManager.getNextAwaitingSummary().get("recording");
    }

    @Test
    void aRecordingGoesFromTheMicrophoneToAReadableSummary() {
        long recordingId = startRecording("first");
        assertEquals(RecordingStatus.RECORDING, recordingDatabase.getRecording(recordingId).status());
        recordingManager.addTranscriptSegment(recordingId, 1, 31, "Roll for initiative.");
        recordingManager.addTranscriptSegment(recordingId, 0, 0, "You enter the mine.");
        recordingManager.pauseRecording(recordingId);
        assertEquals(RecordingStatus.PAUSED, recordingDatabase.getRecording(recordingId).status());
        recordingManager.resumeRecording(recordingId);
        assertEquals(RecordingStatus.RECORDING, recordingDatabase.getRecording(recordingId).status());
        assertNull(nextAwaitingSummary(), "not while it is still being recorded");
        recordingManager.endRecording(recordingId, epochMillis(ENDED_AT));

        assertEquals(recordingId, nextAwaitingSummary().get("id"));
        assertEquals(DND_SESSION, nextAwaitingSummary().get("type"));
        assertEquals(List.of(new TranscriptSegment(0, 0, "You enter the mine."),
                new TranscriptSegment(1, 31, "Roll for initiative.")), nextAwaitingSummary().get("transcript"));

        assertStatus(200, recordingManager.saveSummary(recordingId, SUMMARY));
        assertNull(nextAwaitingSummary());
        @SuppressWarnings("unchecked")
        Map<String, Object> recording =
                (Map<String, Object>) recordingManager.getRecording(PLAYER_ID, recordingId).get("recording");
        assertEquals("D&D session, 15 December 2026", recording.get("title"));
        assertEquals(SUMMARY, recording.get("summary"));
        assertEquals(ENDED_AT, recording.get("endedAt"));
    }

    @Test
    void startingTwiceUnderTheSameKeyIsOneRecording() {
        assertEquals(startRecording("same"), startRecording("same"));
        assertEquals(1, recordingsSeenBy(OWNER_ID).size());
        assertNotEquals(startRecording("same"), startRecording("other"));
    }

    @Test
    void aSegmentSentTwiceIsStoredOnce() {
        long recordingId = startRecording("first");
        recordingManager.addTranscriptSegment(recordingId, 0, 0, "Hello.");
        assertStatus(200, recordingManager.addTranscriptSegment(recordingId, 0, 0, "Hello."));
        assertEquals(1, recordingDatabase.countTranscriptSegments(recordingId));
        // also after the end, when only the answer to the last segment was lost
        recordingManager.endRecording(recordingId, null);
        assertStatus(200, recordingManager.addTranscriptSegment(recordingId, 0, 0, "Hello."));
        assertStatus(409, recordingManager.addTranscriptSegment(recordingId, 1, 30, "Too late."));
    }

    @Test
    void anEndedRecordingCannotBeReopened() {
        long recordingId = createRecordingAwaitingSummary("first");
        assertStatus(200, recordingManager.endRecording(recordingId, null));
        assertEquals(ENDED_AT, recordingDatabase.getRecording(recordingId).endedAt(), "a repeated end keeps the first time");
        assertStatus(409, recordingManager.pauseRecording(recordingId));
        assertStatus(409, recordingManager.resumeRecording(recordingId));
    }

    @Test
    void aRecordingWhereNothingWasSaidIsNotSentToTheBrain() {
        long recordingId = startRecording("silent");
        recordingManager.endRecording(recordingId, null);
        assertNull(nextAwaitingSummary());
        assertNotNull(recordingDatabase.getRecording(recordingId).summaryError());
        assertNotNull(recordingDatabase.getRecording(recordingId).endedAt());
        assertStatus(409, recordingManager.requestNewSummary(OWNER_ID, recordingId));
    }

    @Test
    void aFailedSummaryLeavesTheQueueUntilSomebodyAsksAgain() {
        long recordingId = createRecordingAwaitingSummary("first");
        recordingManager.reportSummaryError(recordingId, "The brain left out a heading.");
        assertNull(nextAwaitingSummary());
        assertEquals("The brain left out a heading.", recordingsSeenBy(OWNER_ID).get(0).get("summaryError"));

        assertStatus(200, recordingManager.requestNewSummary(OWNER_ID, recordingId));
        assertNotNull(nextAwaitingSummary());
    }

    @Test
    void playersSeeOnlySummarizedRecordingsAndNeverTheTranscriptOrErrors() {
        long summarizedId = createSummarizedRecording("finished");
        long unfinishedId = createRecordingAwaitingSummary("unfinished");

        assertEquals(1, recordingsSeenBy(PLAYER_ID).size());
        assertEquals(summarizedId, recordingsSeenBy(PLAYER_ID).get(0).get("id"));
        assertFalse(recordingsSeenBy(PLAYER_ID).get(0).containsKey("summaryError"));
        assertFalse(recordingManager.listRecordings(PLAYER_ID, TYPE).containsKey("vocabulary"));
        assertStatus(404, recordingManager.getRecording(PLAYER_ID, unfinishedId));
        assertStatus(403, recordingManager.getTranscript(PLAYER_ID, summarizedId));

        assertEquals(2, recordingsSeenBy(OWNER_ID).size());
        assertStatus(200, recordingManager.getRecording(OWNER_ID, unfinishedId));
        assertStatus(200, recordingManager.getTranscript(OWNER_ID, summarizedId));
    }

    @Test
    void playersCannotChangeAnything() {
        long recordingId = createSummarizedRecording("first");
        assertStatus(403, recordingManager.updateRecording(PLAYER_ID, recordingId, "Mine", "Changed"));
        assertStatus(403, recordingManager.deleteRecording(PLAYER_ID, recordingId));
        assertStatus(403, recordingManager.requestNewSummary(PLAYER_ID, recordingId));
        assertStatus(403, recordingManager.setVocabulary(PLAYER_ID, TYPE, "Bob"));
        assertEquals(SUMMARY, recordingDatabase.getRecording(recordingId).summary());
    }

    @Test
    void theOwnerCanEditAndDelete() {
        long recordingId = createSummarizedRecording("first");
        assertStatus(200, recordingManager.updateRecording(OWNER_ID, recordingId, " The old mine ", "## Story\nFixed."));
        assertEquals("The old mine", recordingDatabase.getRecording(recordingId).title());
        assertStatus(400, recordingManager.updateRecording(OWNER_ID, recordingId, " ", "Some text"));
        assertStatus(400, recordingManager.updateRecording(OWNER_ID, recordingId, "A title", " "));

        assertStatus(200, recordingManager.deleteRecording(OWNER_ID, recordingId));
        assertEquals(0, recordingDatabase.countTranscriptSegments(recordingId), "the transcript goes with it");
        assertStatus(404, recordingManager.deleteRecording(OWNER_ID, recordingId));
    }

    @Test
    void theOldSummaryStaysUntilTheNewOneArrives() {
        long recordingId = createSummarizedRecording("first");
        recordingManager.requestNewSummary(OWNER_ID, recordingId);
        assertEquals(SUMMARY, recordingDatabase.getRecording(recordingId).summary());
        assertStatus(200, recordingManager.saveSummary(recordingId, "## Story\nBetter."));
        assertEquals("## Story\nBetter.", recordingDatabase.getRecording(recordingId).summary());
        assertStatus(409, recordingManager.saveSummary(recordingId, "## Story\nOnce more."));
    }

    @Test
    void theVocabularyReachesTheRecorder() {
        assertStatus(200, recordingManager.setVocabulary(OWNER_ID, TYPE, " Blackmoor, Seraphine "));
        assertEquals("Blackmoor, Seraphine", recordingManager.startRecording(TYPE, "first", null).get("vocabulary"));
        recordingManager.setVocabulary(OWNER_ID, TYPE, "Blackmoor");
        assertEquals("Blackmoor", recordingManager.listRecordings(OWNER_ID, TYPE).get("vocabulary"));
        String tooLong = "x".repeat(RecordingManager.MAX_VOCABULARY_LENGTH + 1);
        assertStatus(400, recordingManager.setVocabulary(OWNER_ID, TYPE, tooLong));
    }

    @Test
    void badInputIsRefused() {
        long recordingId = startRecording("first");
        assertStatus(400, recordingManager.startRecording("NO_SUCH_TYPE", "second", null));
        assertStatus(400, recordingManager.listRecordings(OWNER_ID, "NO_SUCH_TYPE"));
        assertStatus(400, recordingManager.startRecording(TYPE, " ", null));
        assertStatus(400, recordingManager.addTranscriptSegment(recordingId, null, 0, "Hello."));
        assertStatus(400, recordingManager.addTranscriptSegment(recordingId, 0, 0, " "));
        assertStatus(404, recordingManager.addTranscriptSegment(recordingId + 999, 0, 0, "Hello."));
        assertStatus(409, recordingManager.saveSummary(recordingId, "Too early."));
    }
}
