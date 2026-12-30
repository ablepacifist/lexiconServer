package lexicon.service;

import lexicon.object.Playback;
import lexicon.object.SyncDevice;

import java.util.List;

/**
 * Devices the lights can sync to. Every bean of this type is offered on the Lights page and in the app, so another
 * kind of device only needs one more of these. A device that plays Lexicon's own media needs no code here: it
 * reports what it plays to {@code /api/lights/playback}, see {@link PlaybackTracker}.
 */
public interface SyncSource {

    List<SyncDevice> devices(long nowMillis);

    /** What the device plays now, or null. Asked many times a second while the lights follow it. */
    default Playback playbackOf(String deviceId, long nowMillis) {
        return null;
    }
}
