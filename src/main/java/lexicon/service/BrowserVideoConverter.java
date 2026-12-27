package lexicon.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Makes an .mp4 that browsers and the app can play from a video in another container, such as
 * the .mkv files torrents often hold.
 *
 * Streams browsers already play are copied as they are, so an H.264 and AAC .mkv only changes
 * container and takes seconds. Anything else is converted: H.265 or 10-bit video becomes 8-bit
 * H.264 no wider than 1920, and Dolby or DTS sound becomes stereo AAC. One video stream and one
 * sound track are kept, English when the file has it; subtitles are left out.
 */
@Service
public class BrowserVideoConverter {

    private static final Logger log = LoggerFactory.getLogger(BrowserVideoConverter.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    /** Sound codecs every browser plays inside an .mp4. */
    private static final List<String> BROWSER_AUDIO_CODECS = List.of("aac", "mp3");

    private static final List<String> ENGLISH = List.of("eng", "en");

    private static final int MAX_WIDTH = 1920;

    /** The last lines ffmpeg printed are kept for the error message. */
    private static final int ERROR_LINES_KEPT = 5;

    private final Set<Process> running = ConcurrentHashMap.newKeySet();

    /** One stream of a video file, as ffprobe reports it. */
    public record MediaStream(int index, String type, String codec, String pixelFormat, String language,
                              boolean isDefault, boolean isCoverPicture) {
    }

    /** The ffmpeg arguments between the input and the output, and what they do. */
    public record ConversionPlan(List<String> arguments, boolean copiesVideo, boolean copiesAudio) {
    }

    /**
     * Writes the browser-ready copy of {@code source} to {@code target}. The work goes to a
     * partial file that is renamed only when ffmpeg succeeds, so {@code target} never exists half
     * written.
     *
     * @throws IOException when the file can't be read or ffmpeg fails, with ffmpeg's own last words
     */
    public void convert(Path source, Path target) throws IOException, InterruptedException {
        ConversionPlan plan = plan(probe(source));
        Files.createDirectories(target.getParent());
        Path partial = target.resolveSibling(target.getFileName() + ".partial");

        List<String> command = new ArrayList<>(List.of(
                "ffmpeg", "-nostdin", "-hide_banner", "-v", "error", "-y", "-i", source.toString()));
        command.addAll(plan.arguments());
        command.add(partial.toString());

        log.info("Converting {} for browsers (video {}, sound {})", source.getFileName(),
                plan.copiesVideo() ? "copied" : "converted", plan.copiesAudio() ? "copied" : "converted");
        long started = System.nanoTime();
        RunResult result = run(command);
        if (result.exitCode() != 0) {
            Files.deleteIfExists(partial);
            throw new IOException("ffmpeg could not convert " + source.getFileName() + ": "
                    + (result.lastLines().isBlank() ? "exit code " + result.exitCode() : result.lastLines()));
        }
        Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
        log.info("Converted {} in {} s", source.getFileName(), (System.nanoTime() - started) / 1_000_000_000L);
    }

    /** The streams in a video file, read with ffprobe. */
    public List<MediaStream> probe(Path file) throws IOException, InterruptedException {
        RunResult result = run(List.of("ffprobe", "-v", "error", "-show_streams", "-of", "json", file.toString()));
        if (result.exitCode() != 0) {
            throw new IOException("ffprobe could not read " + file.getFileName() + ": " + result.lastLines());
        }
        return parseStreams(result.output());
    }

    static List<MediaStream> parseStreams(String ffprobeJson) throws IOException {
        List<MediaStream> streams = new ArrayList<>();
        for (JsonNode node : JSON.readTree(ffprobeJson).path("streams")) {
            JsonNode disposition = node.path("disposition");
            streams.add(new MediaStream(
                    node.path("index").asInt(),
                    node.path("codec_type").asText(""),
                    node.path("codec_name").asText("").toLowerCase(Locale.ROOT),
                    node.path("pix_fmt").asText("").toLowerCase(Locale.ROOT),
                    node.path("tags").path("language").asText("").toLowerCase(Locale.ROOT),
                    disposition.path("default").asInt(0) == 1,
                    disposition.path("attached_pic").asInt(0) == 1));
        }
        return streams;
    }

    /**
     * What ffmpeg should do with these streams.
     *
     * @throws IOException when the file has no video at all
     */
    static ConversionPlan plan(List<MediaStream> streams) throws IOException {
        // A cover picture is stored as a video stream too; it is not the film.
        MediaStream video = streams.stream()
                .filter(stream -> stream.type().equals("video") && !stream.isCoverPicture())
                .findFirst()
                .orElseThrow(() -> new IOException("The file has no video"));
        Optional<MediaStream> audio = chooseSoundTrack(streams);

        List<String> arguments = new ArrayList<>(List.of("-map", "0:" + video.index()));
        audio.ifPresent(track -> arguments.addAll(List.of("-map", "0:" + track.index())));

        boolean copiesVideo = video.codec().equals("h264") && video.pixelFormat().equals("yuv420p");
        if (copiesVideo) {
            arguments.addAll(List.of("-c:v", "copy"));
        } else {
            arguments.addAll(List.of("-c:v", "libx264", "-preset", "veryfast", "-crf", "21",
                    "-pix_fmt", "yuv420p", "-vf", "scale='min(" + MAX_WIDTH + ",iw)':-2"));
        }

        boolean copiesAudio = audio.map(track -> BROWSER_AUDIO_CODECS.contains(track.codec())).orElse(false);
        if (audio.isEmpty()) {
            arguments.add("-an");
        } else if (copiesAudio) {
            arguments.addAll(List.of("-c:a", "copy"));
        } else {
            arguments.addAll(List.of("-c:a", "aac", "-ac", "2", "-b:a", "160k"));
        }

        arguments.addAll(List.of("-sn", "-dn", "-map_chapters", "-1", "-movflags", "+faststart", "-f", "mp4"));
        return new ConversionPlan(arguments, copiesVideo, copiesAudio);
    }

    /** English when the file has it, else the track marked default, else the first. */
    static Optional<MediaStream> chooseSoundTrack(List<MediaStream> streams) {
        List<MediaStream> tracks = streams.stream().filter(stream -> stream.type().equals("audio")).toList();
        return tracks.stream().filter(track -> ENGLISH.contains(track.language())).findFirst()
                .or(() -> tracks.stream().filter(MediaStream::isDefault).findFirst())
                .or(() -> tracks.stream().findFirst());
    }

    private record RunResult(int exitCode, String output, String lastLines) {
    }

    /**
     * Stops any ffmpeg still running when the server shuts down. On Windows a child process
     * outlives the server, and an orphan would go on writing a file the next start converts again.
     */
    @PreDestroy
    void stopRunningProcesses() {
        running.forEach(Process::destroyForcibly);
    }

    private RunResult run(List<String> command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        running.add(process);
        try {
            StringBuilder output = new StringBuilder();
            Deque<String> lastLines = new ArrayDeque<>();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                    lastLines.addLast(line);
                    if (lastLines.size() > ERROR_LINES_KEPT) {
                        lastLines.removeFirst();
                    }
                }
            }
            return new RunResult(process.waitFor(), output.toString(), String.join(" ", lastLines).trim());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            running.remove(process);
        }
    }
}
