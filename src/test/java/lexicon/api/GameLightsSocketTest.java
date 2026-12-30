package lexicon.api;

import lexicon.service.GameLightFeed;
import lexicon.service.PictureColors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** A real connection to a real server, through the real security rules. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = {LexiconSecurityConfig.class, SecurityTestBeans.class, GameLightsSocket.class, GameLightFeed.class},
        properties = {"lights.game.token=game-secret-for-tests", "server.address=127.0.0.1"})
@EnableAutoConfiguration
class GameLightsSocketTest {

    @LocalServerPort
    private int port;
    @Autowired
    private GameLightFeed feed;

    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();

    private WebSocket connect(String token) {
        return HttpClient.newHttpClient().newWebSocketBuilder().header("X-Game-Lights-Token", token)
                .header("X-Game-Lights-Name", "Laptop")
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/api/lights/game"), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket socket, CharSequence text, boolean last) {
                        received.add(text.toString());
                        socket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
                        received.add("closed " + code);
                        return null;
                    }
                }).join();
    }

    private boolean isConnected(String name) {
        return feed.devices(0).stream().anyMatch(device -> device.name().equals(name) && device.available());
    }

    private String next() throws InterruptedException {
        return received.poll(5, TimeUnit.SECONDS);
    }

    @Test
    void theGamingPcIsToldWhenToSendAndItsMomentsArrive() throws Exception {
        assertThrows(CompletionException.class, () -> connect("wrong"));
        assertFalse(isConnected("Laptop"));

        WebSocket pc = connect("game-secret-for-tests");
        assertEquals("stop", next());
        assertTrue(isConnected("Laptop"));
        feed.setWanted("game-laptop");
        assertEquals("start", next());

        byte[] moment = new byte[1 + PictureColors.BYTES];
        moment[0] = (byte) 255;
        pc.sendBinary(ByteBuffer.wrap(moment), true).join();
        GameLightFeed.Moment latest = null;
        for (int attempt = 0; attempt < 100 && latest == null; attempt++) {
            Thread.sleep(20);
            latest = feed.latest("game-laptop", System.currentTimeMillis());
        }
        assertNotNull(latest);
        assertEquals(1, latest.loudness());

        pc.sendBinary(ByteBuffer.wrap(new byte[3]), true).join();
        assertEquals("closed 1007", next());
    }
}
