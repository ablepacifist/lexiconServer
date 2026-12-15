package lexicon.logic;

import lexicon.data.IRecordingDatabase;
import lexicon.object.Permission;
import lexicon.object.Recording;
import lexicon.object.RecordingStatus;
import lexicon.object.RecordingType;
import lexicon.object.TranscriptSegment;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class RecordingManager implements RecordingManagerService {

    static final int MAX_TITLE_LENGTH = 200;
    static final int MAX_SUMMARY_LENGTH = 100_000;
    static final int MAX_SEGMENT_LENGTH = 20_000;
    static final int MAX_RECORDER_KEY_LENGTH = 64;
    /** The speech recogniser only reads a short hint, so a longer vocabulary would be silently ignored. */
    static final int MAX_VOCABULARY_LENGTH = 1_000;
    private static final int MAX_SUMMARY_ERROR_LENGTH = 500;
    private static final String NOTHING_WAS_HEARD = "Nothing was heard in this recording, so there is nothing to summarise.";
    private static final String ALREADY_ENDED = "This recording has already ended.";

    private static final DateTimeFormatter TITLE_DATE_FORMAT = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);

    private final IRecordingDatabase recordingDatabase;
    private final PermissionManagerService permissionManager;

    public RecordingManager(IRecordingDatabase recordingDatabase, PermissionManagerService permissionManager) {
        this.recordingDatabase = recordingDatabase;
        this.permissionManager = permissionManager;
    }

    // ------------------------------------------------------------------ website

    @Override
    public Map<String, Object> listRecordings(int playerId, String typeName) {
        RecordingType type = parseType(typeName);
        if (type == null) {
            return unknownType();
        }
        boolean canManage = canManageRecordings(playerId);
        List<Map<String, Object>> visibleRecordings = recordingDatabase.getRecordingsWithoutSummaryText().stream()
                .filter(recording -> recording.type() == type)
                .filter(recording -> canManage || recording.status() == RecordingStatus.SUMMARIZED)
                .map(recording -> describe(recording, canManage))
                .toList();
        Map<String, Object> response = success();
        response.put("canManage", canManage);
        response.put("recordings", visibleRecordings);
        if (canManage) {
            response.put("vocabulary", recordingDatabase.getVocabulary(type));
        }
        return response;
    }

    @Override
    public Map<String, Object> getRecording(int playerId, long recordingId) {
        boolean canManage = canManageRecordings(playerId);
        Recording recording = recordingDatabase.getRecording(recordingId);
        // An unfinished recording looks the same to a player as one that does not exist
        if (recording == null || (!canManage && recording.status() != RecordingStatus.SUMMARIZED)) {
            return notFound();
        }
        Map<String, Object> response = success();
        response.put("canManage", canManage);
        response.put("recording", describe(recording, canManage));
        return response;
    }

    @Override
    public Map<String, Object> getTranscript(int playerId, long recordingId) {
        if (!canManageRecordings(playerId)) {
            return forbidden();
        }
        if (recordingDatabase.getRecording(recordingId) == null) {
            return notFound();
        }
        Map<String, Object> response = success();
        response.put("transcript", recordingDatabase.getTranscript(recordingId));
        return response;
    }

    @Override
    public Map<String, Object> updateRecording(int playerId, long recordingId, String title, String summary) {
        if (!canManageRecordings(playerId)) {
            return forbidden();
        }
        Recording recording = recordingDatabase.getRecording(recordingId);
        if (recording == null) {
            return notFound();
        }
        if (recording.status() != RecordingStatus.SUMMARIZED) {
            return refused(409, "This recording has no summary to edit yet.");
        }
        String trimmedTitle = title == null ? "" : title.trim();
        String trimmedSummary = summary == null ? "" : summary.trim();
        if (trimmedTitle.isEmpty() || trimmedTitle.length() > MAX_TITLE_LENGTH) {
            return refused(400, "Enter a title of up to " + MAX_TITLE_LENGTH + " characters.");
        }
        if (trimmedSummary.isEmpty() || trimmedSummary.length() > MAX_SUMMARY_LENGTH) {
            return refused(400, "The summary can't be empty or longer than " + MAX_SUMMARY_LENGTH + " characters.");
        }
        recordingDatabase.updateSummary(recordingId, trimmedTitle, trimmedSummary, RecordingStatus.SUMMARIZED, null);
        return getRecording(playerId, recordingId);
    }

    @Override
    public Map<String, Object> deleteRecording(int playerId, long recordingId) {
        if (!canManageRecordings(playerId)) {
            return forbidden();
        }
        if (recordingDatabase.getRecording(recordingId) == null) {
            return notFound();
        }
        recordingDatabase.deleteRecording(recordingId);
        return success();
    }

    @Override
    public Map<String, Object> requestNewSummary(int playerId, long recordingId) {
        if (!canManageRecordings(playerId)) {
            return forbidden();
        }
        Recording recording = recordingDatabase.getRecording(recordingId);
        if (recording == null) {
            return notFound();
        }
        if (recording.endedAt() == null) {
            return refused(409, "This is still being recorded.");
        }
        if (recordingDatabase.countTranscriptSegments(recordingId) == 0) {
            return refused(409, NOTHING_WAS_HEARD);
        }
        recordingDatabase.updateSummary(recordingId, recording.title(), recording.summary(),
                RecordingStatus.AWAITING_SUMMARY, null);
        return getRecording(playerId, recordingId);
    }

    @Override
    public Map<String, Object> setVocabulary(int playerId, String typeName, String vocabulary) {
        if (!canManageRecordings(playerId)) {
            return forbidden();
        }
        RecordingType type = parseType(typeName);
        if (type == null) {
            return unknownType();
        }
        String trimmedVocabulary = vocabulary == null ? "" : vocabulary.trim();
        if (trimmedVocabulary.length() > MAX_VOCABULARY_LENGTH) {
            return refused(400, "Keep the list under " + MAX_VOCABULARY_LENGTH + " characters.");
        }
        recordingDatabase.setVocabulary(type, trimmedVocabulary);
        Map<String, Object> response = success();
        response.put("vocabulary", trimmedVocabulary);
        return response;
    }

    // ----------------------------------------------------------------- recorder

    @Override
    public synchronized Map<String, Object> startRecording(String typeName, String recorderKey, Long startedAtEpochMillis) {
        RecordingType type = parseType(typeName);
        if (type == null) {
            return unknownType();
        }
        if (recorderKey == null || recorderKey.isBlank() || recorderKey.length() > MAX_RECORDER_KEY_LENGTH) {
            return refused(400, "recorderKey is required, up to " + MAX_RECORDER_KEY_LENGTH + " characters.");
        }
        Recording existingRecording = recordingDatabase.getRecordingByRecorderKey(recorderKey);
        long recordingId;
        if (existingRecording != null) {
            recordingId = existingRecording.id();
        } else {
            LocalDateTime startedAt = toLocalDateTime(startedAtEpochMillis);
            String title = type.displayName() + ", " + startedAt.format(TITLE_DATE_FORMAT);
            recordingId = recordingDatabase.insertRecording(type, recorderKey, title, startedAt);
        }
        Map<String, Object> response = success();
        response.put("recordingId", recordingId);
        response.put("vocabulary", recordingDatabase.getVocabulary(type));
        return response;
    }

    @Override
    public synchronized Map<String, Object> addTranscriptSegment(long recordingId, Integer sequenceNumber,
                                                                 Integer secondsFromStart, String text) {
        if (sequenceNumber == null || sequenceNumber < 0 || secondsFromStart == null || secondsFromStart < 0
                || text == null || text.isBlank() || text.length() > MAX_SEGMENT_LENGTH) {
            return refused(400, "sequenceNumber, secondsFromStart and text are required.");
        }
        Recording recording = recordingDatabase.getRecording(recordingId);
        if (recording == null) {
            return notFound();
        }
        if (recordingDatabase.transcriptSegmentExists(recordingId, sequenceNumber)) {
            return success(); // sent before, but our answer got lost on the way back
        }
        if (recording.endedAt() != null) {
            return refused(409, ALREADY_ENDED);
        }
        recordingDatabase.insertTranscriptSegment(recordingId,
                new TranscriptSegment(sequenceNumber, secondsFromStart, text.trim()));
        return success();
    }

    @Override
    public synchronized Map<String, Object> pauseRecording(long recordingId) {
        return changeOpenRecording(recordingId, RecordingStatus.PAUSED);
    }

    @Override
    public synchronized Map<String, Object> resumeRecording(long recordingId) {
        return changeOpenRecording(recordingId, RecordingStatus.RECORDING);
    }

    private Map<String, Object> changeOpenRecording(long recordingId, RecordingStatus newStatus) {
        Recording recording = recordingDatabase.getRecording(recordingId);
        if (recording == null) {
            return notFound();
        }
        if (recording.endedAt() != null) {
            return refused(409, ALREADY_ENDED);
        }
        recordingDatabase.updateStatus(recordingId, newStatus, null);
        return success();
    }

    @Override
    public synchronized Map<String, Object> endRecording(long recordingId, Long endedAtEpochMillis) {
        Recording recording = recordingDatabase.getRecording(recordingId);
        if (recording == null) {
            return notFound();
        }
        if (recording.endedAt() != null) {
            return success(); // ended before, but our answer got lost on the way back
        }
        if (recordingDatabase.countTranscriptSegments(recordingId) == 0) {
            recordingDatabase.updateSummary(recordingId, recording.title(), null,
                    RecordingStatus.AWAITING_SUMMARY, NOTHING_WAS_HEARD);
        }
        recordingDatabase.updateStatus(recordingId, RecordingStatus.AWAITING_SUMMARY, toLocalDateTime(endedAtEpochMillis));
        return success();
    }

    @Override
    public Map<String, Object> getNextAwaitingSummary() {
        Recording nextRecording = recordingDatabase.getRecordingsWithoutSummaryText().stream()
                .filter(recording -> recording.status() == RecordingStatus.AWAITING_SUMMARY)
                .filter(recording -> recording.summaryError() == null)
                .min(Comparator.comparing(Recording::startedAt))
                .orElse(null);
        Map<String, Object> response = success();
        response.put("recording", nextRecording == null ? null : Map.of(
                "id", nextRecording.id(),
                "type", nextRecording.type(),
                "title", nextRecording.title(),
                "vocabulary", recordingDatabase.getVocabulary(nextRecording.type()),
                "transcript", recordingDatabase.getTranscript(nextRecording.id())));
        return response;
    }

    @Override
    public Map<String, Object> saveSummary(long recordingId, String summary) {
        Recording recording = recordingDatabase.getRecording(recordingId);
        if (recording == null) {
            return notFound();
        }
        if (recording.status() != RecordingStatus.AWAITING_SUMMARY) {
            return refused(409, "This recording is not waiting for a summary.");
        }
        if (summary == null || summary.isBlank() || summary.length() > MAX_SUMMARY_LENGTH) {
            return refused(400, "summary is required, up to " + MAX_SUMMARY_LENGTH + " characters.");
        }
        recordingDatabase.updateSummary(recordingId, recording.title(), summary.trim(), RecordingStatus.SUMMARIZED, null);
        return success();
    }

    @Override
    public Map<String, Object> reportSummaryError(long recordingId, String errorMessage) {
        Recording recording = recordingDatabase.getRecording(recordingId);
        if (recording == null) {
            return notFound();
        }
        if (recording.status() != RecordingStatus.AWAITING_SUMMARY) {
            return refused(409, "This recording is not waiting for a summary.");
        }
        String summaryError = errorMessage == null || errorMessage.isBlank()
                ? "The summary could not be written." : errorMessage.trim();
        if (summaryError.length() > MAX_SUMMARY_ERROR_LENGTH) {
            summaryError = summaryError.substring(0, MAX_SUMMARY_ERROR_LENGTH);
        }
        recordingDatabase.updateSummary(recordingId, recording.title(), recording.summary(),
                RecordingStatus.AWAITING_SUMMARY, summaryError);
        return success();
    }

    // ------------------------------------------------------------------ helpers

    private boolean canManageRecordings(int playerId) {
        return permissionManager.hasPermission(playerId, Permission.MANAGE_RECORDINGS);
    }

    /** The recording as JSON. Why a summary failed is only for whoever can do something about it. */
    private static Map<String, Object> describe(Recording recording, boolean canManage) {
        Map<String, Object> description = new HashMap<>();
        description.put("id", recording.id());
        description.put("type", recording.type());
        description.put("title", recording.title());
        description.put("startedAt", recording.startedAt());
        description.put("endedAt", recording.endedAt());
        description.put("status", recording.status());
        description.put("summary", recording.summary());
        if (canManage) {
            description.put("summaryError", recording.summaryError());
        }
        return description;
    }

    /** The type with this name, or null when there is none. */
    private static RecordingType parseType(String typeName) {
        for (RecordingType type : RecordingType.values()) {
            if (type.name().equals(typeName)) {
                return type;
            }
        }
        return null;
    }

    private static LocalDateTime toLocalDateTime(Long epochMillis) {
        return epochMillis == null ? LocalDateTime.now()
                : LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneId.systemDefault());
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

    private static Map<String, Object> notFound() {
        return refused(404, "That recording doesn't exist.");
    }

    private static Map<String, Object> forbidden() {
        return refused(403, "You don't have permission to manage recordings.");
    }

    private static Map<String, Object> unknownType() {
        return refused(400, "Unknown recording type.");
    }
}
