package lexicon.api;

import lexicon.logic.PlaylistManagerService;
import lexicon.logic.YoutubePlaylistImporter;
import lexicon.object.Playlist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.task.TaskExecutor;
import org.springframework.beans.factory.annotation.Qualifier;

@RestController
@RequestMapping("/api/playlists")
@CrossOrigin(origins = "*")
public class PlaylistController {

    private static final Logger log = LoggerFactory.getLogger(PlaylistController.class);

    @Autowired
    private PlaylistManagerService playlistManager;

    @Autowired
    @Qualifier("applicationTaskExecutor")
    private TaskExecutor taskExecutor;

    @Autowired
    private YoutubePlaylistImporter youtubePlaylistImporter;

    private final Map<String, SseEmitter> playlistImportEmitters = new ConcurrentHashMap<>();
    
    /**
     * Create a new playlist
     */
    @PostMapping
    public ResponseEntity<?> createPlaylist(
            @RequestBody Playlist playlist,
            @RequestParam("userId") Integer userId) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        try {
            playlist.setCreatedBy(userId);
            int playlistId = playlistManager.createPlaylist(playlist);

            if (playlistId > 0) {
                playlist.setId(playlistId);
                return ResponseEntity.ok(playlist);
            } else {
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Failed to create playlist");
            }
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body("Error creating playlist: " + e.getMessage());
        }
    }
    
    /**
     * Get playlists created by the current user
     */
    @GetMapping("/user/{userId}")
    public ResponseEntity<?> getUserPlaylists(@PathVariable Integer userId) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        try {
            List<Playlist> playlists = playlistManager.getPlaylistsByUser(userId);
            return ResponseEntity.ok(playlists);
        } catch (Exception e) {
            log.error("Error fetching user playlists", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body("Error fetching playlists: " + e.getMessage());
        }
    }
    
    /**
     * Get all public playlists, optionally filtered by media type
     */
    @GetMapping("/public")
    public ResponseEntity<?> getPublicPlaylists(
            @RequestParam(value = "mediaType", required = false) String mediaType) {
        try {
            return ResponseEntity.ok(playlistManager.getPublicPlaylists(mediaType));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body("Error fetching public playlists: " + e.getMessage());
        }
    }
    
    /**
     * Get a specific playlist with all items
     */
    @GetMapping("/{id}")
    public ResponseEntity<?> getPlaylist(@PathVariable int id) {
        try {
            Playlist playlist = playlistManager.getPlaylistWithItems(id);
            
            if (playlist == null) {
                return ResponseEntity.notFound().build();
            }
            
            return ResponseEntity.ok(playlist);
        } catch (Exception e) {
            log.error("Error fetching playlist {}", id, e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body("Error fetching playlist: " + e.getMessage());
        }
    }
    
    /**
     * Update playlist metadata
     */
    @PutMapping("/{id}")
    public ResponseEntity<?> updatePlaylist(
            @PathVariable int id,
            @RequestBody Playlist playlist,
            @RequestParam("userId") Integer userId) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        try {
            playlist.setId(id);
            boolean success = playlistManager.updatePlaylist(playlist, userId);
            
            if (success) {
                return ResponseEntity.ok(playlist);
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error updating playlist");
        }
    }
    
    /**
     * Delete a playlist
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<?> deletePlaylist(
            @PathVariable int id,
            @RequestParam("userId") Integer userId,
            @RequestParam(value = "deleteMediaFiles", defaultValue = "false") boolean deleteMediaFiles) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        try {
            boolean success = playlistManager.deletePlaylist(id, userId, deleteMediaFiles);
            
            if (success) {
                String message = deleteMediaFiles 
                    ? "Playlist and associated media files deleted successfully"
                    : "Playlist deleted successfully";
                return ResponseEntity.ok(message);
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error deleting playlist: " + e.getMessage());
        }
    }
    
    /**
     * Add a media file to a playlist
     */
    @PostMapping("/{id}/items")
    public ResponseEntity<?> addItem(
            @PathVariable int id,
            @RequestBody Map<String, Integer> body,
            @RequestParam("userId") Integer userId) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        Integer mediaFileId = body.get("mediaFileId");
        if (mediaFileId == null) {
            return ResponseEntity.badRequest().body("mediaFileId is required");
        }
        
        try {
            boolean success = playlistManager.addItemToPlaylist(id, mediaFileId, userId);
            
            if (success) {
                return ResponseEntity.ok("Item added to playlist");
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error adding item");
        }
    }
    
    /**
     * Remove a media file from a playlist
     */
    @DeleteMapping("/{id}/items/{mediaId}")
    public ResponseEntity<?> removeItem(
            @PathVariable int id,
            @PathVariable int mediaId,
            @RequestParam("userId") Integer userId) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        try {
            boolean success = playlistManager.removeItemFromPlaylist(id, mediaId, userId);
            
            if (success) {
                return ResponseEntity.ok("Item removed from playlist");
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error removing item");
        }
    }
    
    /**
     * Reorder playlist items
     */
    @PutMapping("/{id}/reorder")
    public ResponseEntity<?> reorderPlaylist(
            @PathVariable int id,
            @RequestBody Map<String, List<Integer>> body,
            @RequestParam("userId") Integer userId) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        List<Integer> mediaFileIds = body.get("mediaFileIds");
        if (mediaFileIds == null || mediaFileIds.isEmpty()) {
            return ResponseEntity.badRequest().body("mediaFileIds is required");
        }
        
        try {
            boolean success = playlistManager.reorderPlaylist(id, mediaFileIds, userId);
            
            if (success) {
                return ResponseEntity.ok("Playlist reordered");
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(e.getMessage());
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error reordering playlist");
        }
    }
    
    /**
     * Import a YouTube playlist with progress tracking
     * POST /api/playlists/import-youtube
     */
    @PostMapping("/import-youtube")
    public ResponseEntity<?> importYoutubePlaylist(
            @RequestParam("url") String playlistUrl,
            @RequestParam("userId") Integer userId,
            @RequestParam(value = "playlistName", required = false) String playlistName,
            @RequestParam(value = "isPublic", defaultValue = "true") Boolean isPublic,
            @RequestParam(value = "mediaIsPublic", defaultValue = "false") Boolean mediaIsPublic,
            @RequestParam(value = "mediaType", defaultValue = "MUSIC") String mediaType,
            @RequestParam(value = "downloadType", defaultValue = "AUDIO_ONLY") String downloadType) {
        
        if (userId == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("User ID required");
        }
        
        if (playlistUrl == null || playlistUrl.trim().isEmpty()) {
            return ResponseEntity.badRequest().body("Playlist URL is required");
        }
        
        try {
            String importId = "import_" + System.currentTimeMillis() + "_" + userId;
            
            Map<String, Object> response = new java.util.HashMap<>();
            response.put("status", "processing");
            response.put("message", "Playlist import started");
            response.put("importId", importId);
            
            taskExecutor.execute(() -> {
                try {
                    SseEmitter emitter = playlistImportEmitters.get(importId);
                    if (emitter != null) {
                        sendProgress(emitter, "Starting playlist import...", 0, 0, 0, 0);
                    }
                    
                    YoutubePlaylistImporter.ImportResult result = youtubePlaylistImporter.importPlaylist(
                        playlistUrl, userId, playlistName, isPublic, mediaIsPublic, mediaType, downloadType,
                        (message, total, successful, failed) -> {
                            SseEmitter progressEmitter = playlistImportEmitters.get(importId);
                            if (progressEmitter != null) {
                                sendProgress(progressEmitter, message, total, successful, failed, successful + failed);
                            } else {
                                log.debug("SSE disconnected but continuing: {} ({}/{})", message, successful, total);
                            }
                        }
                    );
                    
                    // Send completion
                    if (emitter != null) {
                        sendCompletion(emitter, result);
                    }
                    
                } catch (Exception e) {
                    log.error("Error in playlist import", e);
                    SseEmitter emitter = playlistImportEmitters.get(importId);
                    if (emitter != null) {
                        sendError(emitter, "Import failed: " + e.getMessage());
                    }
                } finally {
                    playlistImportEmitters.remove(importId);
                }
            });
            
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            log.error("Error starting playlist import", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body("Error starting playlist import: " + e.getMessage());
        }
    }
    
    /**
     * Get SSE stream for playlist import progress
     * GET /api/playlists/import-progress/{importId}
     */
    @GetMapping("/import-progress/{importId}")
    public SseEmitter getImportProgress(@PathVariable String importId) {
        SseEmitter emitter = new SseEmitter(24 * 60 * 60 * 1000L); // 24 hour timeout - effectively no timeout
        
        emitter.onCompletion(() -> playlistImportEmitters.remove(importId));
        emitter.onTimeout(() -> playlistImportEmitters.remove(importId));
        emitter.onError((ex) -> playlistImportEmitters.remove(importId));
        
        playlistImportEmitters.put(importId, emitter);
        
        // Send initial connection confirmation
        try {
            Map<String, Object> connected = new java.util.HashMap<>();
            connected.put("type", "connected");
            connected.put("message", "Connected to progress stream");
            connected.put("importId", importId);
            emitter.send(SseEmitter.event().name("connected").data(connected));
        } catch (Exception e) {
            log.warn("Error sending connection confirmation: {}", e.getMessage());
        }
        
        return emitter;
    }
    
    private void sendProgress(SseEmitter emitter, String message, int total, int successful, int failed, int processed) {
        try {
            if (emitter == null) {
                log.warn("Cannot send progress: emitter is null");
                return;
            }
            
            Map<String, Object> progress = new java.util.HashMap<>();
            progress.put("type", "progress");
            progress.put("message", message);
            progress.put("total", total);
            progress.put("successful", successful);
            progress.put("failed", failed);
            progress.put("processed", processed);
            progress.put("percentage", total > 0 ? (processed * 100 / total) : 0);
            
            emitter.send(SseEmitter.event().name("progress").data(progress));
            log.debug("Progress sent: {} ({}/{})", message, successful, total);
        } catch (java.io.IOException e) {
            log.debug("SSE connection broken, removing emitter: {}", e.getMessage());
            // Don't try to send error - connection is broken
        } catch (Exception e) {
            log.error("Error sending progress: {}", e.getMessage());
            try {
                emitter.completeWithError(e);
            } catch (Exception ignored) {}
        }
    }
    
    private void sendCompletion(SseEmitter emitter, YoutubePlaylistImporter.ImportResult result) {
        try {
            Map<String, Object> completion = new java.util.HashMap<>();
            completion.put("type", "completed");
            completion.put("playlistId", result.playlistId);
            completion.put("totalTracks", result.totalTracks);
            completion.put("successfulTracks", result.successfulTracks);
            completion.put("failedTracks", result.failedTracks);
            completion.put("message", String.format("Import completed: %d/%d tracks successful", 
                result.successfulTracks, result.totalTracks));
            
            emitter.send(SseEmitter.event().name("completed").data(completion));
            emitter.complete();
        } catch (Exception e) {
            log.error("Error sending completion: {}", e.getMessage());
        }
    }
    
    private void sendError(SseEmitter emitter, String errorMessage) {
        try {
            Map<String, Object> error = new java.util.HashMap<>();
            error.put("type", "error");
            error.put("message", errorMessage);
            
            emitter.send(SseEmitter.event().name("error").data(error));
            emitter.complete();
        } catch (Exception e) {
            log.error("Error sending SSE error: {}", e.getMessage());
        }
    }
}
