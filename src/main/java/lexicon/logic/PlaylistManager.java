package lexicon.logic;

import lexicon.data.IPlaylistDatabase;
import lexicon.object.MediaFile;
import lexicon.object.MediaType;
import lexicon.object.Playlist;
import lexicon.object.PlaylistItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class PlaylistManager implements PlaylistManagerService {

    private static final Logger log = LoggerFactory.getLogger(PlaylistManager.class);
    
    @Autowired
    private IPlaylistDatabase playlistDatabase;
    
    @Autowired
    private MediaManagerService mediaManager;

    public int createPlaylist(Playlist playlist) {
        if (playlist.getName() == null || playlist.getName().trim().isEmpty()) {
            throw new IllegalArgumentException("Playlist name cannot be empty");
        }
        if (playlist.getMediaType() == null) {
            throw new IllegalArgumentException("Choose music, video or audiobook for the playlist");
        }
        // The server decides when a playlist was created. The Android app sends its model's
        // default, "createdDate": "", which Jackson reads as null; the insert then threw and
        // every playlist made in the app failed with a 500.
        playlist.setCreatedDate(java.time.LocalDateTime.now());
        int playlistId = playlistDatabase.createPlaylist(playlist);
        if (playlistId > 0 && playlist.getMediaFileIds() != null) {
            int position = 0;
            for (Integer mediaFileId : playlist.getMediaFileIds()) {
                playlistDatabase.addItemToPlaylist(playlistId, mediaFileId, position++);
            }
        }
        return playlistId;
    }
    
    public Playlist getPlaylistById(int playlistId) {
        return playlistDatabase.getPlaylistById(playlistId);
    }
    
    public Playlist getPlaylistWithItems(int playlistId) {
        return playlistDatabase.getPlaylistWithItems(playlistId);
    }
    
    public List<Playlist> getPlaylistsByUser(int userId) {
        return playlistDatabase.getPlaylistsByUser(userId);
    }
    
    public List<Playlist> getPublicPlaylists() {
        return playlistDatabase.getPublicPlaylists();
    }

    public List<Playlist> getPublicPlaylists(String mediaType) {
        List<Playlist> all = playlistDatabase.getPublicPlaylists();
        if (mediaType == null || mediaType.isEmpty()) return all;
        return all.stream()
                .filter(p -> p.getMediaType() != null && mediaType.equalsIgnoreCase(p.getMediaType().name()))
                .collect(java.util.stream.Collectors.toList());
    }
    
    public boolean updatePlaylist(Playlist playlist, int userId) {
        Playlist existing = playlistDatabase.getPlaylistById(playlist.getId());
        if (existing == null) {
            return false;
        }
        
        // Only allow owner to update
        if (existing.getCreatedBy() != userId) {
            throw new SecurityException("Not authorized to update this playlist");
        }
        
        return playlistDatabase.updatePlaylist(playlist);
    }
    
    public boolean deletePlaylist(int playlistId, int userId) {
        return deletePlaylist(playlistId, userId, false);
    }
    
    public boolean deletePlaylist(int playlistId, int userId, boolean deleteMediaFiles) {
        Playlist existing = playlistDatabase.getPlaylistById(playlistId);
        if (existing == null) {
            return false;
        }
        
        // Only allow owner to delete
        if (existing.getCreatedBy() != userId) {
            throw new SecurityException("Not authorized to delete this playlist");
        }
        
        // If user wants to delete media files, get the playlist items first
        if (deleteMediaFiles) {
            List<PlaylistItem> items = playlistDatabase.getPlaylistItems(playlistId);
            for (PlaylistItem item : items) {
                try {
                    // Delete each media file (this includes security checks)
                    mediaManager.deleteMediaFile(item.getMediaFileId(), userId);
                } catch (Exception e) {
                    log.warn("Failed to delete media file {}: {}", item.getMediaFileId(), e.getMessage());
                    // Continue with other files even if one fails
                }
            }
        }
        
        return playlistDatabase.deletePlaylist(playlistId);
    }
    
    public boolean addItemToPlaylist(int playlistId, int mediaFileId, int userId) {
        Playlist playlist = playlistDatabase.getPlaylistById(playlistId);
        if (playlist == null) {
            return false;
        }

        // Only allow owner to modify
        if (playlist.getCreatedBy() != userId) {
            throw new SecurityException("Not authorized to modify this playlist");
        }

        MediaFile media = mediaManager.getMediaFileById(mediaFileId);
        if (media == null) {
            return false;
        }
        if (playlist.getMediaType() != null && media.getMediaType() != null
                && !isCompatible(playlist.getMediaType(), media.getMediaType())) {
            throw new IllegalArgumentException(
                    media.getMediaType() + " files cannot be added to a " + playlist.getMediaType() + " playlist");
        }

        // Get current item count to determine position
        List<PlaylistItem> items = playlistDatabase.getPlaylistItems(playlistId);
        int position = items.size();

        return playlistDatabase.addItemToPlaylist(playlistId, mediaFileId, position);
    }

    private boolean isCompatible(MediaType playlistType, MediaType mediaType) {
        if (playlistType == mediaType) return true;
        if (playlistType == MediaType.MUSIC && mediaType == MediaType.MUSIC) return true;
        return false;
    }
    
    public boolean removeItemFromPlaylist(int playlistId, int mediaFileId, int userId) {
        Playlist playlist = playlistDatabase.getPlaylistById(playlistId);
        if (playlist == null) {
            return false;
        }
        
        // Only allow owner to modify
        if (playlist.getCreatedBy() != userId) {
            throw new SecurityException("Not authorized to modify this playlist");
        }
        
        return playlistDatabase.removeItemFromPlaylist(playlistId, mediaFileId);
    }
    
    public boolean reorderPlaylist(int playlistId, List<Integer> mediaFileIds, int userId) {
        Playlist playlist = playlistDatabase.getPlaylistById(playlistId);
        if (playlist == null) {
            return false;
        }
        
        // Only allow owner to modify
        if (playlist.getCreatedBy() != userId) {
            throw new SecurityException("Not authorized to modify this playlist");
        }
        
        return playlistDatabase.reorderPlaylist(playlistId, mediaFileIds);
    }
    
}
