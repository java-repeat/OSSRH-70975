package spike;

import java.util.List;

import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static spike.RunningApp.describe;
import static spike.RunningApp.roots;
import static spike.RunningApp.serverSpans;
import static spike.RunningApp.traces;

/** Spring MVC on Tomcat, with Spring Security and Boot's OpenTelemetry tracing. */
class ServletExclusionTests {

	@Test
	void baselineHealthCheckIsOneTraceWithSecurityChildren() {
		try (RunningApp app = RunningApp.servlet()) {
			assertThat(app.get("/actuator/health").status()).isEqualTo(200);
			List<SpanData> spans = app.spans();
			System.out.println("[servlet] baseline /actuator/health:\n" + describe(spans));
			assertThat(serverSpans(spans)).hasSize(1);
			assertThat(spans).hasSizeGreaterThan(1);
			assertThat(traces(spans)).isEqualTo(1);
		}
	}

	@Test
	void excludedPathDropsServerSpanAndMetricButSecuritySpansBecomeOrphanTraces() {
		try (RunningApp app = RunningApp.servlet("spike.observations.exclude-paths=/actuator/**")) {
			assertThat(app.get("/actuator/health").status()).isEqualTo(200);
			List<SpanData> spans = app.spans();
			System.out.println("[servlet] excluded /actuator/health, no child guard:\n" + describe(spans));
			assertThat(serverSpans(spans)).isEmpty();
			assertThat(app.serverTimer("/actuator/health")).isNull();
			// The problem: Spring Security's observations are still made, with no parent
			assertThat(spans).isNotEmpty().allMatch((span) -> span.getName().startsWith("security")
					|| span.getName().contains("secured") || span.getName().contains("authoriz"));
			assertThat(roots(spans)).isNotEmpty();
			assertThat(traces(spans)).isGreaterThan(1);

			// Other paths are untouched
			assertThat(app.get("/hello").body()).contains("ok");
			assertThat(serverSpans(app.spans())).hasSize(1);
			assertThat(app.serverTimer("/hello")).isNotNull();
		}
	}

	@Test
	void noopParentGuardDropsTheSecurityOrphans() {
		try (RunningApp app = RunningApp.servlet("spike.observations.exclude-paths=/actuator/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			app.get("/actuator/health");
			assertThat(app.spans()).isEmpty();

			app.get("/hello");
			List<SpanData> spans = app.spans();
			System.out.println("[servlet] /hello with guard:\n" + describe(spans));
			assertThat(serverSpans(spans)).hasSize(1);
			assertThat(traces(spans)).isEqualTo(1);
			assertThat(spans).anyMatch((span) -> span.getName().equals("app.work"));
		}
	}

	@Test
	void workDoneInsideAnExcludedRequestStillEscapes() {
		try (RunningApp app = RunningApp.servlet("spike.observations.exclude-paths=/internal/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			app.get("/internal/ping");
			List<SpanData> spans = app.spans();
			System.out.println("[servlet] excluded /internal/ping, security guard only:\n" + describe(spans));
			// The app's own observation and the OpenTelemetry API span each start a new trace
			assertThat(roots(spans)).extracting(SpanData::getName).containsExactlyInAnyOrder("app.work", "native.work");
		}
		try (RunningApp app = RunningApp.servlet("spike.observations.exclude-paths=/internal/**",
				"spike.observations.suppress-children-of-skipped=*")) {
			app.get("/internal/ping");
			List<SpanData> spans = app.spans();
			System.out.println("[servlet] excluded /internal/ping, guard for all children:\n" + describe(spans));
			// A predicate can only stop observations: the OpenTelemetry API span still escapes
			assertThat(spans).extracting(SpanData::getName).containsExactly("native.work");
		}
	}

	@Test
	void contextPathIsNotPartOfTheMatch() {
		try (RunningApp app = RunningApp.servlet("server.servlet.context-path=/app",
				"spike.observations.exclude-paths=/actuator/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			assertThat(app.get("/app/actuator/health").status()).isEqualTo(200);
			assertThat(app.spans()).isEmpty();
			assertThat(app.get("/app/hello").body()).contains("ok");
			assertThat(serverSpans(app.spans())).hasSize(1);
		}
	}

	@Test
	void naivePrefixPredicateHidesNeighboursAndCraftedPaths() {
		try (RunningApp app = RunningApp.servlet("spike.naive-prefix=/actuator", "spike.security=false",
				"spring.autoconfigure.exclude=" + SECURITY_AUTO_CONFIGURATIONS)) {
			for (String path : List.of("/actuator/../hello", "/actuator/..;/hello", "/actuator/%2e%2e/hello",
					"/actuator%2f..%2fhello", "/actuatorx/../hello")) {
				RunningApp.Response response = app.get(path);
				List<SpanData> spans = app.spans();
				System.out.printf("[servlet] naive startsWith(\"/actuator\"), no Spring Security: %-28s -> %d %s, server spans=%d%n",
						path, response.status(), response.body().contains("ok") ? "(reached /hello)" : "",
						serverSpans(spans).size());
			}
		}
	}

	@Test
	void craftedPathsWithSpringSecurityAreRejectedByTheFirewall() {
		try (RunningApp app = RunningApp.servlet("spike.naive-prefix=/actuator")) {
			for (String path : List.of("/actuator/../hello", "/actuator/..;/hello", "/actuator/%2e%2e/hello")) {
				RunningApp.Response response = app.get(path);
				List<SpanData> spans = app.spans();
				System.out.printf("[servlet] naive startsWith(\"/actuator\"), with Spring Security: %-24s -> %d, server spans=%d, other spans=%d%n",
						path, response.status(), serverSpans(spans).size(), spans.size());
			}
		}
	}

	@Test
	void craftedPathsAreObservedByTheCanonicalPathRule() {
		try (RunningApp app = RunningApp.servlet("spike.observations.exclude-paths=/actuator/**",
				"spike.security=false", "spring.autoconfigure.exclude=" + SECURITY_AUTO_CONFIGURATIONS)) {
			for (String path : List.of("/actuator/../hello", "/actuator/..;/hello", "/actuator/%2e%2e/hello")) {
				RunningApp.Response response = app.get(path);
				List<SpanData> spans = app.spans();
				System.out.printf("[servlet] PathExclusions, no Spring Security: %-24s -> %d, server spans=%d%n", path,
						response.status(), serverSpans(spans).size());
				assertThat(serverSpans(spans)).as(path).hasSize(1);
			}
		}
	}

	@Test
	void separateManagementPortHasNoServerObservationAndSecuritySpansHaveNoParent() {
		try (RunningApp app = RunningApp.servlet("management.server.port=0",
				"spike.observations.exclude-paths=/actuator/**",
				"spike.observations.suppress-children-of-skipped=spring.security.")) {
			assertThat(app.get(app.managementPort(), "/actuator/health").status()).isEqualTo(200);
			List<SpanData> spans = app.spans();
			System.out.println("[servlet] management port /actuator/health:\n" + describe(spans));
			// spring-boot#31811: the observation filter is not applied to the management
			// child context, but Spring Security's filter chain is. Parent is null, not
			// no-op, so the guard cannot tell these from legitimate root observations.
			assertThat(serverSpans(spans)).isEmpty();
			assertThat(spans).isNotEmpty();
			assertThat(roots(spans)).isNotEmpty();
		}
	}

	@Test
	void configOnlyAlternativeManagementPortAndNoSecurityObservations() {
		// No custom code: nothing is traced on the management port, at the cost of
		// Spring Security spans for every request on the main port too
		try (RunningApp app = RunningApp.servlet("management.server.port=0",
				"management.observations.enable.spring.security=false")) {
			assertThat(app.get(app.managementPort(), "/actuator/health").status()).isEqualTo(200);
			assertThat(app.spans()).isEmpty();
			app.get("/hello");
			List<SpanData> spans = app.spans();
			System.out.println("[servlet] config-only alternative, /hello:\n" + describe(spans));
			assertThat(spans).noneMatch((span) -> span.getName().contains("secur"));
		}
	}

	static final String SECURITY_AUTO_CONFIGURATIONS = String.join(",",
			"org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration",
			"org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration",
			"org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration",
			"org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterAutoConfiguration",
			"org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
			"org.springframework.boot.security.autoconfigure.ReactiveUserDetailsServiceAutoConfiguration",
			"org.springframework.boot.security.autoconfigure.actuate.web.reactive.ReactiveManagementWebSecurityAutoConfiguration",
			"org.springframework.boot.security.autoconfigure.web.reactive.ReactiveWebSecurityAutoConfiguration");

}
