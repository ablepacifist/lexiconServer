package lexicon.object;

/**
 * How a show looks. When it starts, a null brightness, speed or timing means the usual one.
 *
 * @param sceneId         the moving scene to show, or whose colors music uses; null for the full rainbow
 * @param deviceId        the {@link SyncDevice} to follow; null for a moving scene
 * @param groupName       the lights that take part
 * @param brightness      the brightest the lights get, 1 to 100
 * @param secondsPerColor how long a moving scene takes from one color to the next
 * @param timingMillis    how much earlier (positive) or later (negative) the lights react to sound
 */
public record LightShowSettings(LightShowMode mode, Integer sceneId, String deviceId, String groupName,
                                Integer brightness, Double secondsPerColor, Integer timingMillis) {

    public LightShowSettings {
        if (mode == null || groupName == null || groupName.isBlank()) {
            throw new IllegalArgumentException("Choose what the lights follow, and which lights.");
        }
        if (mode != LightShowMode.SCENE && deviceId == null) {
            throw new IllegalArgumentException("Choose a device to sync to.");
        }
        if (brightness != null && (brightness < 1 || brightness > 100)) {
            throw new IllegalArgumentException("Brightness must be from 1 to 100.");
        }
        if (secondsPerColor != null && !(secondsPerColor >= 1 && secondsPerColor <= 600)) {
            throw new IllegalArgumentException("Seconds per color must be from 1 to 600.");
        }
        if (timingMillis != null && (timingMillis < -2000 || timingMillis > 2000)) {
            throw new IllegalArgumentException("Timing must be within 2 seconds.");
        }
    }

    public LightShowSettings withDefaults(int usualBrightness, double usualSecondsPerColor, int usualTimingMillis) {
        return new LightShowSettings(mode, sceneId, deviceId, groupName,
                brightness == null ? usualBrightness : brightness,
                secondsPerColor == null ? usualSecondsPerColor : secondsPerColor,
                timingMillis == null ? usualTimingMillis : timingMillis);
    }
}
