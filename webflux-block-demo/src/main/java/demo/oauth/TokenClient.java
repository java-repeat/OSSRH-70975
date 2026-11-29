package demo.oauth;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;

import com.fasterxml.jackson.annotation.JsonProperty;

import reactor.core.publisher.Mono;

/**
 * Holds the current access and refresh token pair and refreshes it with {@link WebClient}.
 * The pair is shared state, the kind a background refresher keeps up to date.
 */
@Component
public class TokenClient {

    public record Tokens(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("refresh_token") String refreshToken) {
    }

    private final WebClient.Builder builder;
    private final Environment env;
    private final AtomicReference<Tokens> current = new AtomicReference<>();

    public TokenClient(WebClient.Builder builder, Environment env) {
        this.builder = builder;
        this.env = env;
        reset();
    }

    public void reset() {
        current.set(new Tokens(null, TokenEndpoint.INITIAL_REFRESH_TOKEN));
    }

    public Tokens current() {
        return current.get();
    }

    private Mono<Tokens> exchange(String refreshToken) {
        return builder.clone().baseUrl("http://localhost:" + env.getProperty("local.server.port")).build()
                .post().uri("/oauth/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData("grant_type", "refresh_token")
                        .with("refresh_token", refreshToken))
                .retrieve()
                .bodyToMono(Tokens.class);
    }

    /**
     * The usual imperative refresher: block, then store. On a thread Reactor marks non-blocking
     * (Netty event loop, {@code Schedulers.parallel()}), {@code block()} throws, but only after
     * it has subscribed. The request still goes out and the server rotates the refresh token,
     * yet the line that stores the response never runs.
     */
    public Tokens refreshBlocking() {
        System.out.println(">>> [client] blocking refresh on " + Thread.currentThread().getName());
        Tokens fresh = exchange(current.get().refreshToken()).block(Duration.ofSeconds(3));
        current.set(fresh);
        return fresh;
    }

    /** Reactive refresher: safe on any thread, because nothing blocks. */
    public Mono<Tokens> refresh() {
        return Mono.defer(() -> exchange(current.get().refreshToken())).doOnNext(current::set);
    }
}
