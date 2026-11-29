package demo.oauth;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;

import reactor.core.publisher.Mono;

/**
 * A minimal OAuth 2.0 token endpoint with refresh-token rotation (RFC 9700 §4.14.2):
 * every refresh token works once. Using it issues a new refresh token and revokes the old one,
 * so a client that loses the response can no longer refresh.
 */
@RestController
public class TokenEndpoint {

    public static final String INITIAL_REFRESH_TOKEN = "rt-0";

    private final Set<String> validRefreshTokens = ConcurrentHashMap.newKeySet();
    private final AtomicInteger issued = new AtomicInteger();
    private final AtomicInteger requests = new AtomicInteger();

    public TokenEndpoint() {
        reset();
    }

    public void reset() {
        validRefreshTokens.clear();
        validRefreshTokens.add(INITIAL_REFRESH_TOKEN);
        issued.set(0);
        requests.set(0);
    }

    /** How many refresh requests reached this endpoint, successful or not. */
    public int requests() {
        return requests.get();
    }

    public boolean isValid(String refreshToken) {
        return validRefreshTokens.contains(refreshToken);
    }

    @PostMapping(value = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    Mono<ResponseEntity<Map<String, Object>>> token(ServerWebExchange exchange) {
        return exchange.getFormData().map(form -> {
            requests.incrementAndGet();
            String presented = form.getFirst("refresh_token");
            if (!"refresh_token".equals(form.getFirst("grant_type"))
                    || presented == null || !validRefreshTokens.remove(presented)) {
                System.out.println(">>> [token] rejected " + presented + " (invalid_grant)");
                return ResponseEntity.badRequest().body(Map.<String, Object>of("error", "invalid_grant"));
            }
            int n = issued.incrementAndGet();
            String next = "rt-" + n;
            validRefreshTokens.add(next);
            System.out.println(">>> [token] " + presented + " -> " + next + " (" + presented + " revoked)");
            return ResponseEntity.ok(Map.<String, Object>of(
                    "access_token", "at-" + n,
                    "token_type", "Bearer",
                    "expires_in", 300,
                    "refresh_token", next));
        });
    }
}
