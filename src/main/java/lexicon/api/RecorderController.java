package lexicon.api;

import lexicon.logic.RecordingManagerService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * What Lexi on the Pi calls while it records, and afterwards to write the summary.
 * {@link LexiconSecurityConfig} lets only Lexi's token in here, never a player.
 */
@RestController
@RequestMapping("/api/recorder/recordings")
public class RecorderController {

    private final RecordingManagerService recordingManager;

    public RecorderController(RecordingManagerService recordingManager) {
        this.recordingManager = recordingManager;
    }

    /** Times are epoch milliseconds, so the Pi's time zone does not matter. */
    public record StartRecordingRequest(String type, String recorderKey, Long startedAtEpochMillis) {
    }

    public record AddTranscriptSegmentRequest(Integer sequenceNumber, Integer secondsFromStart, String text) {
    }

    public record EndRecordingRequest(Long endedAtEpochMillis) {
    }

    public record SaveSummaryRequest(String summary) {
    }

    public record ReportSummaryErrorRequest(String errorMessage) {
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> startRecording(@RequestBody StartRecordingRequest request) {
        return respond(recordingManager.startRecording(
                request.type(), request.recorderKey(), request.startedAtEpochMillis()));
    }

    @PostMapping("/{recordingId}/transcript-segments")
    public ResponseEntity<Map<String, Object>> addTranscriptSegment(@PathVariable long recordingId,
                                                                    @RequestBody AddTranscriptSegmentRequest request) {
        return respond(recordingManager.addTranscriptSegment(
                recordingId, request.sequenceNumber(), request.secondsFromStart(), request.text()));
    }

    @PostMapping("/{recordingId}/pause")
    public ResponseEntity<Map<String, Object>> pauseRecording(@PathVariable long recordingId) {
        return respond(recordingManager.pauseRecording(recordingId));
    }

    @PostMapping("/{recordingId}/resume")
    public ResponseEntity<Map<String, Object>> resumeRecording(@PathVariable long recordingId) {
        return respond(recordingManager.resumeRecording(recordingId));
    }

    @PostMapping("/{recordingId}/end")
    public ResponseEntity<Map<String, Object>> endRecording(@PathVariable long recordingId,
                                                            @RequestBody EndRecordingRequest request) {
        return respond(recordingManager.endRecording(recordingId, request.endedAtEpochMillis()));
    }

    @GetMapping("/next-awaiting-summary")
    public ResponseEntity<Map<String, Object>> getNextAwaitingSummary() {
        return respond(recordingManager.getNextAwaitingSummary());
    }

    @PutMapping("/{recordingId}/summary")
    public ResponseEntity<Map<String, Object>> saveSummary(@PathVariable long recordingId,
                                                           @RequestBody SaveSummaryRequest request) {
        return respond(recordingManager.saveSummary(recordingId, request.summary()));
    }

    @PutMapping("/{recordingId}/summary-error")
    public ResponseEntity<Map<String, Object>> reportSummaryError(@PathVariable long recordingId,
                                                                  @RequestBody ReportSummaryErrorRequest request) {
        return respond(recordingManager.reportSummaryError(recordingId, request.errorMessage()));
    }

    private static ResponseEntity<Map<String, Object>> respond(Map<String, Object> response) {
        return ResponseEntity.status((int) response.get("status")).body(response);
    }
}
