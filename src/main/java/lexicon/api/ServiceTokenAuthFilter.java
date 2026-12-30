package lexicon.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;

/**
 * Lets a trusted backend (the GTW Mumble bridge) call Lexicon without a player login by
 * sending {@code X-Service-Token: <secret>}. The secret comes from LEXICON_SERVICE_TOKEN;
 * when that is empty the filter is inert, so nothing changes until it is configured.
 *
 * Lexi on the Pi and the gaming PC use the same mechanism, each with its own header, token and principal, which
 * open only the recorder routes and the game lights route.
 *
 * A wrong token is simply ignored (the request stays anonymous) rather than rejected, so a
 * stale header can never lock out a request that is also carrying a valid player session.
 */
public class ServiceTokenAuthFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Service-Token";
    public static final String LEXI_HEADER = "X-Lexi-Token";
    public static final String GAME_LIGHTS_HEADER = "X-Game-Lights-Token";

    private final String header;
    private final Supplier<LexiconPrincipal> principal;
    private final byte[] expectedDigest;

    public ServiceTokenAuthFilter(String configuredToken) {
        this(HEADER, configuredToken, LexiconPrincipal::service);
    }

    public ServiceTokenAuthFilter(String header, String configuredToken, Supplier<LexiconPrincipal> principal) {
        this.header = header;
        this.principal = principal;
        this.expectedDigest = (configuredToken == null || configuredToken.isBlank())
                ? null
                : sha256(configuredToken.trim());
    }

    /** Spring runs a filter class once per request; without its own mark, the second token's filter would be skipped. */
    @Override
    protected String getAlreadyFilteredAttributeName() {
        return super.getAlreadyFilteredAttributeName() + "." + header;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (expectedDigest != null) {
            String presented = request.getHeader(header);
            // Compare fixed-length digests in constant time so the secret's length and content do not leak
            if (presented != null && MessageDigest.isEqual(expectedDigest, sha256(presented.trim()))) {
                SecurityContextHolder.getContext().setAuthentication(principal.get());
            }
        }
        chain.doFilter(request, response);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
