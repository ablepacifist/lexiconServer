package lexicon.service;

import lexicon.utils.UrlSafety;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

@Service
public class YtDlpService {

    private static final Logger log = LoggerFactory.getLogger(YtDlpService.class);

    @Value("${ytdlp.cookies.path:cookies.txt}")
    private String cookiesPath = "cookies.txt"; // Spring overrides this from ytdlp.cookies.path; keep a safe default for direct construction
    
    /** How long one download may run before it is stopped. Not final, so tests can shorten it. */
    Duration downloadTimeout = Duration.ofMinutes(5);

    /** How long to wait for yt-dlp's last output after it exits or is stopped. */
    private static final long OUTPUT_DRAIN_MILLIS = 10_000;

    public enum DownloadType {
        AUDIO_ONLY,
        VIDEO
    }
    
    public static class DownloadResult {
        private final boolean success;
        private final File file;
        private final String errorMessage;
        private final String title;
        private final String contentType;
        
        public DownloadResult(boolean success, File file, String title, String contentType, String errorMessage) {
            this.success = success;
            this.file = file;
            this.title = title;
            this.contentType = contentType;
            this.errorMessage = errorMessage;
        }
        
        public boolean isSuccess() { return success; }
        public File getFile() { return file; }
        public String getErrorMessage() { return errorMessage; }
        public String getTitle() { return title; }
        public String getContentType() { return contentType; }
    }
    
    /**
     * Download media from a URL using yt-dlp
     * @param url The URL to download from
     * @param downloadType Whether to download audio only or video+audio
     * @param outputDir The directory to save the downloaded file
     * @return DownloadResult containing success status, file, and any error messages
     */
    public DownloadResult downloadFromUrl(String url, DownloadType downloadType, String outputDir) {
        if (url == null || url.trim().isEmpty()) {
            return new DownloadResult(false, null, null, null, "URL cannot be empty");
        }
        
        // Only public http(s) URLs: not file://, not "--option" look-alikes, not this server's own network
        try {
            validateUrl(url);
        } catch (IllegalArgumentException e) {
            return new DownloadResult(false, null, null, null, e.getMessage());
        }
        
        // Check if yt-dlp is installed
        if (!isYtDlpInstalled()) {
            return new DownloadResult(false, null, null, null, "yt-dlp is not installed on this system");
        }
        
        File outputDirectory = new File(outputDir);
        if (!outputDirectory.exists()) {
            outputDirectory.mkdirs();
        }
        
        // Generate unique filename base
        String filenameBase = "download_" + System.currentTimeMillis();
        String outputTemplate = new File(outputDir, filenameBase + ".%(ext)s").getAbsolutePath();
        
        List<String> command = new ArrayList<>();
        command.add("yt-dlp");
        
        // Use cookies file for YouTube authentication (set YTDLP_COOKIES_PATH in .env)
        File cookiesFile = new File(cookiesPath);
        if (cookiesFile.exists()) {
            command.add("--cookies");
            command.add(cookiesFile.getAbsolutePath());
        } else {
            // Fall back to browser cookies if file not found
            command.add("--cookies-from-browser");
            command.add("firefox");
        }

        // Use Android + mweb player clients — bypass YouTube bot detection and PO token requirements
        command.add("--extractor-args");
        command.add("youtube:player_client=android,web");

        // Skip unavailable fragments (helps with live streams and problematic videos)
        command.add("--skip-unavailable-fragments");
        
        // Add user agent to help bypass restrictions
        command.add("--user-agent");
        command.add("Mozilla/5.0 (Linux; Android 11; Pixel 5) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
        
        // Add referer header for better compatibility
        command.add("--add-header");
        command.add("Referer:https://www.youtube.com/");
        
        // Add network retry options for remote connections
        command.add("--retries");
        command.add("10");
        command.add("--fragment-retries");
        command.add("10");
        command.add("--retry-sleep");
        command.add("3");
        
        // Ignore errors for unavailable formats and try alternatives
        command.add("--ignore-errors");
        
        // Set format based on download type with more robust format selection
        if (downloadType == DownloadType.AUDIO_ONLY) {
            // Extract audio - let yt-dlp choose the best available format automatically
            command.add("-x"); // Extract audio
            command.add("--audio-format");
            command.add("mp3");
            command.add("--audio-quality");
            command.add("0"); // Best quality
        } else {
            // For video, just use 'best' - yt-dlp will figure out the best available format
            command.add("-f");
            command.add("best");
        }
        
        // Additional options for better compatibility
        command.add("--no-playlist"); // Only download single video, not playlist
        command.add("--no-check-certificates"); // Skip certificate validation (helps with some sites)
        
        command.add("-o");
        command.add(outputTemplate);
        command.add("--print");
        command.add("after_move:filepath"); // Print final file path
        command.add("--"); // everything after this is a URL, never an option
        command.add(url);
        
        try {
            Process process = startProcess(command);

            // The output is read on its own thread so the timeout below starts now. Reading it
            // here first meant a hung yt-dlp, whose output never ends, was never timed out.
            StringBuffer output = new StringBuffer();
            Thread reader = new Thread(() -> readOutput(process, output), "yt-dlp-output");
            reader.setDaemon(true);
            reader.start();

            boolean finished = process.waitFor(downloadTimeout.toMillis(), TimeUnit.MILLISECONDS);

            if (!finished) {
                stop(process);
                reader.join(OUTPUT_DRAIN_MILLIS);
                deletePartialFiles(outputDirectory, filenameBase);
                log.error("yt-dlp timed out downloading {}", url);
                return new DownloadResult(false, null, null, null,
                        "That link took longer than " + downloadTimeout.toMinutes()
                                + " minutes to download, so it was stopped.");
            }
            // An ffmpeg child can hold the pipe open briefly after yt-dlp exits.
            reader.join(OUTPUT_DRAIN_MILLIS);

            int exitCode = process.exitValue();
            
            if (exitCode != 0) {
                String errorMsg = parseErrorMessage(output.toString());
                deletePartialFiles(outputDirectory, filenameBase);
                return new DownloadResult(false, null, null, null, "Download failed: " + errorMsg);
            }
            
            // Find the downloaded file
            File downloadedFile = findDownloadedFile(outputDirectory, filenameBase);
            
            if (downloadedFile == null || !downloadedFile.exists()) {
                return new DownloadResult(false, null, null, null, "Download completed but file not found");
            }
            
            // Get title from filename or use default
            String title = extractTitle(downloadedFile.getName(), filenameBase);
            
            // Determine content type
            String contentType = determineContentType(downloadedFile, downloadType);
            
            return new DownloadResult(true, downloadedFile, title, contentType, null);
            
        } catch (IOException e) {
            // The message goes to the user; the detail (paths, OS errors) stays in the log.
            log.error("yt-dlp could not run for {}: {}", url, e.toString());
            return new DownloadResult(false, null, null, null, "The server could not run the downloader.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new DownloadResult(false, null, null, null, "Download interrupted");
        } catch (Exception e) {
            log.error("yt-dlp download of {} failed", url, e);
            return new DownloadResult(false, null, null, null, "Something went wrong downloading that link.");
        }
    }
    
    /** Copies yt-dlp's output into {@code output}, also echoing it to the log. */
    private static void readOutput(Process process, StringBuffer output) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append("\n");
                log.debug("yt-dlp: {}", line);
            }
        } catch (IOException e) {
            // The stream closes under us when a timed-out yt-dlp is killed; nothing to report.
        }
    }

    /** Kills yt-dlp and whatever it started (ffmpeg for audio), so nothing keeps downloading. */
    private static void stop(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    /** Removes what a stopped download left behind (.part, .ytdl, half-converted files). */
    private static void deletePartialFiles(File directory, String filenameBase) {
        File[] leftovers = directory.listFiles((dir, name) -> name.startsWith(filenameBase));
        if (leftovers == null) return;
        for (File leftover : leftovers) {
            if (!leftover.delete()) {
                log.warn("Could not delete the partial download {}", leftover);
            }
        }
    }

    /** Seam for tests: the URL policy (public http(s) only). */
    void validateUrl(String url) {
        UrlSafety.requirePublicHttpUrl(url);
    }

    /** Seam for tests: starts yt-dlp with stderr merged into stdout. */
    Process startProcess(List<String> command) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        return pb.start();
    }

    /**
     * Check if yt-dlp is installed and accessible
     */
    boolean isYtDlpInstalled() {
        try {
            Process process = new ProcessBuilder("yt-dlp", "--version").start();
            process.waitFor(5, TimeUnit.SECONDS);
            return process.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }
    
    /**
     * Find the downloaded file in the output directory
     */
    private File findDownloadedFile(File directory, String filenameBase) {
        File[] files = directory.listFiles((dir, name) -> name.startsWith(filenameBase));
        if (files != null && files.length > 0) {
            // Return the most recently modified file
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            return files[0];
        }
        return null;
    }
    
    /**
     * Extract a clean title from the filename
     */
    private String extractTitle(String filename, String filenameBase) {
        // Remove the base filename pattern and extension
        String title = filename.replace(filenameBase + ".", "");
        int lastDot = title.lastIndexOf('.');
        if (lastDot > 0) {
            title = title.substring(0, lastDot);
        }
        return title.isEmpty() ? "Downloaded Media" : title;
    }
    
    /**
     * Determine content type based on file extension and download type
     */
    private String determineContentType(File file, DownloadType downloadType) {
        String filename = file.getName().toLowerCase();
        
        if (downloadType == DownloadType.AUDIO_ONLY) {
            if (filename.endsWith(".mp3")) return "audio/mpeg";
            if (filename.endsWith(".m4a")) return "audio/mp4";
            if (filename.endsWith(".opus")) return "audio/opus";
            if (filename.endsWith(".ogg")) return "audio/ogg";
            return "audio/mpeg"; // Default for audio
        } else {
            if (filename.endsWith(".mp4")) return "video/mp4";
            if (filename.endsWith(".mkv")) return "video/x-matroska";
            if (filename.endsWith(".webm")) return "video/webm";
            if (filename.endsWith(".avi")) return "video/x-msvideo";
            return "video/mp4"; // Default for video
        }
    }
    
    /**
     * Parse error message from yt-dlp output
     */
    private String parseErrorMessage(String output) {
        // Look for common error patterns
        String[] lines = output.split("\n");
        for (String line : lines) {
            if (line.contains("ERROR:")) {
                return line.substring(line.indexOf("ERROR:") + 6).trim();
            }
        }
        return "Unknown error occurred";
    }
}
