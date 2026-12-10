package spike;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;

import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * One app for both stacks. {@code /hello} and {@code /internal/ping} do the same work: a
 * child Micrometer observation and a span made directly with the OpenTelemetry API (as
 * the AWS SDK instrumentation in this repository does).
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@Import({ PathExclusionConfiguration.class, HealthIndicators.class })
class SpikeApp {

	@Bean
	InMemorySpanExporter inMemorySpanExporter() {
		return InMemorySpanExporter.create();
	}

	/** Metrics side of sampler mode: deny by route template, which is known by then. */
	@Bean
	@ConditionalOnProperty("spike.deny-metric-uri")
	io.micrometer.core.instrument.config.MeterFilter denyServerRequestsMetric(
			org.springframework.core.env.Environment environment) {
		String uri = environment.getRequiredProperty("spike.deny-metric-uri");
		return io.micrometer.core.instrument.config.MeterFilter
			.deny((id) -> id.getName().equals("http.server.requests") && uri.equals(id.getTag("uri")));
	}

	/** The predicate most snippets in the GitHub issues use. */
	@Bean
	@ConditionalOnProperty("spike.naive-prefix")
	ObservationPredicate naivePrefixPredicate(org.springframework.core.env.Environment environment) {
		String prefix = environment.getRequiredProperty("spike.naive-prefix");
		return (name, context) -> {
			if (context instanceof org.springframework.http.server.observation.ServerRequestObservationContext servlet) {
				return !servlet.getCarrier().getRequestURI().startsWith(prefix);
			}
			if (context instanceof org.springframework.http.server.reactive.observation.ServerRequestObservationContext reactive) {
				return !reactive.getCarrier().getURI().getRawPath().startsWith(prefix);
			}
			return true;
		};
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnWebApplication(type = Type.SERVLET)
	@ConditionalOnProperty(name = "spike.security", havingValue = "true", matchIfMissing = true)
	static class ServletSecurity {

		@Bean
		SecurityFilterChain permitAll(HttpSecurity http) {
			return http.authorizeHttpRequests((requests) -> requests.anyRequest().permitAll()).build();
		}

	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnWebApplication(type = Type.REACTIVE)
	@ConditionalOnProperty(name = "spike.security", havingValue = "true", matchIfMissing = true)
	static class ReactiveSecurity {

		@Bean
		SecurityWebFilterChain permitAll(ServerHttpSecurity http) {
			return http.authorizeExchange((exchanges) -> exchanges.anyExchange().permitAll()).build();
		}

	}

	// Registered as a member class of this configuration
	@RestController
	static class WorkController {

		private final ObservationRegistry registry;

		private final OpenTelemetry openTelemetry;

		WorkController(ObservationRegistry registry, OpenTelemetry openTelemetry) {
			this.registry = registry;
			this.openTelemetry = openTelemetry;
		}

		@GetMapping("/internal/fail")
		String fail() {
			throw new IllegalStateException("fails on purpose");
		}

		@GetMapping({ "/hello", "/internal/ping" })
		String work() {
			Observation.createNotStarted("app.work", this.registry).observe(() -> {
			});
			this.openTelemetry.getTracer("spike").spanBuilder("native.work").startSpan().end();
			return "ok";
		}

	}

}
