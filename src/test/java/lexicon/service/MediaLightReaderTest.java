package lexicon.service;

import lexicon.data.IMediaDatabase;
import lexicon.object.LightColor;
import lexicon.object.MediaFile;
import lexicon.object.MediaType;
import lexicon.object.SoundTimeline;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Reads a real video that ffmpeg makes for the test: a red picture that turns blue after 2 seconds, with a tone. */
class MediaLightReaderTest {

    @TempDir
    Path folder;

    private MediaLightReader reader;

    @BeforeEach
    void setUp() throws Exception {
        assumeTrue(new VideoTranscodingService().isFFmpegAvailable(), "ffmpeg is not installed");
        assertEquals(0, new ProcessBuilder("ffmpeg", "-v", "error",
                "-f", "lavfi", "-i", "color=red:s=320x180:d=2", "-f", "lavfi", "-i", "color=blue:s=320x180:d=2",
                "-f", "lavfi", "-i", "sine=80:d=4", "-filter_complex", "[0][1]concat=n=2:v=1[v]",
                "-map", "[v]", "-map", "2", folder.resolve("clip.mp4").toString()).inheritIO().start().waitFor());
        IMediaDatabase database = mock(IMediaDatabase.class);
        addMedia(database, 1, "clip.mp4", MediaType.VIDEO);
        addMedia(database, 2, "clip.mp4", MediaType.MUSIC);
        addMedia(database, 3, "gone.mp3", MediaType.MUSIC);
        OptimizedFileStorageService storage = mock(OptimizedFileStorageService.class);
        when(storage.resolveStoredPath(anyString())).thenAnswer(call -> folder.resolve(call.<String>getArgument(0)));
        reader = new MediaLightReader(database, storage);
    }

    private static void addMedia(IMediaDatabase database, int id, String file, MediaType type) {
        MediaFile media = new MediaFile();
        media.setId(id);
        media.setFilePath(file);
        media.setMediaType(type);
        when(database.getMediaFile(id)).thenReturn(media);
    }

    @AfterEach
    void tearDown() {
        if (reader != null) {
            reader.stop();
        }
    }

    private static <T> T waitFor(Supplier<T> lookup) throws InterruptedException {
        for (int attempt = 0; attempt < 200; attempt++) {
            T found = lookup.get();
            if (found != null) {
                return found;
            }
            Thread.sleep(50);
        }
        return fail("Nothing was read within 10 seconds");
    }

    @Test
    void readsTheSoundAndThePictureInTheBackground() throws Exception {
        assertNull(reader.soundAt(1, 1_000));
        MediaLightReader.Sound sound = waitFor(() -> reader.soundAt(1, 1_000));
        assertEquals(1_000, sound.millisIntoTimeline());
        assertTrue(SoundTimeline.peak(sound.timeline().bass(), 1_000, 1_200) > 0.9);

        LightColor[] early = waitFor(() -> reader.pictureAt(1, 1_000));
        assertTrue(early[0].hue() < 10 || early[0].hue() > 350, early[0].toString());
        assertEquals(240, reader.pictureAt(1, 3_000)[1].hue(), 5);
    }

    @Test
    void songsHaveNoPictureAndAMissingFileStaysQuiet() throws Exception {
        waitFor(() -> reader.soundAt(2, 0));
        assertNull(reader.pictureAt(2, 0));
        reader.soundAt(3, 0);
        Thread.sleep(500);
        assertNull(reader.soundAt(3, 0));
    }
}
