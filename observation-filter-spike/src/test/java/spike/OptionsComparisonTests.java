package spike;

import java.util.List;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Hooks;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The same health check (Spring Security, a database observation, REST calls) under each
 * predicate option. Lists the observations that still start for {@code /actuator/health}.
 */
class OptionsComparisonTests {

	private static final String INDICATORS = "spike.health-indicators=true";

	private static final String EXCLUDE = "spike.observations.exclude-paths=/actuator/**";

	@Test
	void pathPredicateWithSecurityGuard() {
		List<String> servlet = servlet("spike.observations.suppress-children-of-skipped=spring.security.");
		assertThat(servlet).containsExactlyInAnyOrder("jdbc.query", "http.client.requests");
		List<String> webflux = reactiveAuto("spike.observations.suppress-children-of-skipped=spring.security.");
		assertThat(webflux).contains("jdbc.query", "http.client.requests").noneMatch((name) -> name.startsWith("spring.security"));
	}

	@Test
	void pathPredicateWithGuardOnAllChildren() {
		assertThat(servlet("spike.observations.suppress-children-of-skipped=*")).isEmpty();
		assertThat(reactiveAuto("spike.observations.suppress-children-of-skipped=*")).isEmpty();
		// No server observation on the management port, so no no-op parent to detect
		assertThat(servlet("spike.observations.suppress-children-of-skipped=*", "management.server.port=0"))
			.contains("spring.security.filterchains", "jdbc.query", "http.client.requests");
	}

	private static List<String> servlet(String... properties) {
		try (RunningApp app = RunningApp.servlet(with(properties))) {
			int port = properties[properties.length - 1].startsWith("management.server.port") ? app.managementPort()
					: app.port();
			app.get(port, "/actuator/health");
			app.spans();
			System.out.printf("[options] servlet %s -> %s%n", List.of(properties), app.observations());
			return app.observations();
		}
	}

	private static List<String> reactiveAuto(String... properties) {
		try (RunningApp app = RunningApp.reactive(with(properties, "spring.reactor.context-propagation=auto"))) {
			app.get("/actuator/health");
			app.spans();
			System.out.printf("[options] webflux auto %s -> %s%n", List.of(properties), app.observations());
			return app.observations();
		}
		finally {
			Hooks.disableAutomaticContextPropagation();
		}
	}

	private static String[] with(String[] properties, String... more) {
		return java.util.stream.Stream
			.concat(java.util.stream.Stream.of(INDICATORS, EXCLUDE), java.util.stream.Stream.concat(
					java.util.stream.Stream.of(properties), java.util.stream.Stream.of(more)))
			.toArray(String[]::new);
	}

}
