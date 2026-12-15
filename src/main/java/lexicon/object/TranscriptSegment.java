package lexicon.object;

/** A short stretch of a recording as text. {@code sequenceNumber} puts the segments in order. */
public record TranscriptSegment(int sequenceNumber, int secondsFromStart, String text) {
}
