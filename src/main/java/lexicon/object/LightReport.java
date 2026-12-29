package lexicon.object;

/** Something a driver learned about one light. Null fields were not part of the message. */
public record LightReport(String address, String suggestedName, Boolean supportsColor,
                          Boolean supportsColorTemperature, Boolean reachable, LightState state) {

    public static LightReport reachability(String address, boolean reachable) {
        return new LightReport(address, null, null, null, reachable, null);
    }
}
