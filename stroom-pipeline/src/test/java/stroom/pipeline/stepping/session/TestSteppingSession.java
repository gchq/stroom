/*
 * Copyright 2016-2025 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.pipeline.stepping.session;

import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.StepType;
import stroom.pipeline.shared.stepping.SteppingFilterSettings;
import stroom.pipeline.stepping.capture.CapturePartRange;
import stroom.pipeline.stepping.capture.StreamSweep;
import stroom.pipeline.stepping.fingerprint.ElementFingerprints;
import stroom.pipeline.stepping.read.SessionStepResolver;
import stroom.pipeline.stepping.read.SessionStepResolver.SessionStepResult;
import stroom.pipeline.stepping.read.StoreStepResolver;
import stroom.pipeline.stepping.store.CapturedData;
import stroom.pipeline.stepping.store.CapturedElementData;
import stroom.pipeline.stepping.store.StepDataStore;
import stroom.pipeline.stepping.store.StepDataStoreException;
import stroom.pipeline.stepping.store.SteppingConfig;
import stroom.util.shared.ElementId;
import stroom.util.shared.OutputState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSteppingSession {

    private static final ElementId E1 = new ElementId("e1");
    private static final String FP = "fp1";
    private static final ElementFingerprints FINGERPRINTS =
            new ElementFingerprints(Map.of("e1", FP), Map.of("e1", FP));

    private final SessionStepResolver resolver = new SessionStepResolver(new StoreStepResolver());

    private CapturedElementData ed(final String output) {
        return new CapturedElementData(null, CapturedData.text(output), false, false, true, null);
    }

    /**
     * A pre-populated, (optionally) completed sweep for {@code records} records (0-based) of one stream.
     */
    private StreamSweep sweptStream(final Path dir, final long metaId, final int records, final boolean complete) {
        final StepDataStore store = new StepDataStore(dir.resolve(String.valueOf(metaId)), new SteppingConfig());
        final StreamSweep sweep = new StreamSweep(metaId, store);
        for (int r = 0; r < records; r++) {
            final StepLocation loc = new StepLocation((long) metaId, 0L, (long) r);
            store.putRecord(loc, List.of(new StepDataStore.ElementRecord(E1, FP, ed("m" + metaId + "r" + r))));
            // As the real capture does: signal the sweep after committing each record, so the sweep's captured
            // range (which navigation is bounded by) tracks the store.
            sweep.recordCaptured(loc);
        }
        if (complete) {
            sweep.markFullyCaptured();
        }
        return sweep;
    }

    private SteppingSession session(final List<Long> order,
                                    final Map<Long, StreamSweep> sweeps,
                                    final AtomicInteger launchCount) {
        final SteppingSession.SweepLauncher launcher = (metaId, request, fp, priorSweeps, running) -> {
            launchCount.incrementAndGet();
            runningSeen.add(running);
            return sweeps.get(metaId);
        };
        return new SteppingSession(
                "session",
                order,
                launcher,
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());
    }

    private PipelineStepRequest req(final StepType type, final StepLocation ref) {
        return PipelineStepRequest.builder().stepType(type).stepLocation(ref).build();
    }

    @Test
    void testSweepForIsLazyAndCached() {
        final AtomicInteger launches = new AtomicInteger();
        final StreamSweep s10 = new StreamSweep(10L, null);
        final SteppingSession session = session(List.of(10L, 20L), Map.of(10L, s10), launches);

        assertThat(session.sweepFor(10L, req(StepType.FIRST, null), FINGERPRINTS)).isSameAs(s10);
        assertThat(session.sweepFor(10L, req(StepType.FIRST, null), FINGERPRINTS)).isSameAs(s10);
        assertThat(launches.get()).isEqualTo(1);
        assertThat(session.getOwnedSweeps()).containsExactly(s10);
    }

    // --- materialisations: a registry of running producers, not a cache -------------------------
    //
    // A materialisation's results live in the store, and the store answers a repeated demand by coverage -
    // so the session keeps NO identity cache of on-demand sweeps. (The previous design cached them by a key
    // built from the step and its filters, and that key was wrong twice: once serving another record's
    // sweep, once serving an unfiltered sweep to a filtered step. A cache whose key must encode "what the
    // step meant" is a bug factory the store-as-cache model does not have.) What the session does track is
    // which producers are RUNNING, handing them to the launcher so a step can attach to a producer already
    // making its records instead of double-launching.

    private static final StepLocation RECORD_0 = new StepLocation(10L, 0L, 0L);

    /** What the launcher saw on each call, so tests can assert what the session handed it. */
    private final List<List<StreamSweep>> runningSeen = new ArrayList<>();

    private SteppingSession onDemandSession(final AtomicInteger launchCount, final boolean completeOnLaunch) {
        return new SteppingSession(
                "session",
                List.of(10L, 20L),
                (metaId, request, fp, priorSweeps, running) -> {
                    launchCount.incrementAndGet();
                    runningSeen.add(running);
                    final StreamSweep sweep = new StreamSweep(metaId, null);
                    sweep.markOnDemand();
                    if (completeOnLaunch) {
                        sweep.markFullyCaptured();
                    }
                    return sweep;
                },
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());
    }

    private PipelineStepRequest onDemandReq() {
        return PipelineStepRequest.builder()
                .stepType(StepType.REFRESH)
                .stepLocation(RECORD_0)
                .build();
    }

    @Test
    void testMaterialisationsAreNeverIdentityCached() {
        // Every on-demand sweepFor consults the launcher; deduplication is the launcher's job, answered from
        // the store's coverage and the running list - not from a session cache whose key would have to
        // encode what the step meant.
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session = onDemandSession(launches, true);

        final StreamSweep first = session.sweepFor(10L, onDemandReq(), FINGERPRINTS);
        final StreamSweep second = session.sweepFor(10L, onDemandReq(), FINGERPRINTS);

        assertThat(launches.get()).as("the launcher was consulted both times").isEqualTo(2);
        assertThat(second).isNotSameAs(first);
    }

    @Test
    void testARunningMaterialisationIsHandedToTheLauncher() {
        // The attach path: while a producer runs, the launcher must know about it, or a second step wanting
        // the same records would double-launch.
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session = onDemandSession(launches, false);

        final StreamSweep first = session.sweepFor(10L, onDemandReq(), FINGERPRINTS);
        session.sweepFor(10L, onDemandReq(), FINGERPRINTS);

        assertThat(runningSeen.get(0)).as("nothing was running before the first launch").isEmpty();
        assertThat(runningSeen.get(1)).as("the first producer, still running, was offered to the second")
                .containsExactly(first);
    }

    @Test
    void testAFinishedMaterialisationLeavesTheRegistry() {
        // Its results are in the store, which is the only cache of them; a dead producer offered to the
        // launcher would add nothing and keep its error (if any) alive.
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session = onDemandSession(launches, false);

        final StreamSweep first = session.sweepFor(10L, onDemandReq(), FINGERPRINTS);
        first.markFullyCaptured();
        session.sweepFor(10L, onDemandReq(), FINGERPRINTS);

        assertThat(runningSeen.get(1)).as("the finished producer is no longer offered").isEmpty();
    }

    @Test
    void testARunningMaterialisationIsAbandonedWithItsConfig() {
        // An edit makes an in-flight materialisation under the old signature pointless - nothing will read
        // its output - so it is stopped and dropped exactly as an in-flight sweep is.
        final AtomicInteger launches = new AtomicInteger();
        final List<StreamSweep> terminated = new ArrayList<>();
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L),
                (metaId, request, fp, priorSweeps, running) -> {
                    launches.incrementAndGet();
                    runningSeen.add(running);
                    final StreamSweep sweep = new StreamSweep(metaId, null);
                    sweep.markOnDemand();
                    return sweep;
                },
                s -> {
                },
                terminated::add,
                new SteppingConfig().getMaxSweptStreamsPerSession());

        final StreamSweep underOldCode = session.sweepFor(10L, onDemandReq(), FINGERPRINTS);
        session.sweepFor(10L, onDemandReq(),
                new ElementFingerprints(Map.of("e1", "edited"), Map.of("e1", "edited")));

        assertThat(terminated).as("the old-code producer was abandoned").containsExactly(underOldCode);
        assertThat(runningSeen.get(1)).as("and not offered to the new-code step").isEmpty();
    }

    // --- abandonment: only when the edit invalidates everything the capture is producing ----------

    private static final ElementFingerprints TWO_ELEMENTS = new ElementFingerprints(
            Map.of("parser", "p1", "xslt", "x1"),
            Map.of("parser", "p1", "xslt", "p1x1"));
    /** An edit to the downstream XSLT: the parser's cumulative fingerprint is untouched. */
    private static final ElementFingerprints XSLT_EDITED = new ElementFingerprints(
            Map.of("parser", "p1", "xslt", "x2"),
            Map.of("parser", "p1", "xslt", "p1x2"));
    /** An edit to the parser: cumulative fingerprints fold in everything upstream, so both change. */
    private static final ElementFingerprints PARSER_EDITED = new ElementFingerprints(
            Map.of("parser", "p2", "xslt", "x1"),
            Map.of("parser", "p2", "xslt", "p2x1"));

    private SteppingSession abandonmentSession(final StreamSweep inFlight,
                                               final List<StreamSweep> terminated,
                                               final List<List<StreamSweep>> priorSeen) {
        return new SteppingSession(
                "session",
                List.of(10L),
                (metaId, request, fp, priorSweeps, running) -> {
                    priorSeen.add(priorSweeps);
                    return inFlight;
                },
                s -> {
                },
                terminated::add,
                new SteppingConfig().getMaxSweptStreamsPerSession());
    }

    @Test
    void testADownstreamEditKeepsTheInFlightCapture() {
        // Scenario C. The capture is writing the parser's output under a fingerprint the edit does not
        // change, so its remaining work is exactly the feed the edited element will be replayed from -
        // and its pre-edit downstream chunks are what makes reverting free. Killing it re-parsed the
        // stream from record 0.
        final List<StreamSweep> terminated = new ArrayList<>();
        final List<List<StreamSweep>> priorSeen = new ArrayList<>();
        final StreamSweep inFlight = new StreamSweep(10L, null, TWO_ELEMENTS);
        final SteppingSession session = abandonmentSession(inFlight, terminated, priorSeen);

        session.sweepFor(10L, req(StepType.FIRST, null), TWO_ELEMENTS);
        session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), XSLT_EDITED);

        assertThat(terminated).as("the running capture was kept").isEmpty();
        assertThat(priorSeen.get(1)).as("and offered to the edited step to wait on").containsExactly(inFlight);
    }

    @Test
    void testAnEditAboveTheRecordBoundaryAbandonsTheInFlightCapture() {
        // NEGATIVE CONTROL for the test above. A parser edit re-keys every element (a cumulative fingerprint
        // folds in everything upstream), so nothing the capture goes on to write is addressed by the new
        // configuration at all - letting it run would read a whole stream for nobody.
        final List<StreamSweep> terminated = new ArrayList<>();
        final List<List<StreamSweep>> priorSeen = new ArrayList<>();
        final StreamSweep inFlight = new StreamSweep(10L, null, TWO_ELEMENTS);
        final SteppingSession session = abandonmentSession(inFlight, terminated, priorSeen);

        session.sweepFor(10L, req(StepType.FIRST, null), TWO_ELEMENTS);
        session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), PARSER_EDITED);

        assertThat(terminated).as("the superseded capture was abandoned").containsExactly(inFlight);
        assertThat(priorSeen.get(1)).as("and dropped from the cache, not merely stopped").isEmpty();
    }

    @Test
    void testACompletedCaptureIsNeverAbandoned() {
        // Even a parser edit leaves a COMPLETED capture alone: it is doing no further work, and its chunks
        // are what a revert is served from.
        final List<StreamSweep> terminated = new ArrayList<>();
        final List<List<StreamSweep>> priorSeen = new ArrayList<>();
        final StreamSweep completed = new StreamSweep(10L, null, TWO_ELEMENTS);
        completed.markFullyCaptured();
        final SteppingSession session = abandonmentSession(completed, terminated, priorSeen);

        session.sweepFor(10L, req(StepType.FIRST, null), TWO_ELEMENTS);
        session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), PARSER_EDITED);

        assertThat(terminated).isEmpty();
        assertThat(priorSeen.get(1)).containsExactly(completed);
    }

    @Test
    void testACaptureWithNoKnownConfigIsAbandoned() {
        // It cannot be judged, so it is treated as superseded: stopping work that might have been useful
        // costs time, whereas keeping work that is genuinely dead costs the whole stream twice over.
        final List<StreamSweep> terminated = new ArrayList<>();
        final List<List<StreamSweep>> priorSeen = new ArrayList<>();
        final StreamSweep inFlight = new StreamSweep(10L, null);
        final SteppingSession session = abandonmentSession(inFlight, terminated, priorSeen);

        session.sweepFor(10L, req(StepType.FIRST, null), TWO_ELEMENTS);
        session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), XSLT_EDITED);

        assertThat(terminated).containsExactly(inFlight);
    }

    @Test
    void testACacheKeyedSweepIsOwnedButNeverServed() {
        // A backbone: the session must OWN it (terminate on close, offer it to the launcher as prior work,
        // count it against the cap) while the resolver must get a wait handle, never the backbone itself -
        // it holds only boundary IO, so serving a step from it would render every other pane blank.
        final AtomicInteger launches = new AtomicInteger();
        final List<List<StreamSweep>> priorSeen = new ArrayList<>();
        final StreamSweep backbone = new StreamSweep(10L, null, TWO_ELEMENTS);
        backbone.setCacheKey("backbone:p1");
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L),
                (metaId, request, fp, priorSweeps, running) -> {
                    launches.incrementAndGet();
                    priorSeen.add(priorSweeps);
                    // First consultation launches the backbone; later ones wait on the one the session owns.
                    return priorSweeps.isEmpty() ? backbone : StreamSweep.waitingOn(priorSweeps.getFirst());
                },
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());

        final StreamSweep first = session.sweepFor(10L, req(StepType.FIRST, null), TWO_ELEMENTS);
        final StreamSweep second = session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), TWO_ELEMENTS);

        assertThat(first.isWaitHandle()).as("the resolver never receives the backbone itself").isTrue();
        assertThat(second.isWaitHandle()).isTrue();
        assertThat(launches.get()).as("no step lookup ever hits the backbone's cache entry").isEqualTo(2);
        assertThat(priorSeen.get(1)).as("but the session owns it and offers it as prior work")
                .containsExactly(backbone);
        assertThat(session.getOwnedSweeps()).as("and will terminate it on close").containsExactly(backbone);
    }

    @Test
    void testEveryPartRangeOfABackboneIsOwned() {
        // A backbone that started at a later part is joined by a range of earlier parts when a step needs
        // them. Both are ranges of the same family under the same boundary code; the session must own and
        // offer both, not let the second replace the first in its cache.
        final List<List<StreamSweep>> priorSeen = new ArrayList<>();
        final StreamSweep tail = new StreamSweep(10L, null, TWO_ELEMENTS);
        tail.markBackbone("backbone:p1", CapturePartRange.fromPart(29));
        final StreamSweep earlier = new StreamSweep(10L, null, TWO_ELEMENTS);
        earlier.markBackbone("backbone:p1", new CapturePartRange(28, 28));
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L),
                (metaId, request, fp, priorSweeps, running) -> {
                    priorSeen.add(priorSweeps);
                    return switch (priorSweeps.size()) {
                        case 0 -> tail;
                        case 1 -> earlier;
                        default -> StreamSweep.waitingOn(priorSweeps.getFirst());
                    };
                },
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());

        session.sweepFor(10L, req(StepType.REFRESH, new StepLocation(10L, 29L, 0L)), TWO_ELEMENTS);
        session.sweepFor(10L, req(StepType.BACKWARD, new StepLocation(10L, 29L, 0L)), TWO_ELEMENTS);
        final StreamSweep third = session.sweepFor(10L, req(StepType.BACKWARD, new StepLocation(10L, 29L, 0L)),
                TWO_ELEMENTS);

        assertThat(third.isWaitHandle()).isTrue();
        assertThat(priorSeen.get(2)).as("both ranges are offered as prior work")
                .containsExactlyInAnyOrder(tail, earlier);
        assertThat(session.getOwnedSweeps()).as("and both are terminated on close")
                .containsExactlyInAnyOrder(tail, earlier);
    }

    @Test
    void testADownstreamEditKeepsTheBackbone() {
        // The whole point of the backbone: an edit below the boundary shares the boundary fingerprints, so
        // stillProduces keeps the in-flight backbone running - its output is the edited element's feed.
        final List<StreamSweep> terminated = new ArrayList<>();
        final List<List<StreamSweep>> priorSeen = new ArrayList<>();
        final StreamSweep backbone = new StreamSweep(10L, null, TWO_ELEMENTS);
        backbone.setCacheKey("backbone:p1");
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L),
                (metaId, request, fp, priorSweeps, running) -> {
                    priorSeen.add(priorSweeps);
                    return priorSweeps.isEmpty() ? backbone : StreamSweep.waitingOn(priorSweeps.getFirst());
                },
                s -> {
                },
                terminated::add,
                new SteppingConfig().getMaxSweptStreamsPerSession());

        session.sweepFor(10L, req(StepType.FIRST, null), TWO_ELEMENTS);
        session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), XSLT_EDITED);

        assertThat(terminated).as("the running backbone survives the downstream edit").isEmpty();
        assertThat(priorSeen.get(1)).containsExactly(backbone);
    }

    @Test
    void testAWaitHandleIsNeverCached() {
        // A handle serves nothing, so caching one would mean every later poll got it back and the step could
        // never be re-planned against the records that arrived in the meantime.
        final AtomicInteger launches = new AtomicInteger();
        final StreamSweep producer = new StreamSweep(10L, null, TWO_ELEMENTS);
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L),
                (metaId, request, fp, priorSweeps, running) -> {
                    launches.incrementAndGet();
                    return StreamSweep.waitingOn(producer);
                },
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());

        final StreamSweep first = session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), TWO_ELEMENTS);
        final StreamSweep second = session.sweepFor(10L, req(StepType.REFRESH, RECORD_0), TWO_ELEMENTS);

        assertThat(first.isWaitHandle()).isTrue();
        assertThat(launches.get()).as("the launcher was consulted both times").isEqualTo(2);
        assertThat(second).isNotSameAs(first);
        assertThat(session.getOwnedSweeps()).as("a handle owns nothing, so there is nothing to terminate")
                .isEmpty();
    }

    @Test
    void testAWaitHandleServesNothingButCarriesItsProducersProgress(@TempDir final Path dir) {
        final StreamSweep producer = sweptStream(dir, 10L, 3, false);
        final StreamSweep handle = StreamSweep.waitingOn(producer);

        assertThat(handle.coverage().parts()).as("nothing is servable through a handle").isEmpty();
        assertThat(handle.coverage().holds(0, 0)).isFalse();
        assertThat(handle.coverage().isExtentFinal()).isFalse();
        // ...but the producer's progress is exactly what it is for.
        assertThat(handle.getVersion()).isEqualTo(producer.getVersion());
        assertThat(handle.hasEnded()).isFalse();
        producer.markFullyCaptured();
        assertThat(handle.hasEnded()).isTrue();
    }

    @Test
    void testResolvingThroughAWaitHandleRePlansOnceTheProducerFinishes(@TempDir final Path dir) {
        // The resolver must not read "handle served nothing, producer complete" as "this stream has no such
        // record" - the handle never searched anything. It has to go round again, which is when the launcher
        // plans against the records that have now landed.
        // A real (empty) store: a handle carries its producer's store, and the resolver reads through it.
        final StreamSweep producer = new StreamSweep(
                10L, new StepDataStore(dir.resolve("producer"), new SteppingConfig()), TWO_ELEMENTS);
        producer.markFullyCaptured();
        final StreamSweep swept = sweptStream(dir, 10L, 3, true);
        final AtomicInteger calls = new AtomicInteger();
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L),
                (metaId, request, fp, priorSweeps, running) ->
                        // First poll: nothing can be planned yet, so wait on the completed producer.
                        // Second: the records are there, serve them.
                        calls.getAndIncrement() == 0 ? StreamSweep.waitingOn(producer) : swept,
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.REFRESH, new StepLocation(10L, 0L, 1L)), FINGERPRINTS, 5_000);

        assertThat(calls.get()).as("it went round again rather than concluding").isEqualTo(2);
        assertThat(result.foundRecord()).isTrue();
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(10L, 0L, 1L));
    }

    @Test
    void testAFullSweepIsReusedWhateverTheStepLooksLike() {
        // The signature cache is for stream-capturing sweeps only, and filters are no part of it: a full
        // sweep captures every record whatever the filter, so a filtered step under the same code must be
        // served from the sweep already taken.
        final AtomicInteger launches = new AtomicInteger();
        final StreamSweep full = new StreamSweep(10L, null);
        final SteppingSession session = session(List.of(10L, 20L), Map.of(10L, full), launches);

        final PipelineStepRequest filtered = PipelineStepRequest.builder()
                .stepType(StepType.FORWARD)
                .stepLocation(RECORD_0)
                .stepFilterMap(Map.of("e1",
                        new SteppingFilterSettings(null, OutputState.NOT_EMPTY, List.of())))
                .build();

        assertThat(session.sweepFor(10L, onDemandReq(), FINGERPRINTS)).isSameAs(full);
        assertThat(session.sweepFor(10L, filtered, FINGERPRINTS)).isSameAs(full);
        assertThat(launches.get()).as("neither step launched anything").isEqualTo(1);
    }

    @Test
    void testOwnedSweepsIncludeRunningMaterialisations() {
        // Terminate must reach every producer; a materialisation missing from this list would keep running
        // after the session closed.
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session = onDemandSession(launches, false);

        final StreamSweep materialisation = session.sweepFor(10L, onDemandReq(), FINGERPRINTS);

        assertThat(session.getOwnedSweeps()).contains(materialisation);
    }

    @Test
    void testNeighbourNavigation() {
        final SteppingSession session = session(List.of(10L, 20L, 30L), Map.of(), new AtomicInteger());
        assertThat(session.firstStreamId()).hasValue(10L);
        assertThat(session.lastStreamId()).hasValue(30L);
        assertThat(session.nextStreamId(20L)).hasValue(30L);
        assertThat(session.nextStreamId(30L)).isEmpty();
        assertThat(session.prevStreamId(20L)).hasValue(10L);
        assertThat(session.prevStreamId(10L)).isEmpty();
    }

    @Test
    void testResolveFirstOnlySweepsFirstStream(@TempDir final Path dir) {
        final AtomicInteger launches = new AtomicInteger();
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, sweptStream(dir, 20L, 2, true));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, launches);

        // Long.MAX_VALUE means "wait as long as it takes" - a wrapped (overflowed) deadline would land in
        // the past and abandon every step immediately, so this doubles as the saturation pin.
        final SessionStepResult result =
                resolver.resolve(session, req(StepType.FIRST, null), FINGERPRINTS, Long.MAX_VALUE);
        assertThat(result.foundRecord()).isTrue();
        assertThat(result.complete()).isTrue();
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(10L, 0L, 0L));
        assertThat(result.stepData().getElementMap().get("e1").getOutput()).isEqualTo("m10r0");
        // Only the first stream was swept.
        assertThat(launches.get()).isEqualTo(1);
    }

    @Test
    void testACompletedMaterialisationWithNoMatchRePlansRatherThanCrossing(@TempDir final Path dir) {
        // The windowed filtered scan: each launch materialises one window of records and completes. A
        // window with no match says nothing about the rest of the stream, so the resolver must ask the
        // launcher for the next window - crossing into the next stream would step over records no scan
        // has evaluated, and they would never be reachable again.
        final StepDataStore store = new StepDataStore(dir.resolve("10"), new SteppingConfig());
        // Records 1 and 2 (the first window) do not satisfy an output NOT_EMPTY filter; record 3 (the
        // second window) does.
        for (int r = 1; r <= 3; r++) {
            store.putRecord(new StepLocation(10L, 0L, (long) r), List.of(new StepDataStore.ElementRecord(
                    E1, FP,
                    new CapturedElementData(null, CapturedData.text("r" + r), false, false, r == 3, null))));
        }
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L, 20L),
                (metaId, request, fp, priorSweeps, running) -> {
                    assertThat(metaId).as("the resolver re-plans this stream, it does not cross").isEqualTo(10L);
                    final StreamSweep window = new StreamSweep(10L, store);
                    window.markOnDemand();
                    if (launches.incrementAndGet() == 1) {
                        window.recordCaptured(new StepLocation(10L, 0L, 1L));
                        window.recordCaptured(new StepLocation(10L, 0L, 2L));
                    } else {
                        window.recordCaptured(new StepLocation(10L, 0L, 3L));
                    }
                    window.markFullyCaptured();
                    return window;
                },
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());

        final PipelineStepRequest request = PipelineStepRequest.builder()
                .stepType(StepType.FORWARD)
                .stepLocation(new StepLocation(10L, 0L, 0L))
                .stepFilterMap(Map.of("e1",
                        new SteppingFilterSettings(null, OutputState.NOT_EMPTY, List.of())))
                .build();
        final SessionStepResult result = resolver.resolve(session, request, FINGERPRINTS, 5_000);

        assertThat(result.foundLocation())
                .as("the match in the second window is found in THIS stream")
                .isEqualTo(new StepLocation(10L, 0L, 3L));
        assertThat(launches.get()).as("one launch per window").isEqualTo(2);
    }

    @Test
    void testForwardCrossesToNextStream(@TempDir final Path dir) {
        final AtomicInteger launches = new AtomicInteger();
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, sweptStream(dir, 20L, 2, true));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, launches);

        // Forward off the end of stream 10 (last record index 2) lands on the first record of stream 20.
        final SessionStepResult result = resolver.resolve(
                session, req(StepType.FORWARD, new StepLocation(10L, 0L, 2L)), FINGERPRINTS, 5_000);
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(20L, 0L, 0L));
        assertThat(launches.get()).isEqualTo(2);
    }

    @Test
    void testTheNextStreamIsPlannedForTheStepThatLandsThere(@TempDir final Path dir) {
        // Regression (#6208). After crossing, the resolver looks for the neighbour's FIRST (or LAST) record,
        // so that is what the launcher must plan for - not the original step, whose reference is in the
        // stream it crossed from and names nothing in this one.
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, sweptStream(dir, 20L, 2, true));
        final Map<Long, PipelineStepRequest> planned = new HashMap<>();
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L, 20L),
                (metaId, request, fp, priorSweeps, running) -> {
                    planned.put(metaId, request);
                    return sweeps.get(metaId);
                },
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());

        resolver.resolve(session, req(StepType.FORWARD, new StepLocation(10L, 0L, 2L)), FINGERPRINTS, 5_000);

        assertThat(planned.get(10L).getStepType()).isEqualTo(StepType.FORWARD);
        assertThat(planned.get(20L).getStepType()).isEqualTo(StepType.FIRST);
        assertThat(planned.get(20L).getStepLocation()).isNull();
    }

    @Test
    void testBackwardCrossesToPreviousStream(@TempDir final Path dir) {
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, sweptStream(dir, 20L, 2, true));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, new AtomicInteger());

        // Backward off the start of stream 20 lands on the last record of stream 10.
        final SessionStepResult result = resolver.resolve(
                session, req(StepType.BACKWARD, new StepLocation(20L, 0L, 0L)), FINGERPRINTS, 5_000);
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(10L, 0L, 2L));
    }

    @Test
    void testLastResolvesLastRecordOfLastStream(@TempDir final Path dir) {
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, sweptStream(dir, 20L, 2, true));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, new AtomicInteger());

        final SessionStepResult result = resolver.resolve(session, req(StepType.LAST, null), FINGERPRINTS, 5_000);
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(20L, 0L, 1L));
    }

    @Test
    void testRefreshDoesNotCrossStreams(@TempDir final Path dir) {
        final Map<Long, StreamSweep> sweeps = Map.of(10L, sweptStream(dir, 10L, 3, true));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, new AtomicInteger());

        // Refresh at a record that doesn't exist in stream 10 -> not found (no crossing).
        final SessionStepResult result = resolver.resolve(
                session, req(StepType.REFRESH, new StepLocation(10L, 0L, 9L)), FINGERPRINTS, 5_000);
        assertThat(result.foundRecord()).isFalse();
        assertThat(result.complete()).isTrue();
    }

    @Test
    void testIncompleteWhileStillSweeping(@TempDir final Path dir) {
        // Stream 10 has records 0,1 but is NOT complete; asking for the record after 1 must wait, then
        // return an incomplete result once the (short) timeout elapses.
        final Map<Long, StreamSweep> sweeps = Map.of(10L, sweptStream(dir, 10L, 2, false));
        final SteppingSession session = session(List.of(10L), sweeps, new AtomicInteger());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.FORWARD, new StepLocation(10L, 0L, 1L)), FINGERPRINTS, 150);
        assertThat(result.foundRecord()).isFalse();
        assertThat(result.complete()).isFalse();
    }

    @Test
    void testCaptureErrorReturnsErrorResult(@TempDir final Path dir) {
        final StreamSweep errored = sweptStream(dir, 10L, 1, false);
        errored.markError(new RuntimeException("capture blew up"));
        final SteppingSession session = session(List.of(10L), Map.of(10L, errored), new AtomicInteger());

        // Forward past the only record -> stream errored/complete -> error result.
        final SessionStepResult result = resolver.resolve(
                session, req(StepType.FORWARD, new StepLocation(10L, 0L, 0L)), FINGERPRINTS, 5_000);
        assertThat(result.complete()).isTrue();
        assertThat(result.generalError()).contains("capture blew up");
    }

    @Test
    void testCloseInvokesCallback() {
        final AtomicInteger closed = new AtomicInteger();
        final SteppingSession session = new SteppingSession(
                "s",
                List.of(1L),
                (metaId, request, fp, priorSweeps, running) -> new StreamSweep(metaId, null),
                s -> closed.incrementAndGet(),
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());
        session.close();
        assertThat(closed.get()).isEqualTo(1);

        // Closing is idempotent - an idle reap racing a user-driven close must not tear down twice.
        session.close();
        assertThat(closed.get()).isEqualTo(1);
    }

    @Test
    void testSweepCannotBeLaunchedAfterClose() {
        // A sweep launched after teardown re-creates the store dir and map entry that close() just deleted,
        // and nothing would ever clean them up again.
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session =
                session(List.of(10L, 20L), Map.of(20L, new StreamSweep(20L, null)), launches);

        session.close();

        assertThatThrownBy(() -> session.sweepFor(20L, req(StepType.FIRST, null), FINGERPRINTS))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("closed");
        assertThat(launches.get()).isZero();
        assertThat(session.isClosed()).isTrue();
    }

    @Test
    void testSweptStreamsAreCappedPerSession() {
        // Without this cap a filtered step matching nothing sweeps every stream in the selection to disk.
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L, 20L, 30L),
                (metaId, request, fp, priorSweeps, running) -> {
                    launches.incrementAndGet();
                    return new StreamSweep(metaId, null);
                },
                s -> {
                },
                sweep -> {
                },
                2);

        session.sweepFor(10L, req(StepType.FIRST, null), FINGERPRINTS);
        session.sweepFor(20L, req(StepType.FIRST, null), FINGERPRINTS);
        // An already-swept stream is still served from the cache once the cap is reached.
        assertThat(session.sweepFor(10L, req(StepType.FIRST, null), FINGERPRINTS)).isNotNull();

        assertThatThrownBy(() -> session.sweepFor(30L, req(StepType.FIRST, null), FINGERPRINTS))
                .isInstanceOf(StepDataStoreException.class)
                .hasMessageContaining("narrow your selection");
        assertThat(launches.get()).isEqualTo(2);
    }

    @Test
    void testBackwardIgnoresAReferenceToAStreamOutsideTheSession(@TempDir final Path dir) {
        // The reference comes from the client, so it is untrusted input: a BACKWARD carrying a stream id
        // outside the session's candidate list must fall back to the last stream, not honour the ref.
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, sweptStream(dir, 20L, 2, true));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, new AtomicInteger());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.BACKWARD, new StepLocation(99L, 0L, 1L)), FINGERPRINTS, 5_000);
        assertThat(result.foundLocation())
                .as("fell back to the last stream's last record")
                .isEqualTo(new StepLocation(20L, 0L, 1L));
    }

    @Test
    void testBackwardWithNoReferenceWaitsForTheLastStreamToEnd(@TempDir final Path dir) {
        // With no record to step back from, BACKWARD is the last record of the last stream. While that stream
        // is still being captured, the last record captured so far is not it, so the step must wait.
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, sweptStream(dir, 20L, 2, false));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, new AtomicInteger());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.BACKWARD, null), FINGERPRINTS, 150);

        assertThat(result.foundRecord()).isFalse();
        assertThat(result.complete()).isFalse();
    }

    @Test
    void testBackwardWithNoReferenceLandsOnTheLastRecordOnceTheStreamEnds(@TempDir final Path dir)
            throws InterruptedException {
        // The stream is finished only once the step is waiting for its end, so the step cannot pass by
        // taking the last record captured so far.
        final CountDownLatch waiting = new CountDownLatch(1);
        final StepDataStore store = new StepDataStore(dir.resolve("20"), new SteppingConfig());
        final StreamSweep s20 = new StreamSweep(20L, store) {
            @Override
            public boolean awaitEnd(final long timeoutMs) {
                waiting.countDown();
                return super.awaitEnd(timeoutMs);
            }
        };
        for (long r = 0; r < 2; r++) {
            final StepLocation loc = new StepLocation(20L, 0L, r);
            store.putRecord(loc, List.of(new StepDataStore.ElementRecord(E1, FP, ed("m20r" + r))));
            s20.recordCaptured(loc);
        }
        final Map<Long, StreamSweep> sweeps = Map.of(
                10L, sweptStream(dir, 10L, 3, true),
                20L, s20);
        final SteppingSession session = session(List.of(10L, 20L), sweeps, new AtomicInteger());
        final Thread finisher = new Thread(() -> {
            try {
                if (!waiting.await(5, TimeUnit.SECONDS)) {
                    return;
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            final StepLocation record2 = new StepLocation(20L, 0L, 2L);
            store.putRecord(record2, List.of(new StepDataStore.ElementRecord(E1, FP, ed("m20r2"))));
            s20.recordCaptured(record2);
            s20.markFullyCaptured();
        });

        finisher.start();
        final SessionStepResult result;
        try {
            result = resolver.resolve(session, req(StepType.BACKWARD, null), FINGERPRINTS, 10_000);
        } finally {
            // Never leave the thread writing to the store after the test (and its temp dir) is gone.
            finisher.join(10_000);
        }

        assertThat(waiting.getCount())
                .as("the step waited for the stream to end")
                .isZero();
        assertThat(finisher.isAlive()).isFalse();
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(20L, 0L, 2L));
    }

    @Test
    void testAnUnproductiveLauncherEndsAtTheDeadlineWithoutCrossing(@TempDir final Path dir) {
        // A completed on-demand sweep makes the resolver re-plan rather than cross; if the launcher never
        // makes progress (returns an empty, completed materialisation every time), the only exit is the
        // deadline. This pins that the loop TERMINATES there with an honest "incomplete" - not a hang, and
        // never a bogus crossing that would read "my empty window" as "no match in this stream".
        final StepDataStore store = new StepDataStore(dir.resolve("10"), new SteppingConfig());
        final AtomicInteger launches = new AtomicInteger();
        final SteppingSession session = new SteppingSession(
                "session",
                List.of(10L, 20L),
                (metaId, request, fp, priorSweeps, running) -> {
                    assertThat(metaId).as("never crosses into the next stream").isEqualTo(10L);
                    launches.incrementAndGet();
                    final StreamSweep sweep = new StreamSweep(10L, store);
                    sweep.markOnDemand();
                    sweep.markFullyCaptured();
                    return sweep;
                },
                s -> {
                },
                sweep -> {
                },
                new SteppingConfig().getMaxSweptStreamsPerSession());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.FORWARD, new StepLocation(10L, 0L, 0L)), FINGERPRINTS, 600);
        assertThat(result.foundRecord()).isFalse();
        assertThat(result.complete()).as("ended as incomplete at the deadline, not by concluding").isFalse();
        assertThat(launches.get()).as("it kept re-planning until the deadline").isGreaterThan(1);
    }

    @Test
    void testForwardIgnoresAReferenceToAStreamOutsideTheSession(@TempDir final Path dir) {
        // The reference location comes from the client. Honouring a stream outside the session's (permission
        // filtered) list would sweep data the session was never scoped to; the live path resets FORWARD to
        // the first stream instead.
        final AtomicInteger launches = new AtomicInteger();
        final Map<Long, StreamSweep> sweeps = Map.of(10L, sweptStream(dir, 10L, 2, true));
        final SteppingSession session = session(List.of(10L), sweeps, launches);

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.FORWARD, new StepLocation(999L, 0L, 5L)), FINGERPRINTS, 5_000);

        assertThat(result.foundRecord()).isTrue();
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(10L, 0L, 0L));
        // The out-of-session stream was never swept.
        assertThat(launches.get()).isEqualTo(1);
        assertThat(session.getOwnedSweeps()).containsExactly(sweeps.get(10L));
    }

    @Test
    void testRefreshIgnoresAReferenceToAStreamOutsideTheSession(@TempDir final Path dir) {
        final SteppingSession session =
                session(List.of(10L), Map.of(10L, sweptStream(dir, 10L, 2, true)), new AtomicInteger());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.REFRESH, new StepLocation(999L, 0L, 0L)), FINGERPRINTS, 5_000);

        assertThat(result.foundRecord()).isFalse();
    }

    @Test
    void testRecordLandingDuringTheScanIsNotSteppedOver(@TempDir final Path dir) {
        // The resolver reads the sweep's version, scans the store, then asks whether the sweep is complete.
        // A record committed inside that window is absent from the scan but present in a now-complete
        // stream: concluding "no match here" would cross into the next stream and leave it unreachable
        // forever. RacingSweep reproduces that interleaving deterministically.
        final StepDataStore store10 = new StepDataStore(dir.resolve("10"), new SteppingConfig());
        for (int r = 0; r <= 4; r++) {
            store10.putRecord(new StepLocation(10L, 0L, (long) r),
                    List.of(new StepDataStore.ElementRecord(E1, FP, ed("m10r" + r))));
        }

        final RacingSweep s10 = new RacingSweep(10L, store10, sweep -> {
            // Commit record 5 and finish the stream, exactly between the scan and the completeness check.
            final StepLocation loc = new StepLocation(10L, 0L, 5L);
            store10.putRecord(loc, List.of(new StepDataStore.ElementRecord(E1, FP, ed("m10r5"))));
            sweep.recordCaptured(loc);
            sweep.markFullyCaptured();
        });

        final Map<Long, StreamSweep> sweeps = Map.of(10L, s10, 20L, sweptStream(dir, 20L, 1, true));
        final SteppingSession session = session(List.of(10L, 20L), sweeps, new AtomicInteger());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.FORWARD, new StepLocation(10L, 0L, 4L)), FINGERPRINTS, 5_000);

        assertThat(s10.fired).isTrue();
        assertThat(result.foundRecord()).isTrue();
        // Record 5 of stream 10, NOT record 0 of stream 20.
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(10L, 0L, 5L));
    }

    @Test
    void testBackwardFromARecordTheSweepHasNotReachedWaitsRatherThanLanding(@TempDir final Path dir) {
        // A step's reference location can be ahead of what this session has captured - a fresh session after
        // an idle reap, say, still stepping from where the user was. Stepping back from it must not walk
        // down over the not-yet-captured records, find each one absent, take that for "no match" and land on
        // the first record of the part. It must wait for the sweep instead.
        final StepDataStore store = new StepDataStore(dir.resolve("10"), new SteppingConfig());
        final StepLocation record0 = new StepLocation(10L, 0L, 0L);
        store.putRecord(record0, List.of(new StepDataStore.ElementRecord(E1, FP, ed("m10r0"))));
        // Record 0 is captured; the sweep is still running and has not reached records 1-9.
        final StreamSweep s10 = new StreamSweep(10L, store);
        s10.recordCaptured(record0);
        final SteppingSession session = session(List.of(10L), Map.of(10L, s10), new AtomicInteger());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.BACKWARD, new StepLocation(10L, 0L, 9L)), FINGERPRINTS, 200);

        assertThat(result.foundRecord()).isFalse();
        assertThat(result.complete()).isFalse();
        assertThat(result.foundLocation()).isNull();
    }

    @Test
    void testBackwardStepsToThePreviousRecordOnceCaptured(@TempDir final Path dir) {
        final StreamSweep s10 = sweptStream(dir, 10L, 10, true);
        final SteppingSession session = session(List.of(10L), Map.of(10L, s10), new AtomicInteger());

        final SessionStepResult result = resolver.resolve(
                session, req(StepType.BACKWARD, new StepLocation(10L, 0L, 9L)), FINGERPRINTS, 5_000);

        assertThat(result.foundRecord()).isTrue();
        assertThat(result.foundLocation()).isEqualTo(new StepLocation(10L, 0L, 8L));
    }

    // --------------------------------------------------------------------------------

    /**
     * A sweep that commits a record the first time it is asked whether it is complete, reproducing a record
     * landing in the window between the resolver's scan and its completeness check.
     */
    private static final class RacingSweep extends StreamSweep {

        private final Consumer<RacingSweep> onFirstIsComplete;
        private boolean fired;

        private RacingSweep(final long metaId,
                            final StepDataStore store,
                            final Consumer<RacingSweep> onFirstIsComplete) {
            super(metaId, store);
            this.onFirstIsComplete = onFirstIsComplete;
        }

        @Override
        public boolean hasEnded() {
            if (!fired) {
                fired = true;
                onFirstIsComplete.accept(this);
            }
            return super.hasEnded();
        }
    }
}
