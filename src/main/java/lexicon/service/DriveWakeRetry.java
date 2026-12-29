package lexicon.service;

import java.io.IOException;
import java.io.InterruptedIOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a write on a media drive, and runs it once more after a pause if it fails.
 *
 * The 20 TB drive is a USB disk that spins down after a couple of idle minutes and takes
 * about 12 to 13 seconds to spin back up. Windows reaches it over the \\wsl.localhost 9P
 * share, which cancels a request after about 10 seconds, so the first write after a quiet
 * spell fails with "The I/O operation has been aborted because of either a thread exit or
 * an application request". That failed write wakes the disk, so the second try works.
 */
public class DriveWakeRetry {

    private static final Logger log = LoggerFactory.getLogger(DriveWakeRetry.class);

    /** One write and one retry. */
    static final int ATTEMPTS = 2;

    /** How long a drive that just failed a write is left to finish spinning up. */
    public static final long DEFAULT_PAUSE_MS = 5_000;

    /** A piece of work on a drive that may throw an IOException. */
    @FunctionalInterface
    public interface IoAction<T> {
        T run() throws IOException;
    }

    private final long pauseMs;

    public DriveWakeRetry(long pauseMs) {
        this.pauseMs = pauseMs;
    }

    /**
     * Runs the action; if it throws an IOException, waits and runs it again. The second
     * failure is thrown. The action must leave nothing behind when it fails, because it runs
     * again from the start.
     *
     * @param what a few words for the log, such as "Saving song.mp3"
     */
    public <T> T run(String what, IoAction<T> action) throws IOException {
        for (int attempt = 1; ; attempt++) {
            try {
                return action.run();
            } catch (IOException e) {
                if (attempt >= ATTEMPTS) throw e;
                log.warn("{} failed ({}). The drive may have been asleep; trying again in {} s.",
                        what, e.getMessage(), pauseMs / 1000.0);
                pause();
            }
        }
    }

    private void pause() throws IOException {
        if (pauseMs <= 0) return;
        try {
            Thread.sleep(pauseMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting for the drive to wake up");
        }
    }
}
