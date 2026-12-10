package spike;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.server.observation.ServerRequestObservationContext;

/**
 * Servlet (Spring MVC): skips the HTTP server observation for excluded paths.
 * <p>
 * Matches on the context type, not the observation name: the name is
 * {@code http.server.requests} by default, but is configurable
 * ({@code management.observations.http.server.requests.name}) and becomes
 * {@code http.server.request.duration} with OpenTelemetry semantic conventions.
 * <p>
 * Runs when {@code ServerHttpObservationFilter} creates the observation, before any
 * handler mapping, so only the raw request path is known: matching on the route
 * template ({@code /orders/{id}}) is impossible here.
 */
public final class ServletPathExclusionPredicate implements ObservationPredicate {

	private final PathExclusions exclusions;

	public ServletPathExclusionPredicate(PathExclusions exclusions) {
		this.exclusions = exclusions;
	}

	@Override
	public boolean test(String name, Observation.Context context) {
		if (!(context instanceof ServerRequestObservationContext serverContext)) {
			return true;
		}
		HttpServletRequest request = serverContext.getCarrier();
		String uri = request.getRequestURI();
		String contextPath = request.getContextPath();
		if (!uri.startsWith(contextPath)) {
			return true;
		}
		return !this.exclusions.isExcluded(uri.substring(contextPath.length()));
	}

}
