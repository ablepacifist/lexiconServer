package lexicon.object;

/** A color at a brightness: hue 0 to 360, saturation 0 to 100, brightness 1 to 100. */
public record LightColor(int hue, int saturation, int brightness) {

    public LightColor {
        requireRange("Hue", hue, 0, 360);
        requireRange("Saturation", saturation, 0, 100);
        requireRange("Brightness", brightness, 1, 100);
    }

    /** The color {@code share} (0 to 1) of the way from this one to the next, going the short way around the hues. */
    public LightColor towards(LightColor next, double share) {
        int hueDistance = Math.floorMod(next.hue - hue + 180, 360) - 180;
        return new LightColor((int) Math.floorMod(Math.round(hue + hueDistance * share), 360L),
                (int) Math.round(saturation + (next.saturation - saturation) * share),
                (int) Math.round(brightness + (next.brightness - brightness) * share));
    }

    public LightColor dimmedTo(double share) {
        return new LightColor(hue, saturation, withinPercent(brightness * share));
    }

    /** How bright this color looks. A white-only bulb shows this, so it moves along when only the hue changes. */
    public int perceivedBrightness() {
        double luminance = 0.2126 * channel(5) + 0.7152 * channel(3) + 0.0722 * channel(1);
        return withinPercent(brightness * Math.pow(luminance, 1 / 2.2));
    }

    /** Red, green or blue (offset 5, 3 or 1) of this color at full brightness, from 0 to 1. */
    private double channel(int offset) {
        double position = (offset + hue / 60.0) % 6;
        return 1 - saturation / 100.0 * Math.max(0, Math.min(1, Math.min(position, 4 - position)));
    }

    private static int withinPercent(double brightness) {
        return (int) Math.max(1, Math.min(100, Math.round(brightness)));
    }

    private static void requireRange(String label, int value, int minimum, int maximum) {
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException(label + " must be from " + minimum + " to " + maximum + ".");
        }
    }
}
