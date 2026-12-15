package lexicon.object;

/**
 * What was recorded. The type decides the default title, which vocabulary the speech recogniser gets, and (in Lexi)
 * which summary is written. Adding a kind of recording starts with one line here.
 */
public enum RecordingType {
    DND_SESSION("D&D session");

    private final String displayName;

    RecordingType(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }
}
