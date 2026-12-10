package spike;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;

import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;

/**
 * WebFlux: skips the HTTP server observation for excluded paths.
 * <p>
 * Runs when {@code HttpWebHandlerAdapter} creates the observation, after
 * {@code spring.webflux.base-path} and {@code ForwardedHeaderTransformer} have set the
 * context path, so {@code pathWithinApplication()} is what the router will see.
 */
public final class ReactivePathExclusionPredicate implements ObservationPredicate {

	private final PathExclusions exclusions;

	public ReactivePathExclusionPredicate(PathExclusions exclusions) {
		this.exclusions = exclusions;
	}

	@Override
	public boolean test(String name, Observation.Context context) {
		if (!(context instanceof ServerRequestObservationContext serverContext)) {
			return true;
		}
		String path = serverContext.getCarrier().getPath().pathWithinApplication().value();
		return !this.exclusions.isExcluded(path);
	}

}
