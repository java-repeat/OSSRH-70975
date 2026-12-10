package spike;

import io.micrometer.context.ThreadLocalAccessor;

/**
 * Marks a request whose observations must all be suppressed. Registered with
 * context-propagation ({@code META-INF/services}), so the mark follows the request
 * wherever Micrometer's own observation context goes: Reactor operators in automatic
 * mode, and executors decorated with {@code ContextPropagatingTaskDecorator}.
 * <p>
 * Unlike the no-op parent, the mark says <em>why</em> an observation is skipped, so
 * observations disabled for other reasons (A&nbsp;&rarr;&nbsp;B&nbsp;&rarr;&nbsp;C) are
 * not affected.
 */
public final class ObservationSuppression implements ThreadLocalAccessor<Boolean> {

	public static final String KEY = "spike.observations.suppressed";

	private static final ThreadLocal<Boolean> SUPPRESSED = new ThreadLocal<>();

	public static boolean isActive() {
		return Boolean.TRUE.equals(SUPPRESSED.get());
	}

	static Boolean begin() {
		Boolean previous = SUPPRESSED.get();
		SUPPRESSED.set(Boolean.TRUE);
		return previous;
	}

	static void end(Boolean previous) {
		if (previous == null) {
			SUPPRESSED.remove();
		}
		else {
			SUPPRESSED.set(previous);
		}
	}

	@Override
	public Object key() {
		return KEY;
	}

	@Override
	public Boolean getValue() {
		return SUPPRESSED.get();
	}

	@Override
	public void setValue(Boolean value) {
		SUPPRESSED.set(value);
	}

	@Override
	public void setValue() {
		SUPPRESSED.remove();
	}

}
