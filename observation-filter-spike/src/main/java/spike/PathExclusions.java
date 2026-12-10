package spike;

import java.util.List;

import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Decides whether a request path is excluded from HTTP server observations.
 * <p>
 * Two rules keep the decision safe:
 * <ul>
 * <li><b>Segment-aware matching</b> with {@link PathPattern} ({@code /actuator/**}), so
 * {@code /actuator-admin} or {@code /actuatorx} are never excluded by accident, as they
 * are with a plain {@code startsWith("/actuator")}.</li>
 * <li><b>Fail open</b>: only a canonical path (unreserved characters, no empty, {@code .}
 * or {@code ..} segments) can be excluded. Anything else is observed, so a crafted path
 * ({@code /actuator/..;/admin}, {@code /actuator/%2e%2e/admin}) can never hide a request
 * that the server routes somewhere else.</li>
 * </ul>
 */
public final class PathExclusions {

	private final List<PathPattern> patterns;

	public PathExclusions(List<String> patterns) {
		this.patterns = patterns.stream().map(PathPatternParser.defaultInstance::parse).toList();
	}

	public boolean isEmpty() {
		return this.patterns.isEmpty();
	}

	/**
	 * @param rawPathWithinApplication the path as received (not decoded), without the
	 * context path or base path
	 * @return {@code true} if the path is canonical and matches an exclusion pattern
	 */
	public boolean isExcluded(String rawPathWithinApplication) {
		if (this.patterns.isEmpty() || !isCanonical(rawPathWithinApplication)) {
			return false;
		}
		PathContainer path = PathContainer.parsePath(rawPathWithinApplication);
		for (PathPattern pattern : this.patterns) {
			if (pattern.matches(path)) {
				return true;
			}
		}
		return false;
	}

	static boolean isCanonical(String path) {
		if (path.isEmpty() || path.charAt(0) != '/') {
			return false;
		}
		for (int i = 0; i < path.length(); i++) {
			char c = path.charAt(i);
			boolean unreserved = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
					|| c == '/' || c == '-' || c == '_' || c == '.' || c == '~';
			if (!unreserved) {
				return false; // %, ;, \, and anything else a server may decode or strip
			}
		}
		return !path.contains("//") && !path.contains("/./") && !path.contains("/../") && !path.endsWith("/.")
				&& !path.endsWith("/..");
	}

}
