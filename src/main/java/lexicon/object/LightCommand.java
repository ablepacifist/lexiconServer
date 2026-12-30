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

    /** The command that brings a light back to a state it reported earlier. */
    public static LightCommand toReach(LightState state) {
        if (!Boolean.TRUE.equals(state.on())) {
            return new LightCommand(false, null, null, null, null, null);
        }
        boolean showsColor = state.hue() != null && state.saturation() != null;
        Integer kelvin = showsColor || state.colorTemperatureKelvin() == null
                ? null : Math.max(2000, Math.min(6500, state.colorTemperatureKelvin()));
        return new LightCommand(true, state.brightness() == null ? null : Math.max(1, state.brightness()),
                showsColor ? state.hue() : null, showsColor ? state.saturation() : null, kelvin, null);
    }

    private static void requireRange(String label, Number value, int minimum, int maximum) {
        if (value != null && !(value.doubleValue() >= minimum && value.doubleValue() <= maximum)) {
            throw new IllegalArgumentException(label + " must be from " + minimum + " to " + maximum + ".");
        }
    }
}
