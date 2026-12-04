/*
 * Copyright 2026 Crown Copyright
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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.StepType;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.pipeline.stepping.SteppingService;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.util.shared.ElementId;
import stroom.util.shared.Indicators;
import stroom.util.shared.Severity;
import stroom.util.shared.StoredError;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSteppingWalks {

    private static final ToolSession CHAT = ToolSession.chat(12);
    private static final Map<String, String> CODE = Map.of("translationFilter", "<xsl:stylesheet/>");

    private final SteppingService steppingService = Mockito.mock(SteppingService.class);
    // The most sessions kept on the node, read at each keep (the temp space there is room for).
    private int nodeCap = 4;
    private final KeptSteppingSessions keptSessions = new KeptSteppingSessions(InstantSource.system(),
            () -> nodeCap);
    private final SteppingWalks walks = new SteppingWalks(() -> steppingService, keptSessions, null);
    private final PipelineDoc pipeline = PipelineDoc.builder().uuid("p").name("P").build();

    @Test
    void recordKeysNameThePartPastTheFirst() {
        assertThat(SteppingWalks.recordKey(38, new StepLocation(38L, 0L, 4L))).isEqualTo("38:4");
        assertThat(SteppingWalks.recordKey(38, new StepLocation(38L, 1L, 0L))).isEqualTo("38:1:0");
    }

    @Test
    void eachStepOfAWalkIsInOneSessionWhichIsEndedAfter() {
        // Seen: 500 records stepped with a fresh session a step ran 500 captures of the same stream at once.
        Mockito.when(steppingService.step(Mockito.any()))
                .thenReturn(result("s1", false, null))
                .thenReturn(result("s1", true, "<out/>"))
                .thenReturn(result("s1", true, "<next/>"));

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, Map.of(), Duration.ofSeconds(10))) {
            // A step not finished in one request is asked for again.
            final SteppingResult first = walk.first();
            assertThat(SteppingWalks.output(first, "out")).isEqualTo("<out/>");
            walk.forward(first.getFoundLocation());
        }

        final ArgumentCaptor<PipelineStepRequest> requests = ArgumentCaptor.forClass(PipelineStepRequest.class);
        Mockito.verify(steppingService, Mockito.times(3)).step(requests.capture());
        assertThat(requests.getAllValues()).extracting(PipelineStepRequest::getSessionUuid)
                .containsExactly(null, "s1", "s1");
        assertThat(requests.getAllValues()).extracting(PipelineStepRequest::getStepType)
                .containsExactly(StepType.FIRST, StepType.FIRST, StepType.FORWARD);
        final ArgumentCaptor<PipelineStepRequest> ended = ArgumentCaptor.forClass(PipelineStepRequest.class);
        Mockito.verify(steppingService).terminateStepping(ended.capture());
        assertThat(ended.getValue().getSessionUuid()).isEqualTo("s1");
    }

    @Test
    void theLastRecordIsSteppedWithItsOwnStepType() {
        // step_pipeline record='last'.
        Mockito.when(steppingService.step(Mockito.any())).thenReturn(result("s1", true, "<out/>"));

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, Map.of(), Duration.ofSeconds(10))) {
            walk.last();
        }

        final ArgumentCaptor<PipelineStepRequest> requests = ArgumentCaptor.forClass(PipelineStepRequest.class);
        Mockito.verify(steppingService).step(requests.capture());
        assertThat(requests.getValue().getStepType()).isEqualTo(StepType.LAST);
    }

    @Test
    void anUnfinishedStepStopsAtOnceWhenTheCallIsCancelled() {
        // The MCP endpoint interrupts the thread of a call its client cancels: the walk stops asking for the
        // step, and still ends its session.
        Mockito.when(steppingService.step(Mockito.any())).thenAnswer(inv -> {
            Thread.currentThread().interrupt();
            return result("s1", false, null);
        });

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, Map.of(), Duration.ofSeconds(10))) {
            assertThatThrownBy(walk::first).isInstanceOf(ToolTimeoutException.class);
        } finally {
            // Cleared, as the thread is the test's.
            assertThat(Thread.interrupted()).isTrue();
        }

        Mockito.verify(steppingService, Mockito.times(1)).step(Mockito.any());
        Mockito.verify(steppingService).terminateStepping(Mockito.any());
    }

    @Test
    void aWalkCutByTheCallsTimeKeepsItsSessionForTheNextCallToCarryOnIn() {
        // Seen 2026-12-03: a record in part 29 of a large stream, its capture from part 0 cut by the call's time and
        // its session ended, so each call made again captured the stream from part 0 and was cut at the same place.
        final StepLocation reached = new StepLocation(7L, 3L, 120L);
        Mockito.when(steppingService.step(Mockito.any()))
                .thenReturn(incomplete("s1", reached))
                .thenReturn(result("s1", true, "<out/>"));
        final StepLocation deep = new StepLocation(7L, 29L, 594L);

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThat(walk.resumed()).isFalse();
            assertThatThrownBy(() -> ToolDeadline.run(Duration.ZERO, () -> walk.refresh(deep)))
                    .isInstanceOf(ToolTimeoutException.class);
            assertThat(walk.keepsSession()).isTrue();
            assertThat(walk.progress()).contains(reached);
        }
        Mockito.verify(steppingService, Mockito.never()).terminateStepping(Mockito.any());

        // The next call of the chat carries on in the session, and keeps it again for the next.
        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThat(walk.resumed()).isTrue();
            walk.refresh(deep);
        }
        final ArgumentCaptor<PipelineStepRequest> requests = ArgumentCaptor.forClass(PipelineStepRequest.class);
        Mockito.verify(steppingService, Mockito.times(2)).step(requests.capture());
        assertThat(requests.getAllValues()).extracting(PipelineStepRequest::getSessionUuid)
                .containsExactly(null, "s1");
        assertThat(ended()).isEmpty();
    }

    @Test
    void aWalkThatFindsItsRecordKeepsItsSessionForTheNextRecord() {
        // Seen 2026-12-04: the record after one found in part 29 of a large stream was captured again from part 0,
        // a walk that found its record having ended its session.
        Mockito.when(steppingService.step(Mockito.any()))
                .thenReturn(result("s1", true, "<out/>"))
                .thenReturn(result("s1", true, "<next/>"));

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            walk.refresh(new StepLocation(7L, 29L, 594L));
            assertThat(walk.keepsSession()).isTrue();
        }
        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThat(walk.resumed()).isTrue();
            walk.refresh(new StepLocation(7L, 29L, 595L));
        }

        final ArgumentCaptor<PipelineStepRequest> requests = ArgumentCaptor.forClass(PipelineStepRequest.class);
        Mockito.verify(steppingService, Mockito.times(2)).step(requests.capture());
        // The second record's step is in the first's session: no capture started again.
        assertThat(requests.getAllValues()).extracting(PipelineStepRequest::getSessionUuid)
                .containsExactly(null, "s1");
        assertThat(ended()).isEmpty();
        assertThat(keptSessions.places()).containsExactly(new KeptSteppingSessions.Place(CHAT, "p", 7, null));
    }

    @Test
    void aWalkWithChangedCodeCarriesOnInTheSessionKeptSendingItsCode() {
        // Stroom reprocesses a changed element's records from the capture the session has (measured 2026-12-04:
        // 43 ms for an XSLT edit), so an edit doesn't capture the stream again.
        final Map<String, String> edited = Map.of("translationFilter", "<xsl:stylesheet version=\"3.0\"/>");
        Mockito.when(steppingService.step(Mockito.any()))
                .thenReturn(result("s1", true, "<out/>"))
                .thenReturn(result("s1", true, "<edited/>"));
        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            walk.first();
        }

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, edited, Duration.ofMinutes(2), null, CHAT)) {
            assertThat(walk.resumed()).isTrue();
            walk.first();
        }

        final ArgumentCaptor<PipelineStepRequest> requests = ArgumentCaptor.forClass(PipelineStepRequest.class);
        Mockito.verify(steppingService, Mockito.times(2)).step(requests.capture());
        assertThat(requests.getAllValues()).extracting(PipelineStepRequest::getSessionUuid)
                .containsExactly(null, "s1");
        assertThat(requests.getAllValues()).extracting(PipelineStepRequest::getCode)
                .containsExactly(CODE, edited);
        assertThat(ended()).isEmpty();
    }

    @Test
    void withNoTempSpaceOnTheNodeAWalkEndsItsSessionAndKeepsAgainOnceSpaceIsFreed() {
        Mockito.when(steppingService.step(Mockito.any()))
                .thenReturn(result("s1", true, "<out/>"))
                .thenReturn(result("s2", true, "<out/>"))
                .thenReturn(result("s2", true, "<out/>"));
        nodeCap = 0;
        assertThat(walks.keepsNone()).isTrue();
        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            walk.first();
            assertThat(walk.keepsSession()).isFalse();
        }
        assertThat(ended()).containsExactly("s1");

        nodeCap = 2;
        assertThat(walks.keepsNone()).isFalse();
        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThat(walk.resumed()).isFalse();
            walk.first();
            assertThat(walk.keepsSession()).isTrue();
        }
        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThat(walk.resumed()).isTrue();
            walk.first();
        }
        assertThat(ended()).containsExactly("s1");
    }

    @Test
    void aWalkCancelledBetweenStepsEndsItsSession() {
        // A tool that sees the call cancelled (its thread interrupted) between steps rethrows; the walk still ends.
        Mockito.when(steppingService.step(Mockito.any())).thenReturn(result("s1", true, "<out/>"));

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            walk.first();
            Thread.currentThread().interrupt();
            assertThat(walk.keepsSession()).isFalse();
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }

        assertThat(ended()).containsExactly("s1");
        assertThat(keptSessions.places()).isEmpty();
    }

    @Test
    void aKeptSessionIsEndedAsTheUserWhoseItIsWhoeverEndsIt() {
        // Stroom ends a stepping session only for the identity that made it; the node's cap may end one in another
        // user's call.
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        final UserIdentity owner = Mockito.mock(UserIdentity.class);
        Mockito.when(securityContext.getUserIdentity()).thenReturn(owner);
        Mockito.doAnswer(inv -> {
            ((Runnable) inv.getArgument(1)).run();
            return null;
        }).when(securityContext).asUser(Mockito.any(UserIdentity.class), Mockito.any(Runnable.class));
        final SteppingWalks asUsers = new SteppingWalks(() -> steppingService, keptSessions,
                () -> securityContext);
        Mockito.when(steppingService.step(Mockito.any()))
                .thenReturn(incomplete("s1", null))
                .thenReturn(result("s2", true, "<out/>"))
                .thenReturn(result("s3", true, "<out/>"));
        try (final SteppingWalks.Walk walk = asUsers.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThatThrownBy(() -> ToolDeadline.run(Duration.ZERO, walk::first))
                    .isInstanceOf(ToolTimeoutException.class);
        }
        Mockito.verify(steppingService, Mockito.never()).terminateStepping(Mockito.any());

        // Two more streams walked: the chat's cap ends the oldest, as its owner.
        for (final long stream : List.of(8L, 9L)) {
            try (final SteppingWalks.Walk walk = asUsers.open(pipeline, stream, CODE, Duration.ofMinutes(2), null,
                    CHAT)) {
                walk.first();
            }
        }

        Mockito.verify(securityContext).asUser(Mockito.eq(owner), Mockito.any(Runnable.class));
        assertThat(ended()).containsExactly("s1");
    }

    @Test
    void aKeptSessionStroomReplacedIsEnded() {
        // Stroom answers a session it no longer knows with a new one: the kept one is ended, not left to idle.
        Mockito.when(steppingService.step(Mockito.any()))
                .thenReturn(incomplete("s1", null))
                .thenReturn(result("s2", true, "<out/>"));
        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThatThrownBy(() -> ToolDeadline.run(Duration.ZERO, walk::first))
                    .isInstanceOf(ToolTimeoutException.class);
        }

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThat(walk.resumed()).isTrue();
            walk.first();
        }

        assertThat(ended()).containsExactly("s1");
        assertThat(keptSessions.take(new KeptSteppingSessions.Place(CHAT, "p", 7, null)))
                .map(KeptSteppingSessions.Kept::sessionUuid)
                .contains("s2");
    }

    @Test
    void aWalkWithNoToolSessionEndsItsSessionWhenCut() {
        Mockito.when(steppingService.step(Mockito.any())).thenReturn(incomplete("s1", null));

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2))) {
            assertThatThrownBy(() -> ToolDeadline.run(Duration.ZERO, walk::first))
                    .isInstanceOf(ToolTimeoutException.class);
            assertThat(walk.keepsSession()).isFalse();
        }

        assertThat(ended()).containsExactly("s1");
    }

    @Test
    void aCancelledWalkEndsItsSession() {
        Mockito.when(steppingService.step(Mockito.any())).thenAnswer(inv -> {
            Thread.currentThread().interrupt();
            return incomplete("s1", null);
        });

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ofMinutes(2), null, CHAT)) {
            assertThatThrownBy(walk::first).isInstanceOf(ToolTimeoutException.class);
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }

        assertThat(ended()).containsExactly("s1");
    }

    @Test
    void aStepPastItsOwnTimeLimitKeepsTheSessionAndSaysSo() {
        Mockito.when(steppingService.step(Mockito.any())).thenAnswer(inv -> {
            Thread.sleep(5);
            return incomplete("s1", null);
        });

        try (final SteppingWalks.Walk walk = walks.open(pipeline, 7, CODE, Duration.ZERO, null, CHAT)) {
            assertThatThrownBy(walk::first).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("the stepping session is kept");
        }

        Mockito.verify(steppingService, Mockito.never()).terminateStepping(Mockito.any());
    }

    @Test
    void aStepsErrorsAreMarkersOfTheirElementAndRecord() {
        final Indicators indicators = new Indicators();
        indicators.add(new StoredError(Severity.FATAL_ERROR, null, null, "XsltPool - bad"));
        final SteppingResult result = new SteppingResult("s", null, null, new StepLocation(7L, 0L, 3L),
                new SharedStepData(null, Map.of("translationFilter",
                        new SharedElementData("in", "out", indicators, false, false, true))),
                null, true, Set.of("Pipeline failed"), false, true);

        final List<ErrorTriage.Marker> markers = SteppingWalks.markers(result, "7:3");

        assertThat(markers).containsExactlyInAnyOrder(
                new ErrorTriage.Marker("FATAL", "translationFilter", "XsltPool - bad", null, "7:3", null),
                new ErrorTriage.Marker("ERROR", SteppingWalks.PIPELINE, "Pipeline failed", null, "7:3", null));
    }

    @Test
    void anElementsOwnIdIsKeptOverTheOneItIsListedUnder() {
        final Indicators indicators = new Indicators();
        indicators.add(new StoredError(Severity.WARNING, null, new ElementId("schemaFilter"), "x"));
        final SteppingResult result = new SteppingResult("s", null, null, null, new SharedStepData(null,
                Map.of("other", new SharedElementData(null, null, indicators, false, false, false))), null, true,
                null, false, true);

        assertThat(SteppingWalks.markers(result, null)).extracting(ErrorTriage.Marker::element)
                .containsExactly("schemaFilter");
    }

    // The sessions ended, in order.
    private List<String> ended() {
        final ArgumentCaptor<PipelineStepRequest> ended = ArgumentCaptor.forClass(PipelineStepRequest.class);
        Mockito.verify(steppingService, Mockito.atLeast(0)).terminateStepping(ended.capture());
        return ended.getAllValues().stream().map(PipelineStepRequest::getSessionUuid).toList();
    }

    // An unfinished step, saying how far the capture had got.
    private static SteppingResult incomplete(final String session, final StepLocation progress) {
        return new SteppingResult(session, null, progress, null, null, null, false, null, false, false);
    }

    private static SteppingResult result(final String session, final boolean complete, final String output) {
        return new SteppingResult(session, null, null, new StepLocation(7L, 0L, 1L), new SharedStepData(null,
                output == null
                        ? Map.of()
                        : Map.of("out", new SharedElementData("in", output, null, false, false, true))),
                null, complete, null, false, complete);
    }
}
