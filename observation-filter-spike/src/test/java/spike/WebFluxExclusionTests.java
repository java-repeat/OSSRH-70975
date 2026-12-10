package spike;

import java.util.List;

import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Hooks;

import static org.assertj.core.api.Assertions.assertThat;
import static spike.RunningApp.describe;
import static spike.RunningApp.roots;
import static spike.RunningApp.serverSpans;
import static spike.RunningApp.traces;

/** WebFlux on Reactor Netty, with Spring Security and Boot's OpenTelemetry tracing. */
class WebFluxExclusionTests {

	@Test
	void baselineHealthCheckIsOneTraceWithSecurityChildren() {
		try (RunningApp app = RunningApp.reactive()) {
			assertThat(app.get("/actuator/health").status()).isEqualTo(200);
			List<SpanData> spans = app.spans();
			System.out.println("[webflux] baseline /actuator/health:\n" + describe(spans));
			assertThat(serverSpans(spans)).hasSize(1);
			assertThat(traces(spans)).isEqualTo(1);
		}
	}

	@Test
	void excludedPathDropsServerSpanAndMetricButSecuritySpansBecomeOrphanTraces() {
		try (RunningApp app = RunningApp.reactive("spike.observations.exclude-paths=/actuator/**")) {
			assertThat(app.get("/actuator/health").status()).isEqualTo(200);
			List<SpanData> spans = app.spans();
			System.out.println("[webflux] excluded /actuator/health, no child guard:\n" + describe(spans));
			assertThat(serverSpans(spans)).isEmpty();
			assertThat(app.serverTimer("/actuator/health")).isNull();
			assertThat(roots(spans)).isNotEmpty();

			assertThat(app.get("/hello").body()).contains("ok");
			assertThat(serverSpans(app.spans())).hasSize(1);
			assertThat(app.serverTimer("/hello")).isNotNull();
		}
	}

	@Test
	void noopParentGuardCannotSeeTheParentWithDefaultContextPropagation() {
		// The automatic mode is a JVM-wide Reactor hook: an earlier app in this JVM that
		// set context-propagation=auto leaves it on, and the guard then works
		Hooks.disableAutomaticContextPropagation();
		try (RunningApp app = RunningApp.reactive("spike.observations.exclude-paths=/actuator/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			app.get("/actuator/health");
			List<SpanData> spans = app.spans();
			System.out.println("[webflux] excluded /actuator/health, guard, context-propagation=limited:\n" + describe(spans));
			// Spring Security sets the parent from the Reactor context only after the
			// predicates ran, so they see parent == null and cannot tell an orphan
			assertThat(serverSpans(spans)).isEmpty();
			assertThat(roots(spans)).isNotEmpty();
		}
	}

	@Test
	void noopParentGuardWorksWithAutomaticContextPropagation() {
		try (RunningApp app = RunningApp.reactive("spring.reactor.context-propagation=auto",
				"spike.observations.exclude-paths=/actuator/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			app.get("/actuator/health");
			assertThat(app.spans()).isEmpty();

			app.get("/hello");
			List<SpanData> spans = app.spans();
			System.out.println("[webflux] /hello with guard, context-propagation=auto:\n" + describe(spans));
			assertThat(serverSpans(spans)).hasSize(1);
			assertThat(traces(spans)).isEqualTo(1);
		}
	}

	@Test
	void workDoneInsideAnExcludedRequest() {
		try (RunningApp app = RunningApp.reactive("spring.reactor.context-propagation=auto",
				"spike.observations.exclude-paths=/internal/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			app.get("/internal/ping");
			List<SpanData> spans = app.spans();
			System.out.println("[webflux] excluded /internal/ping, security guard only:\n" + describe(spans));
			assertThat(roots(spans)).extracting(SpanData::getName).containsExactlyInAnyOrder("app.work", "native.work");
		}
		try (RunningApp app = RunningApp.reactive("spring.reactor.context-propagation=auto",
				"spike.observations.exclude-paths=/internal/**",
				"spike.observations.suppress-children-of-skipped=*")) {
			app.get("/internal/ping");
			List<SpanData> spans = app.spans();
			System.out.println("[webflux] excluded /internal/ping, guard for all children:\n" + describe(spans));
			assertThat(spans).extracting(SpanData::getName).containsExactly("native.work");
		}
	}

	@Test
	void basePathIsNotPartOfTheMatch() {
		try (RunningApp app = RunningApp.reactive("spring.webflux.base-path=/app",
				"spring.reactor.context-propagation=auto", "spike.observations.exclude-paths=/actuator/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			assertThat(app.get("/app/actuator/health").status()).isEqualTo(200);
			assertThat(app.spans()).isEmpty();
			assertThat(app.get("/app/hello").body()).contains("ok");
			assertThat(serverSpans(app.spans())).hasSize(1);
		}
	}

	@Test
	void craftedPaths() {
		try (RunningApp app = RunningApp.reactive("spike.naive-prefix=/actuator", "spike.security=false",
				"spring.autoconfigure.exclude=" + ServletExclusionTests.SECURITY_AUTO_CONFIGURATIONS)) {
			for (String path : List.of("/actuator/../hello", "/actuator/..;/hello", "/actuator/%2e%2e/hello",
					"/actuator%2f..%2fhello")) {
				RunningApp.Response response = app.get(path);
				List<SpanData> spans = app.spans();
				System.out.printf("[webflux] naive startsWith(\"/actuator\"), no Spring Security: %-24s -> %d %s, server spans=%d%n",
						path, response.status(), response.body().contains("ok") ? "(reached /hello)" : "",
						serverSpans(spans).size());
			}
		}
		try (RunningApp app = RunningApp.reactive("spike.observations.exclude-paths=/actuator/**",
				"spike.security=false",
				"spring.autoconfigure.exclude=" + ServletExclusionTests.SECURITY_AUTO_CONFIGURATIONS)) {
			for (String path : List.of("/actuator/../hello", "/actuator/..;/hello", "/actuator/%2e%2e/hello")) {
				app.get(path);
				assertThat(serverSpans(app.spans())).as(path).hasSize(1);
			}
		}
	}

}
