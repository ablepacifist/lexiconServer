package lexicon.object;

import java.time.LocalDateTime;

/**
 * Something Lexi listened to from start to end, such as a D&amp;D session: when it ran, how far along it is, and the
 * summary once written. What was said is kept separately, as {@link TranscriptSegment}s.
 *
 * @param recorderKey  the recorder's own name for this recording, so starting it twice gives the same row
 * @param endedAt      null while it is still being recorded
 * @param summary      plain text with "## " headings; null until it is written
 * @param summaryError why the summary could not be written; null when nothing is wrong
 */
public record Recording(long id, RecordingType type, String recorderKey, String title, LocalDateTime startedAt,
                        LocalDateTime endedAt, RecordingStatus status, String summary, String summaryError) {
}
