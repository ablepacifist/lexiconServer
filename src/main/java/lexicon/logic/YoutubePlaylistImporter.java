package lexicon.logic;

import lexicon.data.IPlaylistDatabase;
import lexicon.object.MediaType;
import lexicon.object.Playlist;
import lexicon.object.PlaylistItem;
import lexicon.service.YoutubeImportService;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class YoutubePlaylistImporter {

    private static final Logger log = LoggerFactory.getLogger(YoutubePlaylistImporter.class);

    @Autowired
    private IPlaylistDatabase playlistDatabase;

    @Autowired
    private PlaylistManagerService playlistManager;

    @Autowired
    private YoutubeImportService youtubeImportService;

    @FunctionalInterface
    public interface ImportProgressCallback {
        void onProgress(String message, int total, int successful, int failed);
    }

    public ImportResult importPlaylist(String playlistUrl, int userId, String customPlaylistName,
                                       boolean isPublic, boolean mediaIsPublic) {
        return importPlaylist(playlistUrl, userId, customPlaylistName, isPublic, mediaIsPublic, "MUSIC", "AUDIO_ONLY", null);
    }

    public ImportResult importPlaylist(String playlistUrl, int userId, String customPlaylistName,
                                       boolean isPublic, boolean mediaIsPublic, String mediaType,
                                       String downloadType, ImportProgressCallback callback) {
        ImportResult result = new ImportResult();

        try {
            log.info("Starting YouTube playlist import for URL: {}", playlistUrl);

            YoutubeImportService.PlaylistMetadata metadata = youtubeImportService.fetchPlaylistMetadata(playlistUrl);

            String playlistName = (customPlaylistName != null && !customPlaylistName.trim().isEmpty())
                ? customPlaylistName : metadata.name;

            if (callback != null) {
                callback.onProgress("Counting playlist entries...", 0, 0, 0);
            }

            List<JsonNode> allEntries = new ArrayList<>();
            allEntries.add(metadata.firstEntry);

            String line;
            while ((line = metadata.reader.readLine()) != null) {
                try {
                    JsonNode entry = metadata.mapper.readTree(line);
                    allEntries.add(entry);
                } catch (Exception e) {
                    log.warn("Error parsing playlist entry: {}", e.getMessage());
                }
            }

            metadata.process.waitFor();
            metadata.reader.close();

            result.totalTracks = allEntries.size();
            log.info("Found {} tracks in playlist", result.totalTracks);

            Playlist playlist = new Playlist();
            playlist.setName(playlistName);
            playlist.setDescription("Imported from YouTube");
            playlist.setMediaType(MediaType.fromString(mediaType));
            playlist.setCreatedBy(userId);
            playlist.setPublic(isPublic);

            int playlistId = playlistManager.createPlaylist(playlist);
            result.playlistId = playlistId;
            log.info("Created playlist ID: {}", playlistId);

            if (callback != null) {
                callback.onProgress("Created playlist: " + playlistName + ". Processing " + result.totalTracks + " tracks...",
                                  result.totalTracks, 0, 0);
            }

            int processed = 0;
            for (JsonNode entry : allEntries) {
                processed++;
                try {
                    if (processPlaylistEntry(entry, playlistId, userId, playlistName, mediaIsPublic, mediaType, downloadType)) {
                        result.successfulTracks++;
                    } else {
                        result.failedTracks++;
                    }

                    if (callback != null) {
                        callback.onProgress(
                            String.format("Processing track %d/%d...", processed, result.totalTracks),
                            result.totalTracks, result.successfulTracks, result.failedTracks);
                    }
                } catch (Exception e) {
                    log.warn("Error processing playlist entry: {}", e.getMessage());
                    result.failedTracks++;

                    if (callback != null) {
                        callback.onProgress(
                            String.format("Error on track %d/%d: %s", processed, result.totalTracks, e.getMessage()),
                            result.totalTracks, result.successfulTracks, result.failedTracks);
                    }
                }

                Thread.sleep(2000);
            }

            result.success = true;
            log.info("Playlist import complete: {}/{} tracks successfully added", result.successfulTracks, result.totalTracks);

            if (callback != null) {
                callback.onProgress(
                    String.format("Import completed: %d successful, %d failed", result.successfulTracks, result.failedTracks),
                    result.totalTracks, result.successfulTracks, result.failedTracks);
            }

        } catch (Exception e) {
            result.success = false;
            result.errorMessage = e.getMessage();
            log.error("Error importing playlist: {}", e.getMessage(), e);

            if (callback != null) {
                callback.onProgress("Import failed: " + e.getMessage(), result.totalTracks, result.successfulTracks, result.failedTracks);
            }
        }

        return result;
    }

    private boolean processPlaylistEntry(JsonNode entry, int playlistId, int userId,
                                          String playlistName, boolean mediaIsPublic,
                                          String mediaType, String downloadType) {
        try {
            String videoId = entry.get("id").asText();
            String title = entry.get("title").asText();

            log.debug("Processing: {}", title);

            int mediaId = youtubeImportService.downloadAndUploadMedia(
                videoId, title, playlistName, userId, mediaIsPublic, mediaType, downloadType);

            if (mediaId > 0) {
                List<PlaylistItem> items = playlistDatabase.getPlaylistItems(playlistId);
                int position = items.size();
                playlistDatabase.addItemToPlaylist(playlistId, mediaId, position);

                log.debug("Added: {}", title);
                return true;
            } else {
                log.warn("Failed to upload: {}", title);
                return false;
            }
        } catch (Exception e) {
            log.warn("Error processing entry: {}", e.getMessage());
            return false;
        }
    }

    public static class ImportResult {
        public boolean success = false;
        public int playlistId = -1;
        public int totalTracks = 0;
        public int successfulTracks = 0;
        public int failedTracks = 0;
        public String errorMessage = null;
    }
}
