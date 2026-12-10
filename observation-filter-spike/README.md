# Excluding URLs from HTTP observations: feasibility on Spring Boot 4.2

Can an `ObservationPredicate` keep chosen URLs (health checks, scrapes, internal pings) out
of HTTP server observations on both servlet and WebFlux? This spike answers that with code
reading, the upstream issue history and 38 tests against real servers.

Verified against Spring Boot 4.2.0, Spring Framework 7.1.0, Spring Security 7.2.0,
Micrometer 1.18.0, Micrometer Tracing 1.8.0, OpenTelemetry SDK 1.68.0, Tomcat 11.0.27 and
Reactor Netty 1.4.0. GitHub issue states were checked on 2026-12-10.

## Recommendation

**Implement now; don't wait for Spring. But for traces, don't use an `ObservationPredicate`.**

1. **Nothing upstream is scheduled.** Spring Framework declined to filter paths itself
   ([spring-framework#29210]). Spring Boot's issue ([spring-boot#34801]) is labelled
   blocked on [micrometer#4061], which Micrometer closed as not planned on 2026-09-09. Its
   team-meeting label has had no recorded outcome since 2026-10-14. Spring Boot declined
   its own PR ([spring-boot#36455]) while waiting for the same Micrometer issue. The Spring
   Security change that would help ([spring-security#12854]) has been open since March 2023.

2. **An `ObservationPredicate` works, but it creates a new problem.** Skipping the server
   observation works on both stacks (tests P2 and P5). But each excluded request then
   produces 2 orphan traces from Spring Security, and work done inside the request
   becomes more root traces.

   A guard predicate fixes the Security part:
   - On servlet, it always works.
   - On WebFlux, it works only with `spring.reactor.context-propagation=auto` (P3).

   Spans made with the OpenTelemetry API escape any predicate (P4). This repository's AWS
   SDK spans are made that way.

3. **A sampler-based design avoids all of that, and the spike tests it on both stacks:**
   - Mark the server span before it starts, using Micrometer Tracing's public
     `customizeExtractedSpan` hook.
   - Wrap Boot's `Sampler` to drop marked spans and their children.

   The whole trace goes, including Spring Security and OpenTelemetry API spans (S1–S3).
   Metrics are kept, and you can drop them separately with a `MeterFilter` on the `uri`
   route tag (S5). That tag is more precise than a raw path. Nothing depends on Micrometer's
   no-op semantics, which changed in Micrometer 1.16.0 and were reverted in 1.16.4.

4. **To drop every observation of an actuator request, use predicates with a request
   marker.** That means Spring Security, database calls and REST calls made by health
   indicators, metrics included (see [the next section](#goal-no-observations-at-all-for-actuator-requests)):
   - A filter marks the excluded request.
   - Context-propagation carries the mark wherever the observation context goes.
   - One predicate drops every observation made while the mark is present.

   It left nothing behind on servlet (main and management port) and on WebFlux with
   `spring.reactor.context-propagation=auto` (U1–U6).

5. **What to ship:**
   - Path patterns, shared by both stacks.
   - The request marker with its predicate, for "no observations".
   - Optionally, sampler mode for "no traces, keep metrics".

6. **Where to put it:** in its own auto-configuration, with its own property prefix (not
   `aws.otel.*` and not `management.observations.*`). It can then be moved out of this
   AWS starter, or deleted if Boot ships [spring-boot#34801].

If the goal is only "no actuator traces" and losing Spring Security spans everywhere is
acceptable, there is a no-code option. Run actuator on `management.server.port` and set
`management.observations.enable.spring.security=false` (test P12).

## Goal: no observations at all for actuator requests

The goal: an actuator request makes no observation at all. That covers the HTTP server
observation, Spring Security's, and whatever health indicators do: database calls and
REST calls. Metrics go too.

The test app's health check does all of these. Without exclusion it makes 7 observations
in one trace: the server, 4 for Spring Security, `jdbc.query` and `http.client.requests`.
The database call is an observation made on the calling thread, the way
datasource-micrometer does it. The REST calls go through Boot's instrumented `RestClient`
and `WebClient`.

### The predicate options

| Option | How it decides | Servlet | WebFlux (`auto`) | Management port | Other disabled observations |
|---|---|---|---|---|---|
| Path predicate alone | path of the server observation | everything except the server observation leaks, as orphan traces (P2) | same | nothing excluded | unaffected |
| Plus a guard for `spring.security.*` children | parent is the shared no-op | `jdbc.query` and `http.client.requests` leak | same, plus the `WebClient` call | not covered | unaffected |
| Plus a guard for all children (`*`) | parent is the shared no-op | none leak | none leak | **everything leaks**: no server observation, so no no-op parent | **drops C in A → B → C** (P9): the no-op is a singleton, so it can't say why it was skipped |
| **Request marker** (suppress mode) | a mark set by a filter and carried by context-propagation | **none leak**, error dispatch included | **none leak** | **none leak** | unaffected: only marked requests are touched |

Two options came up and were not built:

- **Treating a no-op at the root of the thread's scope stack as "excluded".** It is just
  as ambiguous as the `*` guard, and finds nothing on WebFlux without `auto`.
- **Reading the request from `RequestContextHolder`.** It works on the servlet request
  thread only. It also misses the management port, where Boot does not register
  `RequestContextFilter`.

### How the request marker works

- [`ObservationSuppression`](src/main/java/spike/ObservationSuppression.java) is a
  `ThreadLocal` mark. It is registered as a context-propagation `ThreadLocalAccessor`, so
  it travels wherever Micrometer's current observation travels.
- [`SuppressedObservationPredicate`](src/main/java/spike/SuppressedObservationPredicate.java)
  returns `false` while the mark is set. It ignores names and parents, so it does not
  depend on when each library sets its parent (Spring Security and `WebClient` on WebFlux
  set it after the predicates run).
- **Servlet:** [`ObservationSuppressionFilter`](src/main/java/spike/ObservationSuppressionFilter.java)
  at `HIGHEST_PRECEDENCE` sets the mark before `ServerHttpObservationFilter` runs, so the
  server observation is suppressed too. It also runs for ERROR dispatches, judged by the
  original URI, because Spring Security observes those and the observation filter does
  not. [`SuppressManagementContextConfiguration`](src/main/java/spike/SuppressManagementContextConfiguration.java)
  registers the same filter in the management child context.
- **WebFlux:** the server observation is made before any `WebFilter`, so
  `ReactivePathExclusionPredicate` handles that one.
  [`ObservationSuppressionWebFilter`](src/main/java/spike/ObservationSuppressionWebFilter.java)
  writes the mark into the Reactor context, ahead of Spring Security.

### Results

| # | Scenario | Result |
|---|---|---|
| U1 | Servlet `GET /actuator/health` | **0 observations, 0 spans**, no `http.server.requests` timer; `/hello` still one full trace |
| U2 | Servlet, excluded endpoint that throws (ERROR dispatch) | 0 observations |
| U3 | Servlet, separate management port | 0 observations |
| U4 | Servlet, health indicator that runs work on Boot's task executor | leaks (`async.work`) unless `spring.task.execution.propagate-context=true`; then 0 |
| U5 | WebFlux with `spring.reactor.context-propagation=auto` | **0 observations**: Spring Security, the blocking indicator on `boundedElastic`, and `WebClient` |
| U6 | WebFlux with the default `limited` | everything except the server observation leaks, as 4 orphan traces: predicates cannot read the Reactor context |

### Predicates only, without the filters?

Partly. On **WebFlux**, the filter adds no coverage in these tests. The path predicate plus
the guard on all children leaves nothing behind with `auto`, as does the marker. The
WebFilter only buys precision: other disabled observations keep their children.

On **servlet**, the request is already in Spring's `RequestContextHolder`:
`RequestContextFilter` sets it ahead of Spring Security on REQUEST, ASYNC and ERROR
dispatches, and `DispatcherServlet` sets it while endpoints and health indicators run.
[`RequestHolderObservationPredicate`](src/main/java/spike/RequestHolderObservationPredicate.java)
takes the request from there, decides on its path, and needs no filter of its own.

| Servlet case | Request-holder predicate | Guard on all children | Request marker (filters) |
|---|---|---|---|
| Main port | nothing leaks | nothing leaks | nothing leaks |
| ERROR dispatch | nothing leaks | Spring Security leaks | nothing leaks |
| Management port | **Spring Security leaks** (no `RequestContextFilter` there); indicators suppressed | everything leaks | nothing leaks |
| Executor thread, `propagate-context=true` | **leaks** (`RequestContextHolder` is not propagated) | suppressed | suppressed |
| Other disabled observations (A → B → C) | unaffected | C dropped | unaffected |

On servlet, the filters are needed only for Spring Security on a separate management port
and for work on executor threads (`PredicateOnlyTests`). If neither applies, the
request-holder predicate alone does the job. Propagating `RequestContextHolder` itself to
other threads is not a fix: work that outlives the request would read a request object
Tomcat has already recycled.

### What it needs, and what is left

- **WebFlux needs `spring.reactor.context-propagation=auto`.** No predicate can do this on
  WebFlux in `limited` mode (U6). `auto` is a JVM-wide Reactor hook and costs something on
  every operator; this was not measured.
- **Work handed to another thread needs context propagation.** Set
  `spring.task.execution.propagate-context=true` for Boot's executor, and use
  `ContextPropagatingTaskDecorator` or `ContextSnapshot` for your own executors (U4).
- **OpenTelemetry API spans are not observations.** This repository's AWS SDK spans are
  made that way, so they still escape. Because the mark is precise, the starter's AWS
  interceptor could check `ObservationSuppression.isActive()` and skip; this is untested.
- **WebFlux management port:** not tested.
- **A mark that leaks would silently suppress unrelated observations.** The filters
  restore the previous value in `finally`, and context-propagation restores values around
  each hop, but it stays a risk to keep covered by tests.
- **The other path-matching risks still apply:** prefix boundaries, crafted paths, and
  only the raw path being known. They are handled the same way, by `PathExclusions`.
- **Cost:** one `ThreadLocal` read per observation, and one path check per request.

## How it works, and why children are the hard part

| | Servlet | WebFlux |
|---|---|---|
| Where the observation is made | `ServerHttpObservationFilter`, a filter at `HIGHEST_PRECEDENCE + 1` | `HttpWebHandlerAdapter`, outside every `WebFilter` |
| What a predicate can see | `ServerRequestObservationContext`, carrier `HttpServletRequest` | reactive `ServerRequestObservationContext`, carrier `ServerHttpRequest` |
| Path to match | `getRequestURI()` minus `getContextPath()` | `getPath().pathWithinApplication()`, after base path and forwarded-prefix handling |
| Route template (`/orders/{id}`) | not known yet: the predicate runs before handler mapping | not known yet |
| What a skipped observation becomes | a shared no-op that still opens a scope, kept as a request attribute so async dispatches reuse it | the same no-op, put into the Reactor context |

**Children.** A predicate that returns `false` stops one observation, not the work under
it. Spring Security's filter chain observations are created next, with the no-op as their
parent. Micrometer Tracing finds no span on a no-op parent, so it starts a new trace.
[micrometer#3850] proposes making children of a no-op parent no-op too. Micrometer's
maintainers disagree: if only B is disabled in A → B → C, C should still be recorded.

**Why a plain Sampler is not enough.** Micrometer's OpenTelemetry bridge starts every span
with no name and no attributes (`spanBuilder("")`) and fills them in when the span stops. A
Sampler therefore sees neither the URL nor the name. A comment on [spring-boot#34801]
reaches the same conclusion. The receiver handler's `customizeExtractedSpan` runs before the server span
starts, and tags added there reach the Sampler as attributes. That is the hook sampler mode
uses.

## What the spike shows

Predicate mode (`ObservationPredicate`):

| # | Scenario | Servlet | WebFlux |
|---|---|---|---|
| P1 | Baseline `GET /actuator/health` | 1 trace: server span and 4 Security spans | same |
| P2 | Exclude `/actuator/**` | no server span and no `http.server.requests` timer, but **4 Security spans in 2 orphan root traces** | same |
| P3 | Plus the guard (`spring.security.`) | **0 spans**; `/hello` still one complete trace | **only with `spring.reactor.context-propagation=auto`**. With the default (`limited`), Security sets the parent *after* the predicates run, so they see `null` and the orphans remain |
| P4 | Excluded endpoint that does work: a child observation and an OpenTelemetry API span | both become orphan root traces. Guard on all children (`*`): the observation goes, **the OpenTelemetry API span still escapes** | same (with `auto`) |
| P5 | `server.servlet.context-path` / `spring.webflux.base-path` | stripped before matching | same |
| P6 | Crafted paths (`/actuator/../hello`, `..;`, `%2e%2e`, `%2f`) with the common `startsWith("/actuator")` predicate | 404/400: the router does not resolve `..`, so no other handler is reached, but the probes are invisible. With Spring Security: the firewall returns 400, with no server span | 404, same |
| P7 | The same crafted paths with the canonical-path rule | observed | observed |
| P8 | Separate management port | **no server observation at all** ([spring-boot#31811]); Security spans are orphans with a `null` parent, which the guard cannot tell from legitimate roots | not tested |
| P9 | A → B → C, with B disabled by property (unit test) | guard on all children drops C; prefix guard keeps it | n/a |
| P10 | Prefix boundary (unit test) | `startsWith("/health")` also hides `/healthcare/patients`; `PathPattern` does not | same |
| P11 | Reactor's automatic context propagation is JVM-wide | an earlier app context in the same JVM that set `auto` turned the guard on for a later `limited` one | — |
| P12 | Management port and `management.observations.enable.spring.security=false` | nothing traced for actuator; Security spans gone app-wide | not tested |

Sampler mode (mark the server span, wrap Boot's `Sampler`):

| # | Scenario | Servlet | WebFlux |
|---|---|---|---|
| S1 | Excluded `/actuator/health` | **0 spans**, Security included; `http.server.requests` timer kept | **0 spans with the default `limited` mode**: Security takes its parent from the Reactor context, which holds the real, unsampled observation |
| S2 | Excluded `/internal/ping` with a child observation and an OpenTelemetry API span | **0 spans** | 0 spans with `auto`. With `limited`, the two app spans are separate roots, but they are separate roots for *non-excluded* requests too in that mode |
| S3 | Upstream sent `traceparent` with sampled=1 | still dropped | — |
| S4 | Boot's sampler set to `always_on` (not parent-based) | children still dropped (the wrapper drops children of a local unsampled parent) | — |
| S5 | `MeterFilter` denying `uri=/actuator/health` | timer gone; `/hello` timer kept | — |
| S6 | Separate management port | not helped: no server observation exists to mark | — |

## Risks, complications and mitigations

Both designs:

| Risk | Severity | Mitigation |
|---|---|---|
| **Excluding more than intended** through prefix matching | Medium | `PathPattern` segment matching (`/actuator/**`) (P10) |
| **Hiding traffic with crafted paths** | Low in Boot 4.2: MVC only supports `PathPatternParser` and routes on the same raw path, and Security's firewall rejects (P6) | Fail open: only a canonical path (unreserved characters, no `.`, `..` or empty segments) is ever excluded (P7) |
| **Only the raw path is known**: matching happens before routing, so "exclude this `@GetMapping`" is impossible | Inherent | Path patterns against the path within the application. Include `spring.mvc.servlet.path` if it is set. For metrics, the `MeterFilter` sees the route template |
| **Observation name is not stable**: configurable, and `http.server.request.duration` with OpenTelemetry semantic conventions | Medium | Match on the context type, never the name |
| **Management port** ([spring-boot#31811]): no server observation exists there, and Security spans have a `null` parent | Medium | Config-only option (P12). Untested: also drop `spring.security.filterchains` and `spring.security.http.*` observations with a `null` parent, servlet only |
| **A future Boot property** ([spring-boot#34801]) | Low | Own property prefix; deprecate in favour of Boot's |
| **Bean cycles**, as reported on [spring-boot#36455] | Low | Depend only on properties, `Tracer` and `Propagator` |

Predicate mode only:

| Risk | Severity | Mitigation | What remains |
|---|---|---|---|
| **Orphan traces from Spring Security**: 2 extra root traces per excluded request, so a probe every 10 s adds about 17k traces a day per instance | High | Guard: drop `spring.security.*` observations whose parent is the no-op | WebFlux needs `context-propagation=auto` (P3, P11) |
| **Work inside an excluded request becomes root traces**: health indicators calling a database, HTTP or AWS | Medium | A cascade to all children (`*`) catches observations, but also drops C in A → B → C (P9) | OpenTelemetry API spans, which includes this repository's AWS SDK spans, cannot be stopped (P4) |
| **Relies on a skipped observation still opening a scope.** Micrometer changed this in 1.16.0 ([micrometer#6700]) and reverted it in 1.16.4 ([micrometer#7251]) | Medium | Run these tests on every Boot, Micrometer or Security upgrade | — |
| **Metrics, traces and log correlation all go together**; an incoming `traceparent` is not continued | Inherent | Use only for endpoints where none of these are wanted | — |

Sampler mode only:

| Risk | Severity | Mitigation |
|---|---|---|
| **Replaces Boot's `PropagatingReceiverTracingObservationHandler` bean**: Boot backs off with `@ConditionalOnMissingBean`. An app or library defining its own would conflict | Medium | `@AutoConfiguration(before = MicrometerTracingAutoConfiguration.class)` and back off if one exists. Excluded requests are then traced, which fails open |
| **Relies on Micrometer's OpenTelemetry bridge passing builder tags as attributes at start** (`OtelSpanBuilder.start`) | Low | Public hook, covered by S1–S4; run the tests on upgrades |
| **Downstream calls get `sampled=0`**, so parent-based services drop their spans for those calls | Low for probes | Document it; exclude only endpoints whose downstream traces are not wanted |
| **Excluded requests still cost an observation** and an unexported span; logs carry trace ids that are not exported | Low | — |
| **OpenTelemetry bridge only**; Brave needs its own sampler | n/a here | This starter is OpenTelemetry only |
| **WebFlux `limited` mode**: app spans in controllers are not linked to the request even when it is not excluded | Pre-existing | `spring.reactor.context-propagation=auto` |

## The code

- [`PathExclusions`](src/main/java/spike/PathExclusions.java) uses compiled `PathPattern`s
  and only excludes canonical paths.
- [`ServletPathExclusionPredicate`](src/main/java/spike/ServletPathExclusionPredicate.java)
  and [`ReactivePathExclusionPredicate`](src/main/java/spike/ReactivePathExclusionPredicate.java)
  are separate classes, each registered with `@ConditionalOnWebApplication`, so neither
  stack's types are loaded on the other.
- Sampler mode:
  [`PathMarkingReceiverTracingObservationHandler`](src/main/java/spike/PathMarkingReceiverTracingObservationHandler.java)
  and [`ExcludedPathSampler`](src/main/java/spike/ExcludedPathSampler.java). The sampler
  wraps Boot's own `Sampler` through a `BeanPostProcessor`, so Boot's sampler properties
  still apply.
- Predicate mode:
  [`NoopParentObservationPredicate`](src/main/java/spike/NoopParentObservationPredicate.java),
  the child guard, limited to name prefixes.
- [`PathExclusionConfiguration`](src/main/java/spike/PathExclusionConfiguration.java) wires
  it up. Properties (spike names): `spike.observations.exclude-paths`,
  `spike.observations.mode` (`predicate`, `holder`, `suppress` or `sampler`) and
  `spike.observations.suppress-children-of-skipped`.
- Suppress mode: see [How the request marker works](#how-the-request-marker-works).
- Holder mode (servlet, predicate only):
  [`RequestHolderObservationPredicate`](src/main/java/spike/RequestHolderObservationPredicate.java).

Two things would help upstream; both are suggestions, and nothing has been posted:

- Add these findings to [spring-boot#34801], in particular that `customizeExtractedSpan`
  lets a Sampler decide.
- Ask Spring Security to set the parent before predicates run in
  `ObservationWebFilterChainDecorator`. It calls `.parentObservation(...)` after
  `createNotStarted`, which is why the WebFlux guard needs `auto` mode.

Revisit and delete this code when Boot ships [spring-boot#34801].

## Running the spike

```sh
mvn test
```

The tests print each request's spans, for example:

```
[servlet] excluded /actuator/health, no child guard:
  INTERNAL 'authorize request' trace=9067222b
  INTERNAL 'security filterchain before' trace=9067222b ROOT
  INTERNAL 'secured request' trace=9067222b
  INTERNAL 'security filterchain after' trace=ff0b456f ROOT
```

## Sources

- [spring-framework#29210]: path-prefix filtering in the framework filters, declined (2023-04-24)
- [spring-boot#34801]: property to disable HTTP observations for actuator endpoints, open, blocked, for: team-meeting
- [spring-boot#36455]: built-in actuator predicate, declined (2025-05-07)
- [micrometer#4061]: cancelling an observation, closed as not planned (2026-09-09)
- [micrometer#3850]: child no-op if the parent is no-op, open
- [micrometer#3678]: parent visible to predicates, done in 1.12.0
- [spring-security#12854]: request in Security observation contexts, open
- [spring-boot#31811]: servlet filters not applied to the management context, open
- [spring-boot#34802]: `management.observations.enable.*`, done in 3.2.0
- [spring-boot#34400]: ignoring routes from sampling, closed as not planned
- [micrometer#6700], [micrometer#7251]: no-op observation semantics changed in 1.16.0 and reverted in 1.16.4

[spring-framework#29210]: https://github.com/spring-projects/spring-framework/issues/29210
[spring-boot#34801]: https://github.com/spring-projects/spring-boot/issues/34801
[spring-boot#36455]: https://github.com/spring-projects/spring-boot/pull/36455
[micrometer#4061]: https://github.com/micrometer-metrics/micrometer/issues/4061
[micrometer#3850]: https://github.com/micrometer-metrics/micrometer/issues/3850
[micrometer#3678]: https://github.com/micrometer-metrics/micrometer/issues/3678
[spring-security#12854]: https://github.com/spring-projects/spring-security/issues/12854
[spring-boot#31811]: https://github.com/spring-projects/spring-boot/issues/31811
[spring-boot#34802]: https://github.com/spring-projects/spring-boot/issues/34802
[spring-boot#34400]: https://github.com/spring-projects/spring-boot/issues/34400
[micrometer#6700]: https://github.com/micrometer-metrics/micrometer/pull/6700
[micrometer#7251]: https://github.com/micrometer-metrics/micrometer/pull/7251
