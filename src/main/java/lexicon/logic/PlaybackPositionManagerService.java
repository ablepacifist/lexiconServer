package lexicon.logic;

import lexicon.object.PlaybackPosition;

import java.util.List;

public interface PlaybackPositionManagerService {

    boolean savePosition(int userId, int mediaFileId, double position, double duration, boolean completed);

    PlaybackPosition getPosition(int userId, int mediaFileId);

    List<PlaybackPosition> getUserPositions(int userId);

    boolean deletePosition(int userId, int mediaFileId);

    boolean shouldMarkCompleted(double position, double duration);
}
