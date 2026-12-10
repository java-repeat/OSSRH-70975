package spike;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Servlet, predicates only (no filter of our own), on the cases the request marker
 * covers: the request-holder predicate, and the guard on all children of a skipped
 * observation.
 */
class PredicateOnlyTests {

	private static final String[] HOLDER = { "spike.health-indicators=true", "spike.observations.mode=holder",
			"spike.observations.exclude-paths=/actuator/**,/internal/**" };

	private static final String[] GUARD_ALL = { "spike.health-indicators=true",
			"spike.observations.exclude-paths=/actuator/**,/internal/**",
			"spike.observations.suppress-children-of-skipped=*" };

	@Test
	void requestHolderPredicate() {
		try (RunningApp app = RunningApp.servlet(HOLDER)) {
			assertThat(observe(app, app.port(), "/actuator/health")).isEmpty();
			// RequestContextFilter also runs on ERROR dispatches
			assertThat(observe(app, app.port(), "/internal/fail")).isEmpty();
			assertThat(observe(app, app.port(), "/hello")).contains("http.server.requests", "app.work");
		}
		try (RunningApp app = RunningApp.servlet(with(HOLDER, "management.server.port=0"))) {
			// No RequestContextFilter in the management child context: Spring Security runs
			// with no request in the holder; DispatcherServlet sets it for the indicators
			assertThat(observe(app, app.managementPort(), "/actuator/health")).isNotEmpty()
				.allMatch((name) -> name.startsWith("spring.security."));
		}
		try (RunningApp app = RunningApp.servlet(with(HOLDER, "spike.async-indicator=true",
				"spring.task.execution.propagate-context=true"))) {
			// context-propagation does not carry RequestContextHolder to other threads
			assertThat(observe(app, app.port(), "/actuator/health")).containsExactly("async.work");
		}
	}

	@Test
	void guardOnAllChildren() {
		try (RunningApp app = RunningApp.servlet(GUARD_ALL)) {
			assertThat(observe(app, app.port(), "/actuator/health")).isEmpty();
			// The error dispatch runs after the server observation's scope has closed
			assertThat(observe(app, app.port(), "/internal/fail")).isNotEmpty()
				.allMatch((name) -> name.startsWith("spring.security."));
		}
		try (RunningApp app = RunningApp.servlet(with(GUARD_ALL, "management.server.port=0"))) {
			assertThat(observe(app, app.managementPort(), "/actuator/health")).contains(
					"spring.security.filterchains", "jdbc.query", "http.client.requests");
		}
		try (RunningApp app = RunningApp.servlet(with(GUARD_ALL, "spike.async-indicator=true",
				"spring.task.execution.propagate-context=true"))) {
			// The no-op parent is propagated to the executor thread
			assertThat(observe(app, app.port(), "/actuator/health")).isEmpty();
		}
	}

	private static List<String> observe(RunningApp app, int port, String path) {
		app.get(port, path, "");
		app.spans();
		List<String> observations = app.observations();
		System.out.printf("[predicate-only] %-24s -> %s%n", path, observations);
		return observations;
	}

	private static String[] with(String[] base, String... more) {
		return java.util.stream.Stream.concat(java.util.stream.Stream.of(base), java.util.stream.Stream.of(more))
			.toArray(String[]::new);
	}

}
