package spike;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/** Starts {@link SpikeApp} on a real server and sends raw HTTP requests to it. */
final class RunningApp implements AutoCloseable {

	private final ConfigurableApplicationContext context;

	private final InMemorySpanExporter spans;

	private RunningApp(WebApplicationType type, String... properties) {
		List<String> all = new ArrayList<>(List.of("server.port=0", "spring.application.name=spike",
				"management.tracing.sampling.probability=1.0", "management.defaults.metrics.export.enabled=false",
				"management.simple.metrics.export.enabled=true", "logging.level.root=WARN"));
		all.addAll(List.of(properties));
		this.context = new SpringApplicationBuilder(SpikeApp.class).web(type)
			.properties(all.toArray(String[]::new))
			.run();
		this.spans = this.context.getBean(InMemorySpanExporter.class);
	}

	static RunningApp servlet(String... properties) {
		return new RunningApp(WebApplicationType.SERVLET, properties);
	}

	static RunningApp reactive(String... properties) {
		return new RunningApp(WebApplicationType.REACTIVE, properties);
	}

	int port() {
		return this.context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
	}

	int managementPort() {
		return this.context.getEnvironment().getRequiredProperty("local.management.port", Integer.class);
	}

	/** Sends the request line exactly as given: no client-side normalization. */
	Response get(String rawPath) {
		return get(port(), rawPath);
	}

	Response get(int port, String rawPath) {
		return get(port, rawPath, "");
	}

	/** @param headers extra header lines, each ending with CRLF */
	Response get(int port, String rawPath, String headers) {
		this.spans.reset();
		this.context.getBeanProvider(HealthIndicators.Recorder.class).ifAvailable((recorder) -> recorder.started.clear());
		try (Socket socket = new Socket("127.0.0.1", port)) {
			OutputStream out = socket.getOutputStream();
			out.write(("GET " + rawPath + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n" + headers + "\r\n")
				.getBytes(StandardCharsets.US_ASCII));
			out.flush();
			InputStream in = socket.getInputStream();
			String raw = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
			int status = Integer.parseInt(raw.substring(9, 12));
			String body = raw.substring(raw.indexOf("\r\n\r\n") + 4);
			return new Response(status, body);
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/** Spans exported for the last request, once the server span (if any) has ended. */
	List<SpanData> spans() {
		// The server observation stops after the response is written: give it a moment
		long deadline = System.currentTimeMillis() + 1500;
		List<SpanData> finished;
		do {
			this.context.getBean(SdkTracerProvider.class).forceFlush().join(5, TimeUnit.SECONDS);
			finished = this.spans.getFinishedSpanItems();
			if (finished.stream().anyMatch((span) -> span.getKind() == SpanKind.SERVER)) {
				break;
			}
			sleep();
		}
		while (System.currentTimeMillis() < deadline);
		return finished;
	}

	/** Names of the observations started since the last request (call after spans()). */
	List<String> observations() {
		return List.copyOf(this.context.getBean(HealthIndicators.Recorder.class).started);
	}

	static List<SpanData> serverSpans(List<SpanData> spans) {
		return spans.stream().filter((span) -> span.getKind() == SpanKind.SERVER).toList();
	}

	static List<SpanData> roots(List<SpanData> spans) {
		return spans.stream().filter((span) -> !span.getParentSpanContext().isValid()).toList();
	}

	static long traces(List<SpanData> spans) {
		return spans.stream().map(SpanData::getTraceId).distinct().count();
	}

	static String describe(List<SpanData> spans) {
		return spans.stream()
			.map((span) -> span.getKind() + " '" + span.getName() + "' trace=" + span.getTraceId().substring(0, 8)
					+ (span.getParentSpanContext().isValid() ? "" : " ROOT"))
			.collect(Collectors.joining("\n  ", "  ", ""));
	}

	io.micrometer.observation.ObservationRegistry registry() {
		return this.context.getBean(io.micrometer.observation.ObservationRegistry.class);
	}

	Timer serverTimer(String uri) {
		return this.context.getBean(MeterRegistry.class).find("http.server.requests").tag("uri", uri).timer();
	}

	private static void sleep() {
		try {
			Thread.sleep(50);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
	}

	@Override
	public void close() {
		this.context.close();
	}

	record Response(int status, String body) {
	}

}
