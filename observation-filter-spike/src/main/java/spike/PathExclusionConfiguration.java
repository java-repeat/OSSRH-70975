package spike;

import java.util.List;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import io.opentelemetry.sdk.trace.samplers.Sampler;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;

/**
 * What a starter would auto-configure. Properties:
 * <pre>
 * spike.observations.exclude-paths: /actuator/**, /internal/**
 * spike.observations.mode: predicate | sampler          # default predicate
 * spike.observations.suppress-children-of-skipped: spring.security.   # predicate mode; * for all
 * </pre>
 * Predicate mode drops the observation (metrics and traces). Sampler mode keeps the
 * observation and drops only the trace.
 */
@Configuration(proxyBeanMethods = false)
public class PathExclusionConfiguration {

	@Bean
	PathExclusions observationPathExclusions(Environment environment) {
		return new PathExclusions(list(environment, "spike.observations.exclude-paths"));
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(name = "spike.observations.mode", havingValue = "predicate", matchIfMissing = true)
	static class PredicateMode {

		@Bean
		@ConditionalOnWebApplication(type = Type.SERVLET)
		ServletPathExclusionPredicate servletPathExclusionPredicate(PathExclusions exclusions) {
			return new ServletPathExclusionPredicate(exclusions);
		}

		@Bean
		@ConditionalOnWebApplication(type = Type.REACTIVE)
		ReactivePathExclusionPredicate reactivePathExclusionPredicate(PathExclusions exclusions) {
			return new ReactivePathExclusionPredicate(exclusions);
		}

		@Bean
		NoopParentObservationPredicate noopParentObservationPredicate(Environment environment) {
			return new NoopParentObservationPredicate(
					list(environment, "spike.observations.suppress-children-of-skipped"));
		}

	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(name = "spike.observations.mode", havingValue = "sampler")
	static class SamplerMode {

		// Replaces Boot's handler (it is @ConditionalOnMissingBean); a starter would need
		// @AutoConfiguration(before = MicrometerTracingAutoConfiguration.class)
		@Bean
		@ConditionalOnWebApplication(type = Type.SERVLET)
		@Order(MicrometerTracingAutoConfiguration.RECEIVER_TRACING_OBSERVATION_HANDLER_ORDER)
		PathMarkingReceiverTracingObservationHandler servletPathMarkingHandler(Tracer tracer, Propagator propagator,
				PathExclusions exclusions) {
			return new PathMarkingReceiverTracingObservationHandler(tracer, propagator,
					new ServletPathExclusionPredicate(exclusions));
		}

		@Bean
		@ConditionalOnWebApplication(type = Type.REACTIVE)
		@Order(MicrometerTracingAutoConfiguration.RECEIVER_TRACING_OBSERVATION_HANDLER_ORDER)
		PathMarkingReceiverTracingObservationHandler reactivePathMarkingHandler(Tracer tracer, Propagator propagator,
				PathExclusions exclusions) {
			return new PathMarkingReceiverTracingObservationHandler(tracer, propagator,
					new ReactivePathExclusionPredicate(exclusions));
		}

		// Wraps Boot's Sampler rather than replacing it, so its sampler properties still apply
		@Bean
		static BeanPostProcessor excludedPathSamplerPostProcessor() {
			return new BeanPostProcessor() {
				@Override
				public Object postProcessAfterInitialization(Object bean, String beanName) {
					return (bean instanceof Sampler sampler && !(bean instanceof ExcludedPathSampler))
							? new ExcludedPathSampler(sampler) : bean;
				}
			};
		}

	}

	private static List<String> list(Environment environment, String name) {
		return Binder.get(environment).bind(name, Bindable.listOf(String.class)).orElse(List.of());
	}

}
