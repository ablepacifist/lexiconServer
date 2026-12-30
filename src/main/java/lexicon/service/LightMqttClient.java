package lexicon.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import jakarta.annotation.PreDestroy;
import org.eclipse.paho.mqttv5.client.IMqttToken;
import org.eclipse.paho.mqttv5.client.MqttAsyncClient;
import org.eclipse.paho.mqttv5.client.MqttCallback;
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions;
import org.eclipse.paho.mqttv5.client.MqttDisconnectResponse;
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence;
import org.eclipse.paho.mqttv5.common.MqttException;
import org.eclipse.paho.mqttv5.common.MqttMessage;
import org.eclipse.paho.mqttv5.common.MqttSubscription;
import org.eclipse.paho.mqttv5.common.packet.MqttProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** The connection to the lights' MQTT broker. Keeps retrying, so the Pi may start or restart at any time. */
@Component
public class LightMqttClient {

    private static final Logger log = LoggerFactory.getLogger(LightMqttClient.class);
    private static final int RETRY_SECONDS = 15;

    private final String brokerUrl;
    private final String username;
    private final String password;
    private final ObjectMapper objectMapper;
    private final ScheduledExecutorService connector = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "lights-mqtt-connector");
        thread.setDaemon(true);
        return thread;
    });
    private volatile MqttAsyncClient client;
    private boolean failureLogged;

    public LightMqttClient(@Value("${lights.mqtt.url:}") String brokerUrl,
                           @Value("${lights.mqtt.username:}") String username,
                           @Value("${lights.mqtt.password:}") String password,
                           ObjectMapper objectMapper) {
        this.brokerUrl = brokerUrl;
        this.username = username;
        this.password = password;
        this.objectMapper = objectMapper;
    }

    /** Connects in the background. Does nothing when no broker is configured. */
    public void start(List<String> topics, BiConsumer<String, JsonNode> onMessage, Runnable onConnectionChange) {
        if (brokerUrl.isBlank()) {
            log.info("Lights are off: LIGHTS_MQTT_URL is not set");
            return;
        }
        connector.scheduleWithFixedDelay(() -> connectIfNeeded(topics, onMessage, onConnectionChange),
                0, RETRY_SECONDS, TimeUnit.SECONDS);
    }

    public boolean isConnected() {
        MqttAsyncClient current = client;
        return current != null && current.isConnected();
    }

    public void publish(String topic, Object payload) {
        publish(topic, payload, 1);
    }

    /** For a stream of small steps: one that gets lost isn't sent again, since the next one replaces it. */
    public void publishFrame(String topic, Object payload) {
        publish(topic, payload, 0);
    }

    private void publish(String topic, Object payload, int qualityOfService) {
        MqttAsyncClient current = client;
        if (current == null || !current.isConnected()) {
            throw new IllegalStateException("The light hub is not connected.");
        }
        try {
            current.publish(topic, objectMapper.writeValueAsBytes(payload), qualityOfService, false);
        } catch (MqttException | JsonProcessingException e) {
            throw new IllegalStateException("The light hub did not take the command.", e);
        }
    }

    private void connectIfNeeded(List<String> topics, BiConsumer<String, JsonNode> onMessage,
                                 Runnable onConnectionChange) {
        if (isConnected()) {
            return;
        }
        try {
            closeQuietly(client);
            MqttAsyncClient fresh = new MqttAsyncClient(brokerUrl, "lexicon-server-" + UUID.randomUUID(),
                    new MemoryPersistence());
            fresh.setCallback(new MessageCallback(onMessage, onConnectionChange));
            MqttConnectionOptions options = new MqttConnectionOptions();
            options.setUserName(username);
            options.setPassword(password.getBytes(StandardCharsets.UTF_8));
            options.setConnectionTimeout(8);
            options.setKeepAliveInterval(30);
            fresh.connect(options).waitForCompletion(10_000);
            client = fresh;
            fresh.subscribe(topics.stream().map(LightMqttClient::messagesFromOthers)
                    .toArray(MqttSubscription[]::new)).waitForCompletion(10_000);
            failureLogged = false;
            log.info("Connected to the light hub");
            onConnectionChange.run();
        } catch (Exception e) {
            // An exception that escaped would cancel the retries for good
            if (!failureLogged) {
                log.warn("Light hub not reachable, retrying every {} seconds: {}", RETRY_SECONDS, e.getMessage());
                failureLogged = true;
            }
        }
    }

    private static MqttSubscription messagesFromOthers(String topic) {
        MqttSubscription subscription = new MqttSubscription(topic, 1);
        subscription.setNoLocal(true);
        return subscription;
    }

    @PreDestroy
    public void stop() {
        connector.shutdownNow();
        closeQuietly(client);
    }

    private static void closeQuietly(MqttAsyncClient old) {
        if (old == null) {
            return;
        }
        try {
            if (old.isConnected()) {
                old.disconnectForcibly(500, 500, false);
            }
            old.close(true);
        } catch (MqttException e) {
            log.debug("Closing the old light hub connection: {}", e.getMessage());
        }
    }

    private JsonNode parse(byte[] payload) {
        try {
            return objectMapper.readTree(payload);
        } catch (java.io.IOException e) {
            return TextNode.valueOf(new String(payload, StandardCharsets.UTF_8)); // e.g. a bare online/offline
        }
    }

    private final class MessageCallback implements MqttCallback {
        private final BiConsumer<String, JsonNode> onMessage;
        private final Runnable onConnectionChange;

        private MessageCallback(BiConsumer<String, JsonNode> onMessage, Runnable onConnectionChange) {
            this.onMessage = onMessage;
            this.onConnectionChange = onConnectionChange;
        }

        @Override
        public void messageArrived(String topic, MqttMessage message) {
            try {
                onMessage.accept(topic, parse(message.getPayload()));
            } catch (RuntimeException e) {
                // Paho drops the connection when a callback throws
                log.warn("Could not handle a light message on {}: {}", topic, e.getMessage());
            }
        }

        @Override
        public void disconnected(MqttDisconnectResponse response) {
            log.warn("Lost the light hub: {}", response.getReasonString());
            onConnectionChange.run();
        }

        @Override
        public void mqttErrorOccurred(MqttException exception) {
            log.debug("Light hub error: {}", exception.getMessage());
        }

        @Override
        public void deliveryComplete(IMqttToken token) {
        }

        @Override
        public void connectComplete(boolean reconnect, String serverUri) {
        }

        @Override
        public void authPacketArrived(int reasonCode, MqttProperties properties) {
        }
    }
}
