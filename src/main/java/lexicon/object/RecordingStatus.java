package lexicon.object;

/** Where a recording is between the microphone and a readable summary. */
public enum RecordingStatus {
    /** The microphone is on. */
    RECORDING,
    /** Somebody asked for a break; the recording is still open. */
    PAUSED,
    /** Recording is over and the whole transcript is saved, but the summary is not written yet. */
    AWAITING_SUMMARY,
    /** The summary is written, and every signed-in player may read it. */
    SUMMARIZED
}
