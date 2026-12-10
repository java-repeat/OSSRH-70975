package spike;

import java.util.List;

import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Hooks;

import static org.assertj.core.api.Assertions.assertThat;
import static spike.RunningApp.describe;
import static spike.RunningApp.serverSpans;
import static spike.RunningApp.traces;

/**
 * Goal: no observation at all for an actuator request, including Spring Security, the
 * database call and the REST calls made by health indicators.
 */
class SuppressModeTests {

	private static final String[] SUPPRESS = { "spike.health-indicators=true", "spike.observations.mode=suppress",
			"spike.observations.exclude-paths=/actuator/**,/internal/**" };

	@Test
	void baselineHealthCheckMakesAllTheseObservations() {
		try (RunningApp app = RunningApp.servlet("spike.health-indicators=true")) {
			app.get("/actuator/health");
			List<SpanData> spans = app.spans();
			System.out.println("[suppress] baseline servlet /actuator/health observations: " + app.observations());
			System.out.println("  spans:\n" + describe(spans));
			assertThat(app.observations()).contains("http.server.requests", "spring.security.filterchains",
					"jdbc.query", "http.client.requests");
			assertThat(traces(spans)).isEqualTo(1);
		}
	}

	@Test
	void servletSuppressesEveryObservationOfTheRequest() {
		try (RunningApp app = RunningApp.servlet(SUPPRESS)) {
			assertThat(app.get("/actuator/health").status()).isEqualTo(200);
			assertThat(app.spans()).isEmpty();
			assertThat(app.observations()).isEmpty();
			assertThat(app.serverTimer("/actuator/health")).isNull();

			// Error dispatch: Spring Security observes it, the observation filter does not
			assertThat(app.get("/internal/fail").status()).isEqualTo(500);
			assertThat(app.spans()).isEmpty();
			assertThat(app.observations()).isEmpty();

			app.get("/hello");
			List<SpanData> spans = app.spans();
			assertThat(serverSpans(spans)).hasSize(1);
			assertThat(traces(spans)).isEqualTo(1);
			assertThat(app.observations()).contains("http.server.requests", "app.work");
		}
	}

	@Test
	void workOnAnotherThreadNeedsContextPropagation() {
		try (RunningApp app = RunningApp.servlet(SUPPRESS[0], SUPPRESS[1], SUPPRESS[2], "spike.async-indicator=true")) {
			app.get("/actuator/health");
			app.spans();
			assertThat(app.observations()).containsExactly("async.work");
		}
		try (RunningApp app = RunningApp.servlet(SUPPRESS[0], SUPPRESS[1], SUPPRESS[2], "spike.async-indicator=true",
				"spring.task.execution.propagate-context=true")) {
			app.get("/actuator/health");
			app.spans();
			assertThat(app.observations()).isEmpty();
		}
	}

	@Test
	void servletSuppressesOnASeparateManagementPort() {
		try (RunningApp app = RunningApp.servlet(SUPPRESS[0], SUPPRESS[1], SUPPRESS[2], "management.server.port=0")) {
			assertThat(app.get(app.managementPort(), "/actuator/health").status()).isEqualTo(200);
			List<SpanData> spans = app.spans();
			System.out.println("[suppress] servlet management port observations: " + app.observations());
			assertThat(spans).isEmpty();
			assertThat(app.observations()).isEmpty();
		}
	}

	@Test
	void webFluxSuppressesEveryObservationWithAutomaticContextPropagation() {
		try (RunningApp app = RunningApp.reactive(SUPPRESS[0], SUPPRESS[1], SUPPRESS[2],
				"spring.reactor.context-propagation=auto")) {
			assertThat(app.get("/actuator/health").status()).isEqualTo(200);
			List<SpanData> spans = app.spans();
			System.out.println("[suppress] webflux auto /actuator/health observations: " + app.observations());
			System.out.println("  spans:\n" + describe(spans));
			assertThat(spans).isEmpty();
			assertThat(app.observations()).isEmpty();

			app.get("/hello");
			assertThat(serverSpans(app.spans())).hasSize(1);
			assertThat(app.observations()).contains("http.server.requests", "app.work");
		}
	}

	@Test
	void webFluxWithDefaultContextPropagationLeaks() {
		Hooks.disableAutomaticContextPropagation();
		try (RunningApp app = RunningApp.reactive(SUPPRESS)) {
			app.get("/actuator/health");
			List<SpanData> spans = app.spans();
			System.out.println("[suppress] webflux limited /actuator/health observations: " + app.observations());
			System.out.println("  spans:\n" + describe(spans));
			assertThat(serverSpans(spans)).isEmpty();
			assertThat(app.observations()).isNotEmpty();
		}
	}

}
