package spike;

import reactor.core.publisher.Mono;

import org.springframework.core.Ordered;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

/**
 * WebFlux: marks excluded requests in the Reactor context, ahead of Spring Security's
 * filter chain. Predicates cannot read the Reactor context, so the mark only reaches
 * them as a ThreadLocal: this needs {@code spring.reactor.context-propagation=auto}.
 * <p>
 * The server observation is made before any {@code WebFilter} runs, so
 * {@link ReactivePathExclusionPredicate} still decides that one.
 */
public final class ObservationSuppressionWebFilter implements WebFilter, Ordered {

	private final PathExclusions exclusions;

	public ObservationSuppressionWebFilter(PathExclusions exclusions) {
		this.exclusions = exclusions;
	}

	@Override
	public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
		String path = exchange.getRequest().getPath().pathWithinApplication().value();
		if (!this.exclusions.isExcluded(path)) {
			return chain.filter(exchange);
		}
		return chain.filter(exchange).contextWrite((context) -> context.put(ObservationSuppression.KEY, Boolean.TRUE));
	}

	@Override
	public int getOrder() {
		return Ordered.HIGHEST_PRECEDENCE;
	}

}
