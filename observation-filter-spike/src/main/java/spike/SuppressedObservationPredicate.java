package spike;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;

/**
 * Skips every observation made while {@link ObservationSuppression} is active: the HTTP
 * server observation (servlet), Spring Security, JDBC, HTTP clients, custom ones. It looks
 * neither at names nor at parents, so it does not depend on how each library finds its
 * parent.
 */
public final class SuppressedObservationPredicate implements ObservationPredicate {

	@Override
	public boolean test(String name, Observation.Context context) {
		return !ObservationSuppression.isActive();
	}

}
