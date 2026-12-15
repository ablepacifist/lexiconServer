package lexicon.api;

import lexicon.logic.RecordingManagerService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.function.IntFunction;

/**
 * Recordings as the website shows them. Thin by design: who may see or change what is decided in
 * {@link RecordingManagerService}; this only works out who is calling.
 */
@RestController
@RequestMapping("/api/recordings")
public class RecordingController {

    private final RecordingManagerService recordingManager;

    public RecordingController(RecordingManagerService recordingManager) {
        this.recordingManager = recordingManager;
    }

    public record UpdateRecordingRequest(String title, String summary) {
    }

    public record SetVocabularyRequest(String type, String vocabulary) {
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> listRecordings(@RequestParam String type) {
        return respondToPlayer(playerId -> recordingManager.listRecordings(playerId, type));
    }

    @GetMapping("/{recordingId}")
    public ResponseEntity<Map<String, Object>> getRecording(@PathVariable long recordingId) {
        return respondToPlayer(playerId -> recordingManager.getRecording(playerId, recordingId));
    }

    @GetMapping("/{recordingId}/transcript")
    public ResponseEntity<Map<String, Object>> getTranscript(@PathVariable long recordingId) {
        return respondToPlayer(playerId -> recordingManager.getTranscript(playerId, recordingId));
    }

    @PutMapping("/{recordingId}")
    public ResponseEntity<Map<String, Object>> updateRecording(@PathVariable long recordingId,
                                                               @RequestBody UpdateRecordingRequest request) {
        return respondToPlayer(playerId ->
                recordingManager.updateRecording(playerId, recordingId, request.title(), request.summary()));
    }

    @DeleteMapping("/{recordingId}")
    public ResponseEntity<Map<String, Object>> deleteRecording(@PathVariable long recordingId) {
        return respondToPlayer(playerId -> recordingManager.deleteRecording(playerId, recordingId));
    }

    @PostMapping("/{recordingId}/request-summary")
    public ResponseEntity<Map<String, Object>> requestNewSummary(@PathVariable long recordingId) {
        return respondToPlayer(playerId -> recordingManager.requestNewSummary(playerId, recordingId));
    }

    @PutMapping("/vocabulary")
    public ResponseEntity<Map<String, Object>> setVocabulary(@RequestBody SetVocabularyRequest request) {
        return respondToPlayer(playerId ->
                recordingManager.setVocabulary(playerId, request.type(), request.vocabulary()));
    }

    private static ResponseEntity<Map<String, Object>> respondToPlayer(IntFunction<Map<String, Object>> action) {
        LexiconPrincipal caller = LexiconPrincipal.current();
        if (caller == null || caller.getUserId() == null) {
            return ResponseEntity.status(401).body(Map.of("success", false, "message", "Sign in first."));
        }
        Map<String, Object> response = action.apply(caller.getUserId());
        return ResponseEntity.status((int) response.get("status")).body(response);
    }
}
