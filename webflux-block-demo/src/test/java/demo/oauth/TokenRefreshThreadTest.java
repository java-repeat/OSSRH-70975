package demo.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Whether a blocking WebClient token refresh fails depends on the thread it runs on,
 * not on whether that thread is a "background" one. Reactor rejects block() on threads it
 * marks non-blocking: Netty event loops and Schedulers.parallel(), which is where
 * Mono.delay and Flux.interval run by default.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class TokenRefreshThreadTest {

    @Autowired TokenEndpoint server;
    @Autowired TokenClient client;
    @Autowired WebClient.Builder builder;
    @Autowired Environment env;

    @BeforeEach
    void reset() {
        server.reset();
        client.reset();
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met within 5s").isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    @Test
    void monoDelay_runsOnParallel_blockThrows_butTheRefreshTokenIsRotatedAnyway() throws Exception {
        AtomicReference<String> ranOn = new AtomicReference<>();

        assertThatThrownBy(() -> Mono.delay(Duration.ofMillis(10))
                .map(tick -> {
                    ranOn.set(Thread.currentThread().getName());
                    return client.refreshBlocking();
                })
                .block(Duration.ofSeconds(5)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("block()/blockFirst()/blockLast() are blocking")
                .hasMessageContaining("parallel-");
        assertThat(ranOn.get()).startsWith("parallel-");

        // block() subscribed before it checked the thread, so the request was still sent...
        await(() -> server.requests() == 1);
        // ...the server rotated the refresh token, and the response was thrown away.
        assertThat(server.isValid("rt-0")).isFalse();
        assertThat(server.isValid("rt-1")).isTrue();
        assertThat(client.current().refreshToken()).isEqualTo("rt-0");

        // Even a correctly offloaded retry now fails: the client only holds a revoked token.
        assertThatThrownBy(() -> client.refresh().block(Duration.ofSeconds(5)))
                .isInstanceOf(WebClientResponseException.BadRequest.class)
                .hasMessageContaining("400");
        assertThat(server.requests()).isEqualTo(2);
    }

    @Test
    void fluxInterval_firstFailureTerminatesTheRefresher() throws Exception {
        AtomicInteger ticks = new AtomicInteger();
        AtomicReference<Throwable> error = new AtomicReference<>();

        Disposable refresher = Flux.interval(Duration.ofMillis(100))
                .doOnNext(tick -> {
                    ticks.incrementAndGet();
                    client.refreshBlocking();
                })
                .subscribe(tick -> { }, error::set);
        try {
            await(() -> error.get() != null);
            Thread.sleep(500); // five more periods: nothing else happens
        } finally {
            refresher.dispose();
        }

        assertThat(error.get()).isInstanceOf(IllegalStateException.class);
        assertThat(ticks.get()).isEqualTo(1);           // the schedule is gone
        assertThat(server.requests()).isEqualTo(1);     // yet the one request went out
        assertThat(server.isValid("rt-0")).isFalse();
        assertThat(client.current().refreshToken()).isEqualTo("rt-0");
    }

    @Test
    void springTaskScheduler_likeAtScheduled_blockingIsFine() throws Exception {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler(); // what @Scheduled uses
        scheduler.setThreadNamePrefix("scheduling-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.initialize();
        List<String> threads = new CopyOnWriteArrayList<>();
        try {
            scheduler.scheduleAtFixedRate(() -> {
                threads.add(Thread.currentThread().getName());
                client.refreshBlocking();
            }, Duration.ofMillis(100));
            await(() -> server.requests() >= 3);
        } finally {
            scheduler.shutdown();
        }

        assertThat(threads).allMatch(t -> t.startsWith("scheduling-"));
        assertThat(client.current().refreshToken()).startsWith("rt-").isNotEqualTo("rt-0");
        assertThat(server.isValid(client.current().refreshToken())).isTrue();
    }

    @Test
    void monoDelay_publishOnBoundedElastic_blockingIsFine() {
        TokenClient.Tokens tokens = Mono.delay(Duration.ofMillis(10))
                .publishOn(Schedulers.boundedElastic())
                .map(tick -> client.refreshBlocking())
                .block(Duration.ofSeconds(5));

        assertThat(tokens.refreshToken()).isEqualTo("rt-1");
        assertThat(client.current().refreshToken()).isEqualTo("rt-1");
    }

    @Test
    void fluxInterval_reactiveRefresh_neverBlocks() throws Exception {
        Disposable refresher = Flux.interval(Duration.ofMillis(100))
                .concatMap(tick -> client.refresh())  // no block(), so parallel-N is fine
                .subscribe();
        try {
            await(() -> server.requests() >= 3);
        } finally {
            refresher.dispose();
        }

        assertThat(server.isValid(client.current().refreshToken())).isTrue();
    }

    @Test
    void refreshFromInsideAWebClientCallback_runsOnTheEventLoop_blockThrows() throws Exception {
        // e.g. an ExchangeFilterFunction that refreshes after a 401 with a blocking token client
        AtomicReference<String> ranOn = new AtomicReference<>();
        WebClient api = builder.clone().baseUrl("http://localhost:" + env.getProperty("local.server.port")).build();

        assertThatThrownBy(() -> api.get().uri("/downstream").retrieve().bodyToMono(String.class)
                .map(body -> {
                    ranOn.set(Thread.currentThread().getName());
                    return client.refreshBlocking();
                })
                .block(Duration.ofSeconds(5)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(ranOn.get()).containsPattern("(reactor|webflux)-http-");

        await(() -> server.requests() == 1);
        assertThat(server.isValid("rt-0")).isFalse();
        assertThat(client.current().refreshToken()).isEqualTo("rt-0");
    }
}
