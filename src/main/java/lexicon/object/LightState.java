package lexicon.object;

/** What a light last reported. A null field means the light has not said. */
public record LightState(Boolean on, Integer brightness, Integer hue, Integer saturation,
                         Integer colorTemperatureKelvin) {
    public static final LightState UNKNOWN = new LightState(null, null, null, null, null);
}
