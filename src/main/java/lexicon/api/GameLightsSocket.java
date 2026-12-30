package lexicon.api;

import lexicon.service.GameLightFeed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;

/**
 * The gaming PC's open connection. One request per moment would use up the household's rate limit in seconds.
 * {@link LexiconSecurityConfig} lets only the game lights token in.
 */
@Configuration
@EnableWebSocket
public class GameLightsSocket extends BinaryWebSocketHandler implements WebSocketConfigurer {

    static final String PATH = "/api/lights/game";

    private static final Logger log = LoggerFactory.getLogger(GameLightsSocket.class);
    private static final int SEND_TIMEOUT_MILLIS = 5_000;
    private static final int SEND_BUFFER_BYTES = 4_096;

    private final GameLightFeed feed;

    public GameLightsSocket(GameLightFeed feed) {
        this.feed = feed;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, PATH);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        log.info("The gaming PC connected to the lights");
        WebSocketSession sender = new ConcurrentWebSocketSessionDecorator(
                session, SEND_TIMEOUT_MILLIS, SEND_BUFFER_BYTES);
        feed.connect(session.getId(), text -> {
            try {
                sender.sendMessage(new TextMessage(text));
            } catch (IOException | IllegalStateException e) {
                log.debug("Could not reach the gaming PC: {}", e.getMessage()); // it closes, and connects again
            }
        });
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) throws IOException {
        byte[] bytes = new byte[message.getPayloadLength()];
        message.getPayload().get(bytes);
        try {
            feed.receive(bytes, System.currentTimeMillis());
        } catch (IllegalArgumentException e) {
            session.close(CloseStatus.BAD_DATA.withReason(e.getMessage()));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        log.info("The gaming PC disconnected from the lights");
        feed.disconnect(session.getId());
    }
}
