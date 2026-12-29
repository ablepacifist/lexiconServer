package lexicon.object;

/**
 * One bulb as Lexicon remembers it.
 *
 * @param type    which {@link lexicon.service.LightDriver} speaks to it
 * @param address the driver's own lasting name for it (a Zigbee address, or the bridge's light id)
 */
public record LightDevice(int id, String type, String address, String name, String groupName,
                          boolean supportsColor, boolean supportsColorTemperature) {
}
