package spike;

import java.util.List;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationView;

/**
 * Skips child observations whose parent was itself skipped by a predicate, for the given
 * name prefixes only.
 * <p>
 * When a predicate skips an observation, Micrometer returns a shared no-op observation
 * that still opens a scope, so children see it as their parent. Without this predicate
 * those children (Spring Security's filter chain observations, for example) become root
 * spans: one orphan trace per excluded request.
 * <p>
 * It is limited to prefixes on purpose. Dropping <em>every</em> child of a no-op parent
 * also drops C in A&nbsp;&rarr;&nbsp;B&nbsp;&rarr;&nbsp;C when only B was disabled (for
 * example with {@code management.observations.enable.B=false}), the case Micrometer's
 * maintainers cite against making this the default (micrometer#3850). The no-op parent
 * is a singleton, so it cannot say which predicate skipped it.
 */
public final class NoopParentObservationPredicate implements ObservationPredicate {

	private final List<String> prefixes;

	public NoopParentObservationPredicate(List<String> prefixes) {
		this.prefixes = List.copyOf(prefixes);
	}

	@Override
	public boolean test(String name, Observation.Context context) {
		ObservationView parent = context.getParentObservation();
		if (!(parent instanceof Observation observation) || !observation.isNoop()) {
			return true;
		}
		for (String prefix : this.prefixes) {
			if (prefix.equals("*") || name.startsWith(prefix)) {
				return false;
			}
		}
		return true;
	}

}
