package spike;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationPredicate;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Servlet, predicate only: decides every observation on the path of the current request.
 * The server observation carries the request; every other observation finds it in
 * {@link RequestContextHolder}, which Boot's {@code RequestContextFilter} sets ahead of
 * Spring Security (on REQUEST, ASYNC and ERROR dispatches) and {@code DispatcherServlet}
 * sets while a handler runs.
 */
public final class RequestHolderObservationPredicate implements ObservationPredicate {

	private final PathExclusions exclusions;

	public RequestHolderObservationPredicate(PathExclusions exclusions) {
		this.exclusions = exclusions;
	}

	@Override
	public boolean test(String name, Observation.Context context) {
		HttpServletRequest request = (context instanceof ServerRequestObservationContext server) ? server.getCarrier()
				: currentRequest();
		return (request == null) || !isExcluded(request);
	}

	private static HttpServletRequest currentRequest() {
		RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
		return (attributes instanceof ServletRequestAttributes servlet) ? servlet.getRequest() : null;
	}

	private boolean isExcluded(HttpServletRequest request) {
		// An error dispatch carries the error page path; decide on the original request
		Object original = (request.getDispatcherType() == DispatcherType.ERROR)
				? request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) : null;
		String uri = (original instanceof String value) ? value : request.getRequestURI();
		String contextPath = request.getContextPath();
		return uri.startsWith(contextPath) && this.exclusions.isExcluded(uri.substring(contextPath.length()));
	}

}
