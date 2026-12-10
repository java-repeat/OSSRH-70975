package spike;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import reactor.core.publisher.Mono;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.ReactiveHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * Health indicators that do the work the goal names: a database call and a REST call.
 * The database call is an observation named {@code jdbc.query}, made on the calling
 * thread the way datasource-micrometer does; the REST calls go through Boot's
 * instrumented {@code RestClient.Builder} and {@code WebClient.Builder} to a local server.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty("spike.health-indicators")
class HealthIndicators {

	@Bean(destroyMethod = "close")
	Downstream downstream() throws IOException {
		return new Downstream();
	}

	/** Blocking: on the request thread (servlet), on boundedElastic (WebFlux). */
	@Bean
	HealthIndicator downstreamHealthIndicator(ObservationRegistry registry, RestClient.Builder builder,
			Downstream downstream) {
		RestClient client = builder.baseUrl(downstream.url()).build();
		return () -> {
			Observation.createNotStarted("jdbc.query", registry).observe(() -> {
			});
			client.get().uri("/ping").retrieve().toBodilessEntity();
			return Health.up().build();
		};
	}

	/** Hands its work to Boot's application task executor, as many custom indicators do. */
	@Bean
	@ConditionalOnProperty("spike.async-indicator")
	HealthIndicator asyncHealthIndicator(ObservationRegistry registry,
			@org.springframework.beans.factory.annotation.Qualifier("applicationTaskExecutor") org.springframework.core.task.AsyncTaskExecutor executor) {
		return () -> {
			try {
				executor.submit(() -> Observation.createNotStarted("async.work", registry).observe(() -> {
				})).get();
			}
			catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
			return Health.up().build();
		};
	}

	@Bean
	@ConditionalOnWebApplication(type = Type.REACTIVE)
	ReactiveHealthIndicator reactiveDownstreamHealthIndicator(WebClient.Builder builder, Downstream downstream) {
		WebClient client = builder.baseUrl(downstream.url()).build();
		return () -> client.get().uri("/ping").retrieve().toBodilessEntity().map((entity) -> Health.up().build());
	}

	/** Records every observation that starts, whatever handlers would make of it. */
	@Bean
	Recorder observationRecorder() {
		return new Recorder();
	}

	static final class Recorder implements ObservationHandler<Observation.Context> {

		final List<String> started = new CopyOnWriteArrayList<>();

		@Override
		public void onStart(Observation.Context context) {
			this.started.add(context.getName());
		}

		@Override
		public boolean supportsContext(Observation.Context context) {
			return true;
		}

	}

	static final class Downstream implements AutoCloseable {

		private final HttpServer server;

		Downstream() throws IOException {
			this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			this.server.createContext("/", (exchange) -> {
				exchange.sendResponseHeaders(204, -1);
				exchange.close();
			});
			this.server.start();
		}

		String url() {
			return "http://127.0.0.1:" + this.server.getAddress().getPort();
		}

		@Override
		public void close() {
			this.server.stop(0);
		}

	}

}
