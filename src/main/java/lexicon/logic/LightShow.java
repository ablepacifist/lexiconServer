package lexicon.logic;

import lexicon.object.LightColor;
import lexicon.object.LightShowSettings;
import lexicon.object.SoundTimeline;
import lexicon.service.GameLightFeed;
import lexicon.service.MediaLightReader;
import lexicon.service.SyncSource;

import java.util.List;

/** Decides what every light shows at any moment. Its settings may change while it runs. */
abstract class LightShow {

    /** Bulbs take about this long to receive and act on a command. */
    private static final int REACTION_MILLIS = 150;
    private static final int QUICK_FRAME_MILLIS = 200;
    private static final double QUICK_TRANSITION_SECONDS = 0.1;
    /** How bright the lights stay while there is nothing to follow, or between beats. */
    private static final double RESTING_BRIGHTNESS = 0.3;
    private static final double LOWEST_BRIGHTNESS = 0.08;
    private static final double LOWEST_COLOR_BRIGHTNESS = 0.04;

    volatile LightShowSettings settings;

    LightShow(LightShowSettings settings) {
        this.settings = settings;
    }

    /** The color for the light at {@code index}, before the show's own brightness is applied. */
    abstract LightColor colorFor(int index, boolean supportsColor, long nowMillis);

    int frameMillis() {
        return QUICK_FRAME_MILLIS;
    }

    double transitionSeconds() {
        return QUICK_TRANSITION_SECONDS;
    }

    private static LightColor withoutColor(double brightnessShare) {
        return new LightColor(0, 0, 100).dimmedTo(brightnessShare);
    }

    /** Fades through the colors, each light one color ahead of the previous one, so the colors travel. */
    static final class Scene extends LightShow {
        private final List<LightColor> colors;
        private double colorsPassed;
        private long lastMillis;

        Scene(LightShowSettings settings, List<LightColor> colors) {
            super(settings);
            this.colors = colors;
        }

        @Override
        LightColor colorFor(int index, boolean supportsColor, long nowMillis) {
            if (lastMillis != 0) {
                colorsPassed += (nowMillis - lastMillis) / 1000.0 / settings.secondsPerColor();
            }
            lastMillis = nowMillis;
            int passed = (int) Math.floor(colorsPassed);
            LightColor color = colors.get((passed + index) % colors.size())
                    .towards(colors.get((passed + index + 1) % colors.size()), colorsPassed - passed);
            return supportsColor ? color : withoutColor(color.perceivedBrightness() / 100.0);
        }

        @Override
        int frameMillis() {
            return 500;
        }

        @Override
        double transitionSeconds() {
            return 0.5;
        }
    }

    /**
     * Follows a song or video: brightness pulses with the sound, while the color drifts on a little with every
     * beat. While a video plays, the colors come from its picture instead.
     */
    static final class Playback extends LightShow {
        /** Slow enough that the pulses stand out and not the change of color. */
        private static final int BEATS_PER_COLOR = 8;

        private final List<LightColor> colors;
        private final SyncSource source;
        private final MediaLightReader reader;

        Playback(LightShowSettings settings, List<LightColor> colors, SyncSource source, MediaLightReader reader) {
            super(settings);
            this.colors = colors;
            this.source = source;
            this.reader = reader;
        }

        @Override
        LightColor colorFor(int index, boolean supportsColor, long nowMillis) {
            var playback = source.playbackOf(settings.deviceId(), nowMillis);
            LightColor resting = supportsColor
                    ? colors.get(index % colors.size()).dimmedTo(RESTING_BRIGHTNESS) : withoutColor(RESTING_BRIGHTNESS);
            if (playback == null) {
                return resting;
            }
            long position = Math.max(0, playback.positionMillis(nowMillis) + REACTION_MILLIS + settings.timingMillis());
            MediaLightReader.Sound sound = reader.soundAt(playback.mediaId(), position);
            if (sound == null || sound.timeline().isOverAt(sound.millisIntoTimeline())) {
                return resting;
            }
            // Every other light follows the higher notes, so the lights don't all do the same
            SoundTimeline timeline = sound.timeline();
            float level = SoundTimeline.peak(index % 2 == 0 ? timeline.bass() : timeline.upper(),
                    sound.millisIntoTimeline(), sound.millisIntoTimeline() + QUICK_FRAME_MILLIS);
            if (!supportsColor) {
                return withoutColor(LOWEST_BRIGHTNESS + (1 - LOWEST_BRIGHTNESS) * level * level);
            }
            LightColor[] picture = reader.pictureAt(playback.mediaId(), position);
            if (picture != null) {
                return picture[index % 2].dimmedTo(0.3 + 0.7 * level);
            }
            int beats = timeline.beatsUntil(sound.millisIntoTimeline());
            int passed = beats / BEATS_PER_COLOR + index;
            // Half the light still looks almost full. The white bulbs make up for that themselves; color ones don't
            return colors.get(passed % colors.size())
                    .towards(colors.get((passed + 1) % colors.size()), beats % BEATS_PER_COLOR / (double) BEATS_PER_COLOR)
                    .dimmedTo(LOWEST_COLOR_BRIGHTNESS + (1 - LOWEST_COLOR_BRIGHTNESS) * level * level * level);
        }
    }

    /** Follows a game: the colors of the screen, brighter when it gets loud. */
    static final class Game extends LightShow {
        private final GameLightFeed feed;

        Game(LightShowSettings settings, GameLightFeed feed) {
            super(settings);
            this.feed = feed;
        }

        @Override
        LightColor colorFor(int index, boolean supportsColor, long nowMillis) {
            GameLightFeed.Moment moment = feed.latest(settings.deviceId(), nowMillis);
            if (moment == null) {
                return withoutColor(RESTING_BRIGHTNESS);
            }
            LightColor seen = moment.leftAndRight()[index % 2].dimmedTo(0.5 + 0.5 * moment.loudness());
            return supportsColor ? seen : withoutColor(seen.brightness() / 100.0);
        }
    }
}
