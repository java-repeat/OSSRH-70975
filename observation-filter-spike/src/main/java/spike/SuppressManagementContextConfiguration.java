package spike;

import jakarta.servlet.DispatcherType;

import org.springframework.boot.actuate.autoconfigure.web.ManagementContextConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.ManagementContextType;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

/**
 * Servlet filters of the main context do not apply on a separate management port
 * (spring-boot#31811), but Spring Security's filter chain does. Registering the marker
 * filter in the management child context suppresses Security and health indicator
 * observations there.
 */
@ManagementContextConfiguration(value = ManagementContextType.CHILD, proxyBeanMethods = false)
@ConditionalOnWebApplication(type = Type.SERVLET)
@ConditionalOnProperty(name = "spike.observations.mode", havingValue = "suppress")
public class SuppressManagementContextConfiguration {

	@Bean
	FilterRegistrationBean<ObservationSuppressionFilter> managementObservationSuppressionFilter(
			PathExclusions exclusions) {
		return PathExclusionConfiguration.suppressionFilter(exclusions);
	}

}
