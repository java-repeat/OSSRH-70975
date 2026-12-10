package spike;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.transport.ReceiverContext;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler;
import io.micrometer.tracing.propagation.Propagator;

/**
 * Sampler mode: the HTTP server observation is kept (metrics, log correlation), but its
 * span is marked before it starts so {@link ExcludedPathSampler} can drop the trace.
 * <p>
 * Micrometer Tracing starts spans with no name and no attributes and fills them in when
 * they stop, so a Sampler on its own cannot see the URL. {@code customizeExtractedSpan}
 * is the public hook that runs before the server span starts.
 */
@SuppressWarnings({ "rawtypes", "unchecked" })
public final class PathMarkingReceiverTracingObservationHandler extends PropagatingReceiverTracingObservationHandler {

	static final String EXCLUDED_ATTRIBUTE = "spike.observation.excluded";

	private final ObservationPredicate keep;

	/**
	 * @param keep {@link ServletPathExclusionPredicate} or
	 * {@link ReactivePathExclusionPredicate}, used here only to decide, never registered
	 */
	public PathMarkingReceiverTracingObservationHandler(Tracer tracer, Propagator propagator,
			ObservationPredicate keep) {
		super(tracer, propagator);
		this.keep = keep;
	}

	@Override
	public Span.Builder customizeExtractedSpan(ReceiverContext context, Span.Builder builder) {
		if (!this.keep.test(context.getName(), context)) {
			builder.tag(EXCLUDED_ATTRIBUTE, "true");
		}
		return builder;
	}

}
