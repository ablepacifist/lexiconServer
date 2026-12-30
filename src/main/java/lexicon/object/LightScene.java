package lexicon.object;

import java.util.List;
import java.util.Map;

/**
 * A saved look. A moving scene has {@code colors} that the lights travel through; a still one has
 * {@code savedLights}, what each light (by id) showed when it was saved. The other of the two is null.
 */
public record LightScene(int id, String name, List<LightColor> colors, Double secondsPerColor,
                         Map<Integer, LightState> savedLights) {

    public static LightScene moving(int id, String name, double secondsPerColor, List<LightColor> colors) {
        return new LightScene(id, name, colors, secondsPerColor, null);
    }

    public static LightScene still(int id, String name, Map<Integer, LightState> savedLights) {
        return new LightScene(id, name, null, null, savedLights);
    }
}
