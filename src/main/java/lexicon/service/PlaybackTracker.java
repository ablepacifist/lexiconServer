package lexicon.service;

import lexicon.data.IMediaDatabase;
import lexicon.object.LightShowMode;
import lexicon.object.MediaFile;
import lexicon.object.Playback;
import lexicon.object.SyncDevice;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What browsers, phones and Lexi are playing, and how far along it is, from what they report themselves. A device
 * reports when something changes and every few seconds in between; the time in between is counted on from there.
 */
@Service
@Order(1)
public class PlaybackTracker implements SyncSource {

    private static final long STOPPED_AFTER_MILLIS = 30_000;
    private static final long FORGET_DEVICE_AFTER_MILLIS = 3_600_000;
    /** Reports arrive a little late, each by a different amount; bigger differences are a real jump. */
    private static final long LATENESS_MILLIS = 300;
    /** Offered even before they have played anything. */
    private static final Map<String, String> PERMANENT_DEVICES = Map.of("lexi", "Lexi Pi");

    /** @param playback what it played at the last report, or null */
    private record Device(String name, Playback playback, long reportedAtMillis, long wantedAtMillis) {
        Playback playbackAt(long nowMillis) {
            return nowMillis - reportedAtMillis > STOPPED_AFTER_MILLIS ? null : playback;
        }

        Device wantedAt(long nowMillis) {
            return new Device(name, playback, reportedAtMillis, nowMillis);
        }
    }

    private final IMediaDatabase mediaDatabase;
    private final Map<String, Device> devices = new LinkedHashMap<>();

    public PlaybackTracker(IMediaDatabase mediaDatabase) {
        this.mediaDatabase = mediaDatabase;
        PERMANENT_DEVICES.forEach((id, name) -> devices.put(id, new Device(name, null, 0, 0)));
    }

    /** Makes a device known that hasn't played anything yet, so the lights can wait for it. */
    public synchronized void introduce(String deviceId, String name, long nowMillis) {
        Device known = devices.get(deviceId);
        devices.put(deviceId, known == null ? new Device(name, null, nowMillis, nowMillis)
                : new Device(name, known.playback(), known.reportedAtMillis(), nowMillis));
    }

    public synchronized void report(String deviceId, String name, int mediaId, double positionSeconds,
                                    boolean playing, long nowMillis) {
        devices.put(deviceId, new Device(name,
                playing ? playbackFrom(devices.get(deviceId), mediaId, positionSeconds, nowMillis) : null,
                nowMillis, nowMillis));
    }

    private Playback playbackFrom(Device known, int mediaId, double positionSeconds, long nowMillis) {
        long startedAt = nowMillis - Math.round(positionSeconds * 1000);
        Playback previous = known == null ? null : known.playback();
        if (previous == null || previous.mediaId() != mediaId) {
            MediaFile media = mediaDatabase.getMediaFile(mediaId);
            return media == null ? null : new Playback(mediaId, media.getTitle(), startedAt);
        }
        if (Math.abs(startedAt - previous.startedAtMillis()) < LATENESS_MILLIS) {
            startedAt = Math.min(startedAt, previous.startedAtMillis()); // the least delayed report is the truest
        }
        return new Playback(mediaId, previous.title(), startedAt);
    }

    @Override
    public synchronized List<SyncDevice> devices(long nowMillis) {
        devices.entrySet().removeIf(entry -> !PERMANENT_DEVICES.containsKey(entry.getKey())
                && nowMillis - entry.getValue().wantedAtMillis() > FORGET_DEVICE_AFTER_MILLIS);
        return devices.entrySet().stream().map(entry -> {
            Playback playback = entry.getValue().playbackAt(nowMillis);
            return new SyncDevice(entry.getKey(), entry.getValue().name(), LightShowMode.PLAYBACK, true,
                    playback == null ? null : playback.title());
        }).toList();
    }

    @Override
    public synchronized Playback playbackOf(String deviceId, long nowMillis) {
        Device device = devices.computeIfPresent(deviceId, (id, known) -> known.wantedAt(nowMillis));
        return device == null ? null : device.playbackAt(nowMillis);
    }
}
