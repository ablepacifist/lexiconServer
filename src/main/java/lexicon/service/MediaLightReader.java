package lexicon.service;

import jakarta.annotation.PreDestroy;
import lexicon.data.IMediaDatabase;
import lexicon.object.LightColor;
import lexicon.object.MediaFile;
import lexicon.object.MediaType;
import lexicon.object.SoundTimeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Reads the sound and the picture of stored media for the lights, a few minutes at a time and slightly ahead of
 * what is playing. Looking something up never waits: until a part has been read, the answer is null.
 */
@Service
public class MediaLightReader {

    private static final Logger log = LoggerFactory.getLogger(MediaLightReader.class);
    private static final int SOUND_PART_SECONDS = 300;
    private static final int PICTURE_PART_SECONDS = 60;
    private static final int PICTURES_PER_SECOND = 4;
    private static final int PARTS_KEPT = 12;
    private static final int RETRY_SECONDS = 15;

    /** A place in a part that has been read. */
    public record Sound(SoundTimeline timeline, long millisIntoTimeline) {
    }

    private interface PartReader<T> {
        T read(int mediaId, int startSecond) throws IOException;
    }

    private final IMediaDatabase mediaDatabase;
    private final OptimizedFileStorageService storage;
    private final Set<Process> running = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService readers = Executors.newScheduledThreadPool(2, task -> {
        Thread thread = new Thread(task, "lights-media-reader");
        thread.setDaemon(true);
        return thread;
    });
    private final Parts<SoundTimeline> sounds = new Parts<>(SOUND_PART_SECONDS, this::readSound);
    private final Parts<List<LightColor[]>> pictures = new Parts<>(PICTURE_PART_SECONDS, this::readPictures);

    public MediaLightReader(IMediaDatabase mediaDatabase, OptimizedFileStorageService storage) {
        this.mediaDatabase = mediaDatabase;
        this.storage = storage;
    }

    public Sound soundAt(int mediaId, long positionMillis) {
        SoundTimeline timeline = sounds.at(mediaId, positionMillis);
        return timeline == null ? null : new Sound(timeline, positionMillis % (SOUND_PART_SECONDS * 1000L));
    }

    /** The colors of the left and right half of a video's picture; null for anything without a picture. */
    public LightColor[] pictureAt(int mediaId, long positionMillis) {
        List<LightColor[]> part = pictures.at(mediaId, positionMillis);
        if (part == null || part.isEmpty()) {
            return null;
        }
        int index = (int) (positionMillis % (PICTURE_PART_SECONDS * 1000L) * PICTURES_PER_SECOND / 1000);
        return part.get(Math.min(index, part.size() - 1));
    }

    @PreDestroy
    public void stop() {
        readers.shutdownNow();
        running.forEach(Process::destroyForcibly);
    }

    private SoundTimeline readSound(int mediaId, int startSecond) throws IOException {
        return decode(mediaId, startSecond, SOUND_PART_SECONDS,
                List.of("-vn", "-sn", "-dn", "-ac", "1", "-ar", String.valueOf(SoundAnalyzer.SAMPLE_RATE), "-f", "s16le"),
                sound -> SoundAnalyzer.analyze(sound, SOUND_PART_SECONDS));
    }

    private List<LightColor[]> readPictures(int mediaId, int startSecond) throws IOException {
        if (mediaDatabase.getMediaFile(mediaId).getMediaType() != MediaType.VIDEO) {
            return List.of(); // a song's cover art would hold one color for the whole song
        }
        String filter = "fps=" + PICTURES_PER_SECOND + ",scale=" + PictureColors.WIDTH + ":" + PictureColors.HEIGHT
                + ":flags=fast_bilinear";
        return decode(mediaId, startSecond, PICTURE_PART_SECONDS,
                List.of("-an", "-sn", "-dn", "-vf", filter, "-pix_fmt", "rgb24", "-f", "rawvideo"), stream -> {
                    List<LightColor[]> colors = new ArrayList<>();
                    byte[] picture = new byte[PictureColors.BYTES];
                    while (stream.readNBytes(picture, 0, picture.length) == picture.length) {
                        colors.add(PictureColors.leftAndRight(picture, 0));
                    }
                    return colors;
                });
    }

    private interface OutputReader<T> {
        T read(InputStream output) throws IOException;
    }

    private <T> T decode(int mediaId, int startSecond, int seconds, List<String> output, OutputReader<T> reader)
            throws IOException {
        MediaFile media = mediaDatabase.getMediaFile(mediaId);
        Path file = storage.resolveStoredPath(media.getFilePath());
        List<String> command = new ArrayList<>(List.of("ffmpeg", "-nostdin", "-v", "error",
                "-ss", String.valueOf(startSecond), "-t", String.valueOf(seconds), "-i", file.toString()));
        command.addAll(output);
        command.add("-");
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        running.add(process);
        try (InputStream stream = process.getInputStream()) {
            T result = reader.read(stream);
            stream.transferTo(java.io.OutputStream.nullOutputStream());
            if (process.waitFor() != 0) {
                throw new IOException("ffmpeg could not read media " + mediaId);
            }
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Stopped while reading media " + mediaId, e);
        } finally {
            process.destroyForcibly();
            running.remove(process);
        }
    }

    /** The parts read so far, the least recently used ones dropped first. */
    private final class Parts<T> {
        private record Key(int mediaId, int index) {
        }

        private final int secondsPerPart;
        private final PartReader<T> reader;
        private final Map<Key, CompletableFuture<T>> parts = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Key, CompletableFuture<T>> eldest) {
                return size() > PARTS_KEPT;
            }
        };

        private Parts(int secondsPerPart, PartReader<T> reader) {
            this.secondsPerPart = secondsPerPart;
            this.reader = reader;
        }

        private synchronized T at(int mediaId, long positionMillis) {
            long partMillis = secondsPerPart * 1000L;
            int index = (int) (Math.max(0, positionMillis) / partMillis);
            CompletableFuture<T> current = request(new Key(mediaId, index));
            if (positionMillis % partMillis > partMillis / 2) {
                request(new Key(mediaId, index + 1));
            }
            return current.getNow(null);
        }

        private CompletableFuture<T> request(Key key) {
            return parts.computeIfAbsent(key, missing -> {
                CompletableFuture<T> part = new CompletableFuture<>();
                readers.execute(() -> {
                    try {
                        part.complete(reader.read(key.mediaId(), key.index() * secondsPerPart));
                    } catch (IOException | RuntimeException e) {
                        log.warn("The lights can't follow media {}: {}", key.mediaId(), e.getMessage());
                        // Perhaps its drive was still waking up
                        readers.schedule(() -> forget(key), RETRY_SECONDS, TimeUnit.SECONDS);
                    }
                });
                return part;
            });
        }

        private synchronized void forget(Key key) {
            parts.remove(key);
        }
    }
}
