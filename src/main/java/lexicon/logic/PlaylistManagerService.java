package lexicon.logic;

import lexicon.object.Playlist;

import java.util.List;

public interface PlaylistManagerService {

    int createPlaylist(Playlist playlist);

    Playlist getPlaylistById(int playlistId);

    Playlist getPlaylistWithItems(int playlistId);

    List<Playlist> getPlaylistsByUser(int userId);

    List<Playlist> getPublicPlaylists();

    List<Playlist> getPublicPlaylists(String mediaType);

    boolean updatePlaylist(Playlist playlist, int userId);

    boolean deletePlaylist(int playlistId, int userId);

    boolean deletePlaylist(int playlistId, int userId, boolean deleteMediaFiles);

    boolean addItemToPlaylist(int playlistId, int mediaFileId, int userId);

    boolean removeItemFromPlaylist(int playlistId, int mediaFileId, int userId);

    boolean reorderPlaylist(int playlistId, List<Integer> mediaFileIds, int userId);
}
