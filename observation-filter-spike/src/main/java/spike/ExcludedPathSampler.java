package spike;

import java.util.List;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.data.LinkData;
import io.opentelemetry.sdk.trace.samplers.Sampler;
import io.opentelemetry.sdk.trace.samplers.SamplingResult;

/**
 * Drops spans marked by {@link PathMarkingReceiverTracingObservationHandler} and their
 * local children, then defers to Boot's sampler. Children are dropped whatever Boot's
 * sampler is (its default is parent-based, but {@code always_on} is not): Micrometer
 * observations and spans made directly with the OpenTelemetry API alike.
 */
public final class ExcludedPathSampler implements Sampler {

	private static final AttributeKey<String> EXCLUDED = AttributeKey
		.stringKey(PathMarkingReceiverTracingObservationHandler.EXCLUDED_ATTRIBUTE);

	private final Sampler delegate;

	public ExcludedPathSampler(Sampler delegate) {
		this.delegate = delegate;
	}

	@Override
	public SamplingResult shouldSample(Context parentContext, String traceId, String name, SpanKind spanKind,
			Attributes attributes, List<LinkData> parentLinks) {
		if (attributes.get(EXCLUDED) != null) {
			return SamplingResult.drop();
		}
		// A local parent that was not sampled: with a parent-based sampler this changes
		// nothing; with always_on it only happens under a span dropped above
		SpanContext parent = Span.fromContext(parentContext).getSpanContext();
		if (parent.isValid() && !parent.isRemote() && !parent.isSampled()) {
			return SamplingResult.drop();
		}
		return this.delegate.shouldSample(parentContext, traceId, name, spanKind, attributes, parentLinks);
	}

	@Override
	public String getDescription() {
		return "ExcludedPathSampler{" + this.delegate.getDescription() + "}";
	}

}
