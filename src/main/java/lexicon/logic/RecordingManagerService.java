package lexicon.logic;

import java.util.Map;

/**
 * Long recordings such as D&amp;D sessions: the recorder (Lexi on the Pi) saves the transcript and the summary, players
 * read the finished summaries on the website, and whoever holds {@code MANAGE_RECORDINGS} looks after them.
 *
 * Every method answers with a map holding the HTTP {@code status}, plus {@code message} when it was refused.
 */
public interface RecordingManagerService {

    // ----- the website

    /**
     * Recordings of one type, newest first: the summarized ones for a player, all of them plus the vocabulary for
     * somebody who may manage recordings.
     */
    Map<String, Object> listRecordings(int playerId, String typeName);

    /** One recording with its summary. A player gets 404 for one that is not summarized yet. */
    Map<String, Object> getRecording(int playerId, long recordingId);

    /** Needs {@code MANAGE_RECORDINGS}: everything that was said, in order. */
    Map<String, Object> getTranscript(int playerId, long recordingId);

    /** Needs {@code MANAGE_RECORDINGS}. */
    Map<String, Object> updateRecording(int playerId, long recordingId, String title, String summary);

    /** Needs {@code MANAGE_RECORDINGS}: removes the summary and the transcript. */
    Map<String, Object> deleteRecording(int playerId, long recordingId);

    /** Needs {@code MANAGE_RECORDINGS}: queues the recording again, so the brain writes a new summary. */
    Map<String, Object> requestNewSummary(int playerId, long recordingId);

    /** Needs {@code MANAGE_RECORDINGS}: names and words the speech recogniser should know for this type. */
    Map<String, Object> setVocabulary(int playerId, String typeName, String vocabulary);

    // ----- the recorder

    /** Open a recording, or find the one already opened under {@code recorderKey}. */
    Map<String, Object> startRecording(String typeName, String recorderKey, Long startedAtEpochMillis);

    /** Save one piece of transcript. Sending the same segment again is fine and changes nothing. */
    Map<String, Object> addTranscriptSegment(long recordingId, Integer sequenceNumber, Integer secondsFromStart, String text);

    Map<String, Object> pauseRecording(long recordingId);

    Map<String, Object> resumeRecording(long recordingId);

    /** Call this once every transcript segment is saved: the recording then waits for its summary. */
    Map<String, Object> endRecording(long recordingId, Long endedAtEpochMillis);

    /** The oldest recording that needs a summary, with its transcript; {@code recording} is null when there is none. */
    Map<String, Object> getNextAwaitingSummary();

    Map<String, Object> saveSummary(long recordingId, String summary);

    /** The summary could not be written. The recording leaves the queue until somebody asks for a new summary. */
    Map<String, Object> reportSummaryError(long recordingId, String errorMessage);
}
