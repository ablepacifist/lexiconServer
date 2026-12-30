package lexicon.object;

/**
 * Something the lights can sync to.
 *
 * @param mode      how to follow it: {@link LightShowMode#PLAYBACK} or {@link LightShowMode#GAME}
 * @param available false while it can't be chosen, such as a gaming PC that isn't connected
 * @param playing   the title of what it plays, or null
 */
public record SyncDevice(String id, String name, LightShowMode mode, boolean available, String playing) {
}
