package spike;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PathExclusionsTests {

	private final PathExclusions exclusions = new PathExclusions(List.of("/actuator/**", "/health"));

	@Test
	void matchesWholeSegmentsOnly() {
		assertThat(this.exclusions.isExcluded("/actuator")).isTrue();
		assertThat(this.exclusions.isExcluded("/actuator/health/liveness")).isTrue();
		assertThat(this.exclusions.isExcluded("/health")).isTrue();
		// startsWith("/actuator") or startsWith("/health") would hide all of these
		assertThat(this.exclusions.isExcluded("/actuator-admin/users")).isFalse();
		assertThat(this.exclusions.isExcluded("/actuatorx")).isFalse();
		assertThat(this.exclusions.isExcluded("/healthcare/patients")).isFalse();
		assertThat("/healthcare/patients".startsWith("/health")).isTrue();
	}

	@Test
	void observesAnythingThatIsNotCanonical() {
		for (String path : List.of("/actuator/../admin", "/actuator/./health", "/actuator//health",
				"/actuator/..;/admin", "/actuator;x=1/health", "/actuator/%2e%2e/admin", "/act%75ator/health",
				"/actuator\\..\\admin", "actuator/health", "")) {
			assertThat(this.exclusions.isExcluded(path)).as(path).isFalse();
		}
	}

	@Test
	void trailingSlashFollowsPathPatternRules() {
		// PathPatternParser.defaultInstance does not match an optional trailing slash
		assertThat(this.exclusions.isExcluded("/health/")).isFalse();
		assertThat(this.exclusions.isExcluded("/actuator/")).isTrue();
	}

}
