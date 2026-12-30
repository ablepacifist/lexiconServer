package lexicon.service;

import lexicon.object.LightColor;
import lexicon.object.LightShowMode;
import lexicon.object.SyncDevice;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.Consumer;

/**
 * What the gaming PCs see and hear. Their helper program stays connected and only looks at the screen after it was
 * told {@value #START}, so nothing is captured while the lights aren't following that PC.
 */
@Service
@Order(3)
public class GameLightFeed implements SyncSource {

    /** The PC that connects without saying its name; offered even while it is off. */
    public static final String USUAL_PC = "Alison";

    static final String START = "start";
    static final String STOP = "stop";
    private static final long FRESH_MILLIS = 3_000;

    /** @param loudness 0 to 1 */
    public record Moment(LightColor[] leftAndRight, double loudness, long receivedAtMillis) {
    }

    private record Connection(String deviceId, Consumer<String> sendToPc) {
    }

    private final Map<Object, Connection> connections = new ConcurrentHashMap<>();
    private final Map<String, String> namesByDeviceId = new ConcurrentSkipListMap<>();
    private final Map<String, Moment> latestByDeviceId = new ConcurrentHashMap<>();
    private volatile Runnable onConnectionChange = () -> { };
    private volatile String wantedDeviceId;

    public GameLightFeed() {
        namesByDeviceId.put(deviceIdOf(USUAL_PC), USUAL_PC);
    }

    private static String deviceIdOf(String pcName) {
        return "game-" + pcName.toLowerCase(Locale.ROOT);
    }

    public void onConnectionChange(Runnable listener) {
        onConnectionChange = listener;
    }

    public void connect(Object connection, String pcName, Consumer<String> sendToPc) {
        String deviceId = deviceIdOf(pcName);
        namesByDeviceId.putIfAbsent(deviceId, pcName);
        connections.put(connection, new Connection(deviceId, sendToPc));
        sendToPc.accept(deviceId.equals(wantedDeviceId) ? START : STOP);
        onConnectionChange.run();
    }

    public void disconnect(Object connection) {
        connections.remove(connection);
        onConnectionChange.run();
    }

    @Override
    public List<SyncDevice> devices(long nowMillis) {
        return namesByDeviceId.entrySet().stream().map(pc -> new SyncDevice(pc.getKey(), pc.getValue(),
                LightShowMode.GAME, isConnected(pc.getKey()), null)).toList();
    }

    private boolean isConnected(String deviceId) {
        return connections.values().stream().anyMatch(connection -> connection.deviceId().equals(deviceId));
    }

    /** @param deviceId the PC the lights follow from now on, or null for none */
    public void setWanted(String deviceId) {
        String before = wantedDeviceId;
        if (!Objects.equals(before, deviceId)) {
            wantedDeviceId = deviceId;
            tell(before, STOP);
            tell(deviceId, START);
        }
    }

    private void tell(String deviceId, String message) {
        connections.values().stream().filter(connection -> connection.deviceId().equals(deviceId))
                .forEach(connection -> connection.sendToPc().accept(message));
    }

    /** One byte of loudness, then the screen shrunk to {@link PictureColors#WIDTH} by {@link PictureColors#HEIGHT}. */
    public void receive(Object connection, byte[] message, long nowMillis) {
        if (message.length != 1 + PictureColors.BYTES) {
            throw new IllegalArgumentException("Expected " + (1 + PictureColors.BYTES) + " bytes.");
        }
        Connection sender = connections.get(connection);
        if (sender != null) {
            latestByDeviceId.put(sender.deviceId(), new Moment(
                    PictureColors.leftAndRight(message, 1), (message[0] & 0xff) / 255.0, nowMillis));
        }
    }

    /** The newest moment, or null when nothing has arrived for a few seconds. */
    public Moment latest(String deviceId, long nowMillis) {
        Moment moment = latestByDeviceId.get(deviceId);
        return moment == null || nowMillis - moment.receivedAtMillis() > FRESH_MILLIS ? null : moment;
    }
}
