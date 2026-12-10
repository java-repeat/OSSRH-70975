package spike;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The A -> B -> C case from micrometer#3850, without a web server. */
class NoopParentObservationPredicateTests {

	@Test
	void guardForAllChildrenAlsoDropsChildrenOfAnUnrelatedDisabledObservation() {
		assertThat(run("*")).containsExactly("a");
	}

	@Test
	void guardForSomePrefixesKeepsUnrelatedChildren() {
		assertThat(run("spring.security.")).containsExactly("a", "c");
	}

	private static List<String> run(String guardPrefix) {
		List<String> started = new CopyOnWriteArrayList<>();
		ObservationRegistry registry = ObservationRegistry.create();
		registry.observationConfig().observationHandler(new ObservationHandler<>() {
			@Override
			public void onStart(Observation.Context context) {
				started.add(context.getName());
			}

			@Override
			public boolean supportsContext(Observation.Context context) {
				return true;
			}
		});
		// B disabled the way management.observations.enable.b=false does it
		registry.observationConfig().observationPredicate((name, context) -> !name.equals("b"));
		registry.observationConfig().observationPredicate(new NoopParentObservationPredicate(List.of(guardPrefix)));

		Observation.createNotStarted("a", registry)
			.observe(() -> Observation.createNotStarted("b", registry)
				.observe(() -> Observation.createNotStarted("c", registry).observe(() -> {
				})));
		return started;
	}

}
