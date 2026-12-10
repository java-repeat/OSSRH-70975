package spike;

import java.io.IOException;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Servlet: marks excluded requests for {@link SuppressedObservationPredicate}. Registered
 * before {@code ServerHttpObservationFilter} so the server observation is suppressed too,
 * and for ERROR dispatches, which Spring Security observes but the observation filter
 * does not.
 */
public final class ObservationSuppressionFilter extends OncePerRequestFilter {

	private final PathExclusions exclusions;

	public ObservationSuppressionFilter(PathExclusions exclusions) {
		this.exclusions = exclusions;
	}

	@Override
	protected boolean shouldNotFilterAsyncDispatch() {
		return false;
	}

	@Override
	protected boolean shouldNotFilterErrorDispatch() {
		return false;
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (!isExcluded(request)) {
			chain.doFilter(request, response);
			return;
		}
		Boolean previous = ObservationSuppression.begin();
		try {
			chain.doFilter(request, response);
		}
		finally {
			ObservationSuppression.end(previous);
		}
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
