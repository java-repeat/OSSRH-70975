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
 * Sampler mode: keep the observation, mark the server span before it starts, and let a
 * parent-based Sampler drop the whole trace.
 */
class SamplerModeTests {

	private static final String[] SAMPLER_MODE = { "spike.observations.mode=sampler",
			"spike.observations.exclude-paths=/actuator/**,/internal/**" };

	@Test
	void servletDropsTheWholeTraceIncludingOpenTelemetryApiSpansAndKeepsMetrics() {
		try (RunningApp app = RunningApp.servlet(SAMPLER_MODE)) {
			assertThat(app.get("/actuator/health").status()).isEqualTo(200);
			assertThat(app.spans()).isEmpty();
			assertThat(app.serverTimer("/actuator/health")).isNotNull();

			app.get("/internal/ping");
			List<SpanData> spans = app.spans();
			System.out.println("[sampler/servlet] excluded /internal/ping:\n" + describe(spans));
			assertThat(spans).isEmpty();

			// An upstream that sampled the request does not override the exclusion
			app.get(app.port(), "/actuator/health",
					"traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01\r\n");
			assertThat(app.spans()).isEmpty();

			app.get("/hello");
			spans = app.spans();
			System.out.println("[sampler/servlet] /hello:\n" + describe(spans));
			assertThat(serverSpans(spans)).hasSize(1);
			assertThat(traces(spans)).isEqualTo(1);
			assertThat(spans).extracting(SpanData::getName).contains("app.work", "native.work");
		}
	}

	@Test
	void webFluxDropsTheWholeTraceWithDefaultContextPropagation() {
		Hooks.disableAutomaticContextPropagation();
		try (RunningApp app = RunningApp.reactive(SAMPLER_MODE)) {
			app.get("/actuator/health");
			List<SpanData> spans = app.spans();
			System.out.println("[sampler/webflux limited] excluded /actuator/health:\n" + describe(spans));
			assertThat(spans).isEmpty();
			assertThat(app.serverTimer("/actuator/health")).isNotNull();

			app.get("/internal/ping");
			spans = app.spans();
			System.out.println("[sampler/webflux limited] excluded /internal/ping:\n" + describe(spans));

			app.get("/hello");
			spans = app.spans();
			System.out.println("[sampler/webflux limited] /hello:\n" + describe(spans));
			assertThat(serverSpans(spans)).hasSize(1);
		}
	}

	@Test
	void webFluxWithAutomaticContextPropagation() {
		try (RunningApp app = RunningApp.reactive(SAMPLER_MODE[0], SAMPLER_MODE[1],
				"spring.reactor.context-propagation=auto")) {
			app.get("/actuator/health");
			assertThat(app.spans()).isEmpty();
			app.get("/internal/ping");
			List<SpanData> spans = app.spans();
			System.out.println("[sampler/webflux auto] excluded /internal/ping:\n" + describe(spans));
			assertThat(spans).isEmpty();
		}
	}

	@Test
	void childrenAreDroppedEvenWithANonParentBasedSampler() {
		try (RunningApp app = RunningApp.servlet(SAMPLER_MODE[0], SAMPLER_MODE[1],
				"management.opentelemetry.tracing.sampler=always_on")) {
			app.get("/internal/ping");
			assertThat(app.spans()).isEmpty();
			app.get("/hello");
			assertThat(traces(app.spans())).isEqualTo(1);
		}
	}

	@Test
	void metricsCanBeDroppedSeparatelyByRouteTemplate() {
		try (RunningApp app = RunningApp.servlet(SAMPLER_MODE[0], SAMPLER_MODE[1],
				"spike.deny-metric-uri=/actuator/health")) {
			app.get("/actuator/health");
			assertThat(app.spans()).isEmpty();
			assertThat(app.serverTimer("/actuator/health")).isNull();
			app.get("/hello");
			app.spans();
			assertThat(app.serverTimer("/hello")).isNotNull();
		}
	}

	@Test
	void separateManagementPortIsNotHelped() {
		try (RunningApp app = RunningApp.servlet(SAMPLER_MODE[0], SAMPLER_MODE[1], "management.server.port=0")) {
			app.get(app.managementPort(), "/actuator/health");
			List<SpanData> spans = app.spans();
			System.out.println("[sampler/servlet] management port /actuator/health:\n" + describe(spans));
			// No server observation there, so nothing is marked: the orphans remain
			assertThat(spans).isNotEmpty();
		}
	}

}
