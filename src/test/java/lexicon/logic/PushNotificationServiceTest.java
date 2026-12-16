package lexicon.logic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import lexicon.data.HSQLPushSubscriptionDatabase;
import lexicon.object.PushSubscription;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/** Web Push from a saved subscription to a message the browser can read, on the in-memory test database. */
class PushNotificationServiceTest {

    private static final int USER_ID = 4711;
    private static final byte[] BROWSER_SECRET = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

    private HSQLPushSubscriptionDatabase subscriptionDatabase;
    private PushNotificationService pushService;
    private KeyPair browserKeys;
    private HttpServer pushServer;
    private volatile int pushServerStatus = 201;
    private volatile byte[] receivedBody;
    private volatile String receivedAuthorization;

    @BeforeEach
    void setUp() throws Exception {
        subscriptionDatabase = new HSQLPushSubscriptionDatabase();
        browserKeys = newKeys();
        KeyPair serverKeys = newKeys();
        pushService = new PushNotificationService();
        ReflectionTestUtils.setField(pushService, "pushDb", subscriptionDatabase);
        ReflectionTestUtils.setField(pushService, "vapidPublicKey", base64(point((ECPublicKey) serverKeys.getPublic())));
        ReflectionTestUtils.setField(pushService, "vapidPrivateKey", base64(fixed(((ECPrivateKey) serverKeys.getPrivate()).getS())));
        ReflectionTestUtils.setField(pushService, "vapidSubject", "mailto:test@example.com");
        pushService.init();

        pushServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        pushServer.createContext("/", exchange -> {
            receivedBody = exchange.getRequestBody().readAllBytes();
            receivedAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            exchange.sendResponseHeaders(pushServerStatus, -1);
            exchange.close();
        });
        pushServer.start();
    }

    @AfterEach
    void tearDown() {
        pushServer.stop(0);
        subscriptionDatabase.deleteByUserId(USER_ID);
        subscriptionDatabase.cleanup();
    }

    private PushSubscription subscription(String endpoint) {
        return new PushSubscription(USER_ID, endpoint, base64(point((ECPublicKey) browserKeys.getPublic())),
                base64(BROWSER_SECRET), "test browser");
    }

    private String pushServerUrl() {
        return "http://127.0.0.1:" + pushServer.getAddress().getPort() + "/push";
    }

    @Test
    void aSubscriptionIsStoredOnceAndCanBeRemoved() {
        subscriptionDatabase.saveSubscription(subscription("https://push.example.com/a"));
        subscriptionDatabase.saveSubscription(subscription("https://push.example.com/a"));
        subscriptionDatabase.saveSubscription(subscription("https://push.example.com/b"));
        assertEquals(2, subscriptionDatabase.getByUserId(USER_ID).size());

        pushService.unsubscribe("https://push.example.com/a");
        assertEquals("https://push.example.com/b", subscriptionDatabase.getByUserId(USER_ID).get(0).getEndpoint());
    }

    @Test
    void theBrowserCanReadTheMessage() throws Exception {
        subscriptionDatabase.saveSubscription(subscription(pushServerUrl()));
        String body = "Line one\nLine \"two\" \\ ü";

        assertEquals(1, pushService.sendToUser(USER_ID, pushService.buildPayload("Hello", body, "/voice", null)));

        assertTrue(receivedAuthorization.startsWith("vapid t="));
        JsonNode message = new ObjectMapper().readTree(decryptLikeABrowser(receivedBody));
        assertEquals("Hello", message.get("title").asText());
        assertEquals(body, message.get("body").asText());
        assertEquals("/voice", message.get("url").asText());
    }

    @Test
    void aSubscriptionTheBrowserDroppedIsForgotten() {
        subscriptionDatabase.saveSubscription(subscription(pushServerUrl()));
        pushServerStatus = 410;
        assertEquals(0, pushService.sendToUser(USER_ID, "{}"));
        assertTrue(subscriptionDatabase.getByUserId(USER_ID).isEmpty());
    }

    @Test
    void theServerCannotBeSentToItsOwnNetwork() {
        for (String endpoint : new String[]{"https://127.0.0.1/x", "https://192.168.1.1/x", "http://8.8.8.8/x", "file:///x"}) {
            assertThrows(IllegalArgumentException.class, () -> pushService.subscribe(subscription(endpoint)), endpoint);
        }
        assertTrue(subscriptionDatabase.getByUserId(USER_ID).isEmpty());

        pushService.subscribe(subscription("https://8.8.8.8/x"));
        assertEquals(1, subscriptionDatabase.getByUserId(USER_ID).size());
    }

    // ── the browser's side of RFC 8291, written independently of the service ──

    private byte[] decryptLikeABrowser(byte[] record) throws Exception {
        ByteBuffer buffer = ByteBuffer.wrap(record);
        byte[] salt = new byte[16];
        buffer.get(salt);
        buffer.getInt();
        byte[] senderPoint = new byte[buffer.get() & 0xff];
        buffer.get(senderPoint);
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);

        ECPublicKey browserPublicKey = (ECPublicKey) browserKeys.getPublic();
        ECPoint sender = new ECPoint(new BigInteger(1, Arrays.copyOfRange(senderPoint, 1, 33)),
                new BigInteger(1, Arrays.copyOfRange(senderPoint, 33, 65)));
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(browserKeys.getPrivate());
        agreement.doPhase(KeyFactory.getInstance("EC")
                .generatePublic(new ECPublicKeySpec(sender, browserPublicKey.getParams())), true);

        byte[] sharedKey = derive(BROWSER_SECRET, agreement.generateSecret(),
                concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), point(browserPublicKey), senderPoint), 32);
        byte[] contentKey = derive(salt, sharedKey, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = derive(salt, sharedKey, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(contentKey, "AES"), new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ciphertext);
        assertEquals(2, padded[padded.length - 1], "the last record ends with the delimiter 2");
        return Arrays.copyOf(padded, padded.length - 1);
    }

    private static byte[] derive(byte[] salt, byte[] key, byte[] info, int length) throws Exception {
        return Arrays.copyOf(hmac(hmac(salt, key), concat(info, new byte[]{1})), length);
    }

    private static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] concat(byte[]... parts) {
        ByteBuffer joined = ByteBuffer.allocate(Arrays.stream(parts).mapToInt(part -> part.length).sum());
        for (byte[] part : parts) {
            joined.put(part);
        }
        return joined.array();
    }

    private static KeyPair newKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static byte[] point(ECPublicKey key) {
        return concat(new byte[]{4}, fixed(key.getW().getAffineX()), fixed(key.getW().getAffineY()));
    }

    /** A coordinate as exactly 32 bytes. */
    private static byte[] fixed(BigInteger number) {
        byte[] bytes = number.toByteArray();
        byte[] result = new byte[32];
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, result, 32 - length, length);
        return result;
    }

    private static String base64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
