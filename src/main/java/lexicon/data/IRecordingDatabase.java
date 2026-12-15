package lexicon.data;

import lexicon.object.Recording;
import lexicon.object.RecordingStatus;
import lexicon.object.RecordingType;
import lexicon.object.TranscriptSegment;

import java.time.LocalDateTime;
import java.util.List;

/** CRUD for recordings and their transcripts. Only the service layer (RecordingManager) should call this. */
public interface IRecordingDatabase {

    /** Insert a recording that starts in {@link RecordingStatus#RECORDING}; returns its id. */
    long insertRecording(RecordingType type, String recorderKey, String title, LocalDateTime startedAt);

    /** A recording by id, or null. */
    Recording getRecording(long recordingId);

    /** A recording by the recorder's own key, or null. */
    Recording getRecordingByRecorderKey(String recorderKey);

    /** Every recording without its summary text, newest first. */
    List<Recording> getRecordingsWithoutSummaryText();

    void updateStatus(long recordingId, RecordingStatus status, LocalDateTime endedAt);

    /** Replace the title, summary, status and summary error in one go. */
    void updateSummary(long recordingId, String title, String summary, RecordingStatus status, String summaryError);

    /** Delete a recording and its transcript. */
    void deleteRecording(long recordingId);

    boolean transcriptSegmentExists(long recordingId, int sequenceNumber);

    void insertTranscriptSegment(long recordingId, TranscriptSegment segment);

    /** The transcript, in order. */
    List<TranscriptSegment> getTranscript(long recordingId);

    int countTranscriptSegments(long recordingId);

    /** Names and words the speech recogniser should know for this type; empty when none are set. */
    String getVocabulary(RecordingType type);

    void setVocabulary(RecordingType type, String vocabulary);
}
