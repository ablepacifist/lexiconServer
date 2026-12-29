package lexicon.object;

/** A change to make to a light. Null fields are left as the light has them. */
public record LightCommand(Boolean on, Integer brightness, Integer hue, Integer saturation,
                           Integer colorTemperatureKelvin, Double transitionSeconds) {

    public LightCommand {
        requireRange("Brightness", brightness, 1, 100);
        requireRange("Hue", hue, 0, 360);
        requireRange("Saturation", saturation, 0, 100);
        requireRange("Color temperature", colorTemperatureKelvin, 2000, 6500);
        requireRange("Transition", transitionSeconds, 0, 60);
        if ((hue == null) != (saturation == null)) {
            throw new IllegalArgumentException("Send hue and saturation together.");
        }
        if (hue != null && colorTemperatureKelvin != null) {
            throw new IllegalArgumentException("Choose a color or a color temperature, not both.");
        }
        if (on == null && brightness == null && hue == null && colorTemperatureKelvin == null) {
            throw new IllegalArgumentException("Nothing to change.");
        }
    }

    private static void requireRange(String label, Number value, int minimum, int maximum) {
        if (value != null && !(value.doubleValue() >= minimum && value.doubleValue() <= maximum)) {
            throw new IllegalArgumentException(label + " must be from " + minimum + " to " + maximum + ".");
        }
    }
}
