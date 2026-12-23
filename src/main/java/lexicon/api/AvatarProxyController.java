package lexicon.api;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.core.io.ByteArrayResource;

import java.util.HashMap;
import java.util.Map;

/**
 * Proxy controller that forwards avatar API requests to the Mumble Bridge
 * (bridge.base-url, i.e. PUBLIC_BRIDGE_URL - see application.properties).
 *
 * Endpoints:
 *   GET  /api/avatar/{username}  → bridge GET  /api/avatar/{username}
 *   POST /api/avatar/upload      → bridge POST /api/avatar/upload (multipart)
 *   POST /api/avatar/remove      → bridge POST /api/avatar/remove (JSON)
 */
@RestController
@RequestMapping("/api/avatar")
@CrossOrigin(origins = "*")
public class AvatarProxyController {

    private static final Logger log = LoggerFactory.getLogger(AvatarProxyController.class);

    @Value("${bridge.base-url}")
    private String bridgeBaseUrl;

    /**
     * Shared secret the bridge accepts from this server on the avatar upload/remove routes. By the time a request is
     * forwarded, the caller has been checked against the signed-in player, so the bridge is told to trust the name.
     */
    @Value("${lexicon.service-token:}")
    private String serviceToken;

    private final RestTemplate restTemplate;

    public AvatarProxyController() {
        this.restTemplate = new RestTemplate();
    }

    /** Headers for calls that change something on the bridge: the content type plus the shared service token. */
    private HttpHeaders bridgeHeaders(MediaType contentType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(contentType);
        if (serviceToken != null && !serviceToken.isBlank()) {
            headers.set("X-Service-Token", serviceToken);
        }
        return headers;
    }

    /**
     * Get avatar URL for a user
     * GET /api/avatar/{username} → proxy to bridge GET /api/avatar/{username}
     */
    @GetMapping("/{username}")
    public ResponseEntity<Map<String, Object>> getAvatar(@PathVariable String username) {
        try {
            String url = bridgeBaseUrl + "/api/avatar/" + username;
            ResponseEntity<Map> bridgeResponse = restTemplate.getForEntity(url, Map.class);

            Map<String, Object> response = new HashMap<>();
            if (bridgeResponse.getBody() != null) {
                response.putAll(bridgeResponse.getBody());
            }
            return ResponseEntity.status(bridgeResponse.getStatusCode()).body(response);

        } catch (HttpClientErrorException e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", "Bridge returned error: " + e.getStatusCode());
            return ResponseEntity.status(e.getStatusCode()).body(error);
        } catch (Exception e) {
            log.error("Avatar proxy GET error: {}", e.getMessage());
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", "Failed to reach avatar service: " + e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(error);
        }
    }

    /**
     * Upload avatar (multipart proxy)
     * POST /api/avatar/upload → proxy to bridge POST /api/avatar/upload
     *
     * Expected multipart fields: username (string), userId (int, optional), avatar (file)
     */
    @PostMapping("/upload")
    public ResponseEntity<Map<String, Object>> uploadAvatar(
            @RequestParam("username") String username,
            @RequestParam(value = "userId", required = false) Integer userId,
            @RequestParam("avatar") MultipartFile avatarFile) {
        if (LexiconPrincipal.impersonatesName(username)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "message", "You can only change your own avatar"));
        }
        try {
            String url = bridgeBaseUrl + "/api/avatar/upload";

            HttpHeaders headers = bridgeHeaders(MediaType.MULTIPART_FORM_DATA);

            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("username", username);
            if (userId != null) {
                body.add("userId", userId.toString());
            }

            // Wrap the file bytes in a ByteArrayResource that reports the original filename
            ByteArrayResource fileResource = new ByteArrayResource(avatarFile.getBytes()) {
                @Override
                public String getFilename() {
                    return avatarFile.getOriginalFilename();
                }
            };
            body.add("avatar", fileResource);

            HttpEntity<MultiValueMap<String, Object>> requestEntity = new HttpEntity<>(body, headers);
            ResponseEntity<Map> bridgeResponse = restTemplate.postForEntity(url, requestEntity, Map.class);

            Map<String, Object> response = new HashMap<>();
            if (bridgeResponse.getBody() != null) {
                response.putAll(bridgeResponse.getBody());
            }
            return ResponseEntity.status(bridgeResponse.getStatusCode()).body(response);

        } catch (HttpClientErrorException e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", "Bridge returned error: " + e.getStatusCode());
            return ResponseEntity.status(e.getStatusCode()).body(error);
        } catch (Exception e) {
            log.error("Avatar proxy upload error: {}", e.getMessage());
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", "Failed to upload avatar: " + e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(error);
        }
    }

    /**
     * Remove avatar (JSON proxy)
     * POST /api/avatar/remove → proxy to bridge POST /api/avatar/remove
     *
     * Expected JSON body: { "username": "...", "userId": 123 }
     */
    @PostMapping("/remove")
    public ResponseEntity<Map<String, Object>> removeAvatar(@RequestBody Map<String, Object> payload) {
        Object target = payload.get("username");
        if (target != null && LexiconPrincipal.impersonatesName(target.toString())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "message", "You can only change your own avatar"));
        }
        try {
            String url = bridgeBaseUrl + "/api/avatar/remove";

            HttpHeaders headers = bridgeHeaders(MediaType.APPLICATION_JSON);

            HttpEntity<Map<String, Object>> requestEntity = new HttpEntity<>(payload, headers);
            ResponseEntity<Map> bridgeResponse = restTemplate.postForEntity(url, requestEntity, Map.class);

            Map<String, Object> response = new HashMap<>();
            if (bridgeResponse.getBody() != null) {
                response.putAll(bridgeResponse.getBody());
            }
            return ResponseEntity.status(bridgeResponse.getStatusCode()).body(response);

        } catch (HttpClientErrorException e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", "Bridge returned error: " + e.getStatusCode());
            return ResponseEntity.status(e.getStatusCode()).body(error);
        } catch (Exception e) {
            log.error("Avatar proxy remove error: {}", e.getMessage());
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", "Failed to remove avatar: " + e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(error);
        }
    }

    /**
     * Proxy the actual avatar image file through the Lexicon backend.
     * This avoids cross-origin blocks in browsers like Brave that have aggressive shields.
     * GET /api/avatar/image/{path} → bridge GET /uploads/avatars/{path}
     */
    @GetMapping("/image/{*path}")
    public ResponseEntity<byte[]> proxyAvatarImage(@PathVariable String path) {
        try {
            String url = bridgeBaseUrl + "/uploads/avatars/" + path;
            ResponseEntity<byte[]> bridgeResponse = restTemplate.getForEntity(url, byte[].class);

            if (bridgeResponse.getStatusCode().is2xxSuccessful() && bridgeResponse.getBody() != null) {
                // Determine content type from the bridge response, fallback to jpeg
                MediaType contentType = bridgeResponse.getHeaders().getContentType();
                if (contentType == null) contentType = MediaType.IMAGE_JPEG;

                return ResponseEntity.ok()
                    .contentType(contentType)
                    .header("Cache-Control", "no-cache, must-revalidate")
                    .body(bridgeResponse.getBody());
            }
            return ResponseEntity.notFound().build();

        } catch (HttpClientErrorException e) {
            return ResponseEntity.status(e.getStatusCode()).build();
        } catch (Exception e) {
            log.error("Avatar image proxy error: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
    }
}
