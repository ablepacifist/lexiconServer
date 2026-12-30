package lexicon.service;

import lexicon.object.LightColor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * What the gaming PC sees and hears. Its helper program stays connected and only looks at the screen after it was
 * told {@value #START}, so nothing is captured while the lights aren't following a game.
 */
@Service
public class GameLightFeed {

    static final String START = "start";
    static final String STOP = "stop";
    private static final long FRESH_MILLIS = 3_000;

    /** @param loudness 0 to 1 */
    public record Moment(LightColor[] leftAndRight, double loudness, long receivedAtMillis) {
    }

    private final Map<Object, Consumer<String>> connections = new ConcurrentHashMap<>();
    private volatile Runnable onConnectionChange = () -> { };
    private volatile boolean wanted;
    private volatile Moment latest;

    public void onConnectionChange(Runnable listener) {
        onConnectionChange = listener;
    }

    public void connect(Object connection, Consumer<String> sendToPc) {
        connections.put(connection, sendToPc);
        sendToPc.accept(wanted ? START : STOP);
        onConnectionChange.run();
    }

    public void disconnect(Object connection) {
        connections.remove(connection);
        onConnectionChange.run();
    }

    public boolean isConnected() {
        return !connections.isEmpty();
    }

    public void setWanted(boolean nowWanted) {
        if (wanted != nowWanted) {
            wanted = nowWanted;
            connections.values().forEach(send -> send.accept(nowWanted ? START : STOP));
        }
    }

    /** One byte of loudness, then the screen shrunk to {@link PictureColors#WIDTH} by {@link PictureColors#HEIGHT}. */
    public void receive(byte[] message, long nowMillis) {
        if (message.length != 1 + PictureColors.BYTES) {
            throw new IllegalArgumentException("Expected " + (1 + PictureColors.BYTES) + " bytes.");
        }
        latest = new Moment(PictureColors.leftAndRight(message, 1), (message[0] & 0xff) / 255.0, nowMillis);
    }

    /** The newest moment, or null when nothing has arrived for a few seconds. */
    public Moment latest(long nowMillis) {
        Moment moment = latest;
        return moment == null || nowMillis - moment.receivedAtMillis() > FRESH_MILLIS ? null : moment;
    }
}
