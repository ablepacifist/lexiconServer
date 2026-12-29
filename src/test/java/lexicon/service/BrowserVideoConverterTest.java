package lexicon.service;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * What ffmpeg is told to do with a video's streams. The stream layouts are the ones ffprobe
 * reported for real torrent files: a TV rip in H.264 and AAC, and a 4K web release in 10-bit
 * H.265 with Italian Dolby sound first and English second.
 */
class BrowserVideoConverterTest {

    private static BrowserVideoConverter.MediaStream video(int index, String codec, String pixelFormat) {
        return new BrowserVideoConverter.MediaStream(index, "video", codec, pixelFormat, "", true, false);
    }

    private static BrowserVideoConverter.MediaStream audio(int index, String codec, String language, boolean isDefault) {
        return new BrowserVideoConverter.MediaStream(index, "audio", codec, "", language, isDefault, false);
    }

    private static BrowserVideoConverter.MediaStream subtitles(int index, String language) {
        return new BrowserVideoConverter.MediaStream(index, "subtitle", "subrip", "", language, false, false);
    }

    @Test
    void anH264AndAacFileOnlyChangesContainer() throws IOException {
        BrowserVideoConverter.ConversionPlan plan = BrowserVideoConverter.plan(List.of(
                video(0, "h264", "yuv420p"), audio(1, "aac", "", true)));

        assertTrue(plan.copiesVideo());
        assertTrue(plan.copiesAudio());
        assertEquals(List.of("-map", "0:0", "-map", "0:1", "-c:v", "copy", "-c:a", "copy",
                "-sn", "-dn", "-map_chapters", "-1", "-movflags", "+faststart", "-f", "mp4"), plan.arguments());
    }

    @Test
    void tenBitH265WithDolbySoundIsConvertedAndTheEnglishTrackIsKept() throws IOException {
        BrowserVideoConverter.ConversionPlan plan = BrowserVideoConverter.plan(List.of(
                video(0, "hevc", "yuv420p10le"),
                audio(1, "eac3", "ita", true),
                audio(2, "eac3", "eng", false),
                subtitles(3, "ita"),
                subtitles(5, "eng")));

        assertFalse(plan.copiesVideo());
        assertFalse(plan.copiesAudio());
        String arguments = String.join(" ", plan.arguments());
        assertTrue(arguments.startsWith("-map 0:0 -map 0:2 "), arguments);
        assertTrue(arguments.contains("-c:v libx264"), arguments);
        assertTrue(arguments.contains("-pix_fmt yuv420p"), "browsers need 8-bit video: " + arguments);
        assertTrue(arguments.contains("scale='min(1920,iw)':-2"), arguments);
        assertTrue(arguments.contains("-c:a aac -ac 2"), arguments);
        assertTrue(arguments.contains("-sn"), "subtitles are left out: " + arguments);
    }

    @Test
    void tenBitH264IsConvertedToo() throws IOException {
        BrowserVideoConverter.ConversionPlan plan = BrowserVideoConverter.plan(List.of(
                video(0, "h264", "yuv420p10le"), audio(1, "aac", "eng", true)));

        assertFalse(plan.copiesVideo());
        assertTrue(plan.copiesAudio());
    }

    @Test
    void withoutEnglishTheDefaultTrackIsKeptThenTheFirst() {
        assertEquals(2, BrowserVideoConverter.chooseSoundTrack(List.of(
                audio(1, "ac3", "fre", false), audio(2, "ac3", "ger", true))).orElseThrow().index());
        assertEquals(1, BrowserVideoConverter.chooseSoundTrack(List.of(
                audio(1, "ac3", "", false), audio(2, "ac3", "", false))).orElseThrow().index());
    }

    @Test
    void aSilentVideoGetsNoSoundTrack() throws IOException {
        BrowserVideoConverter.ConversionPlan plan = BrowserVideoConverter.plan(List.of(video(0, "h264", "yuv420p")));

        assertTrue(plan.arguments().contains("-an"));
        assertFalse(plan.copiesAudio());
    }

    @Test
    void aCoverPictureIsNotMistakenForTheVideo() throws IOException {
        BrowserVideoConverter.MediaStream cover =
                new BrowserVideoConverter.MediaStream(0, "video", "mjpeg", "yuvj420p", "", false, true);
        BrowserVideoConverter.ConversionPlan plan = BrowserVideoConverter.plan(List.of(
                cover, video(1, "h264", "yuv420p"), audio(2, "aac", "", true)));

        assertEquals("0:1", plan.arguments().get(1));
    }

    @Test
    void aFileWithNoVideoIsRefused() {
        assertThrows(IOException.class, () -> BrowserVideoConverter.plan(List.of(audio(0, "aac", "", true))));
    }

    @Test
    void ffprobeOutputIsRead() throws IOException {
        String json = """
                {"streams": [
                  {"index": 0, "codec_name": "hevc", "codec_type": "video", "pix_fmt": "yuv420p10le",
                   "disposition": {"default": 1, "attached_pic": 0}},
                  {"index": 1, "codec_name": "eac3", "codec_type": "audio",
                   "disposition": {"default": 1}, "tags": {"language": "ita"}},
                  {"index": 2, "codec_name": "eac3", "codec_type": "audio",
                   "disposition": {"default": 0}, "tags": {"language": "ENG"}}
                ]}""";

        List<BrowserVideoConverter.MediaStream> streams = BrowserVideoConverter.parseStreams(json);

        assertEquals(3, streams.size());
        assertEquals("yuv420p10le", streams.get(0).pixelFormat());
        assertEquals("eng", streams.get(2).language());
        assertTrue(streams.get(1).isDefault());
        assertFalse(streams.get(2).isDefault());
    }
}
