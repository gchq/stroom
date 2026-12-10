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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.docref.DocRef;
import stroom.pipeline.shared.stepping.StepLocation;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The records stepped spread over the sample streams, as the documentation's Field mapping, build_translation_xslt's
/// field_mapping and the other tools that read a pipeline's outputs over a sample step them.
class TestPipelineStepping {

    private static final String AN_EVENT = "<Events xmlns=\"event-logging:3\"><Event/></Events>";

    private final SteppingWorld world = new SteppingWorld();

    @Test
    void aGroupsOutputsAreOfItsOwnRecordsThosePassedOverSteppedPastAndCounted() {
        // Seen in eval case 134 (2026-12-01): the documentation of an aggregated feed's group said "Counts are of 232
        // sample records ... 4 of them translated by this group": the group's records were in the streams' later
        // parts, past the first records stepped.
        world.keepsAGroupMapping();
        groupRecordsFrom(6, 10);

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Outputs outputs = stepping.outputs(world.context(), stepping.load(SteppingWorld.UUID),
                List.of(7L), "translationFilter", null, 3);

        assertThat(outputs.outputs()).containsOnlyKeys("7:6", "7:7", "7:8");
        assertThat(outputs.passedOver()).isEqualTo(6);
        assertThat(outputs.stopped()).isFalse();
    }

    @Test
    void aPipelineNotAGroupsHasItsFirstRecordsAsBefore() {
        world.records(5, AN_EVENT);

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Outputs outputs = stepping.outputs(world.context(), stepping.load(SteppingWorld.UUID),
                List.of(7L, 8L), "translationFilter", null, 4);

        assertThat(outputs.outputs()).containsOnlyKeys("7:0", "7:1", "8:0", "8:1");
        assertThat(outputs.passedOver()).isZero();
    }

    @Test
    void recordsPassedOverAreSteppedPastOnlyWithinAStreamsShareOfTheLimit() {
        // A stream holding none of the group's records isn't stepped to its end: each stream's share of the records
        // passed over, then the next stream.
        world.keepsAGroupMapping();
        world.stepper = (stream, at) -> stream == 7L
                ? SteppingWorld.passedOver(stream, 0, at.getRecordIndex(), SteppingWorld.azureRecord("SharePoint"))
                : at.getRecordIndex() < 2
                        ? SteppingWorld.stepFrom(stream, 0, at.getRecordIndex(),
                        SteppingWorld.azureRecord("ExchangeOnline"), AN_EVENT)
                        : null;

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Outputs outputs = stepping.outputs(world.context(), stepping.load(SteppingWorld.UUID),
                List.of(7L, 8L), "translationFilter", null, 10);

        assertThat(outputs.outputs()).containsOnlyKeys("8:0", "8:1");
        assertThat(outputs.passedOver()).isEqualTo(PipelineStepping.MAX_PASSED_OVER / 2);
    }

    @Test
    void recordsAtLocationsAGroupPassesOverAreLeftOutAndCounted() {
        world.keepsAGroupMapping();
        groupRecordsFrom(6, 10);

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Outputs outputs = stepping.outputsAt(stepping.load(SteppingWorld.UUID), List.of(
                new StepLocation(7L, 0L, 1L), new StepLocation(7L, 0L, 7L)), "translationFilter", null);

        assertThat(outputs.outputs()).containsOnlyKeys("7:7");
        assertThat(outputs.passedOver()).isEqualTo(1);
    }

    @Test
    void documentationSteppingWalksEachStreamOnceWhateverTheOrderOfItsLocations() {
        // Seen 2026-12-04: locations of streams A, B, A captured A twice in one call.
        world.stepper = (stream, at) -> SteppingWorld.step(stream, at.getPartIndex(), at.getRecordIndex(), AN_EVENT);

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Located located = stepping.outputsAt(world.context(),
                stepping.load(SteppingWorld.UUID), List.of(new StepLocation(2L, 29L, 0L), new StepLocation(3L, 5L,
                        0L), new StepLocation(2L, 30L, 0L), new StepLocation(2L, 1L, 4L)), "translationFilter",
                null, 0);

        assertThat(world.opened).extracting(Map.Entry::getKey).containsExactly(2L, 3L);
        assertThat(world.steps).containsExactly("REFRESH 1:4", "REFRESH 29:0", "REFRESH 30:0", "REFRESH 5:0");
        assertThat(located.stepped()).isEqualTo(4);
    }

    @Test
    void locationsInStreamOrderKeepTheStreamsFirstOrderAndSortEachByPartThenRecord() {
        final List<StepLocation> sorted = PipelineStepping.inStreamOrder(List.of(new StepLocation(9L, 2L, 1L),
                new StepLocation(4L, 0L, 3L), new StepLocation(9L, 0L, 8L), new StepLocation(9L, 0L, 8L),
                new StepLocation(4L, 0L, 1L)));

        assertThat(sorted).extracting(location -> location.getMetaId() + ":" + location.getPartIndex() + ":"
                                                  + location.getRecordIndex())
                .containsExactly("9:0:8", "9:0:8", "9:2:1", "4:0:1", "4:0:3");
        assertThat(PipelineStepping.inStreamOrder(List.of())).isEmpty();
    }

    @Test
    void locationsTheCallsTimeRunsOutBeforeAreSaidAndTheStreamsSessionKept() {
        // For write_documentation's survey records (decided by the user, 2026-12-03): a record deep in a stream the
        // call's time runs out before is said, with how far Stroom's capture had got, and the stream's stepping
        // session kept, so a call made again carries on in it.
        world.stepper = (stream, at) -> {
            if (at.getRecordIndex() > 0) {
                throw new ToolTimeoutException();
            }
            return SteppingWorld.step(stream, 0, 0, AN_EVENT);
        };
        world.keepsSessions = true;
        world.captureProgress = new StepLocation(7L, 0L, 3L);

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Located located = stepping.outputsAt(world.context(),
                stepping.load(SteppingWorld.UUID), List.of(new StepLocation(7L, 0L, 0L), new StepLocation(7L, 0L,
                        5L), new StepLocation(8L, 0L, 0L)), "translationFilter", null, 0);

        assertThat(located.outputs().outputs()).containsOnlyKeys("7:0");
        assertThat(located.outputs().stopped()).isTrue();
        assertThat(located.stepped()).isEqualTo(1);
        assertThat(located.notReached()).containsExactly(Map.of("stream", 7L, "part", 0L, "record", 5L,
                "capture_reached", Map.of("part", 0L, "record", 3L)));
        assertThat(located.sessionKept()).isTrue();
        assertThat(world.keptFor).containsExactly(world.context().session());
    }

    @Test
    void locationsAllSteppedKeepNoSession() {
        world.stepper = (stream, at) -> SteppingWorld.step(stream, 0, at.getRecordIndex(), AN_EVENT);
        world.keepsSessions = true;

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Located located = stepping.outputsAt(world.context(),
                stepping.load(SteppingWorld.UUID), List.of(new StepLocation(7L, 0L, 0L), new StepLocation(8L, 0L,
                        2L)), "translationFilter", null, 0);

        assertThat(located.outputs().outputs()).containsOnlyKeys("7:0", "8:2");
        assertThat(located.outputs().stopped()).isFalse();
        assertThat(located.stepped()).isEqualTo(2);
        assertThat(located.notReached()).isEmpty();
        assertThat(located.sessionKept()).isFalse();
        // Each stream walked in a session the call's session can carry on in.
        assertThat(world.keptFor).hasSize(2);
    }

    @Test
    void eachStreamsFirstRecordsFillAfterItsLocationsInTheSameWalk() {
        // Kinds of event one survey shape holds (told by a field's value) come from the streams' first records,
        // stepped in the walk the stream's locations were stepped in: no stream captured again or for filling alone.
        world.stepper = (stream, at) -> at.getRecordIndex() < 10
                ? SteppingWorld.step(stream, 0, at.getRecordIndex(), AN_EVENT)
                : null;

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Located located = stepping.outputsAt(world.context(),
                stepping.load(SteppingWorld.UUID), List.of(new StepLocation(7L, 0L, 1L), new StepLocation(7L, 0L,
                        8L)), "translationFilter", null, 3);

        // Record 1 is a location: not counted again in the fill.
        assertThat(located.outputs().outputs().keySet()).containsExactly("7:1", "7:8", "7:0", "7:2", "7:3");
        assertThat(located.filled()).isEqualTo(3);
        assertThat(located.stepped()).isEqualTo(2);
        assertThat(world.opened).hasSize(1);
    }

    @Test
    void aGroupsFillStepsPastTheRecordsItPassesOverWithinTheStreamsShare() {
        world.keepsAGroupMapping();
        groupRecordsFrom(6, 10);

        final PipelineStepping stepping = world.stepping();
        final PipelineStepping.Located located = stepping.outputsAt(world.context(),
                stepping.load(SteppingWorld.UUID), List.of(new StepLocation(7L, 0L, 7L)), "translationFilter", null,
                2);

        assertThat(located.outputs().outputs().keySet()).containsExactly("7:7", "7:6", "7:8");
        assertThat(located.outputs().passedOver()).isEqualTo(6);
    }

    // Records of another source type, passed over, then the group's own from `from` up to `end`.
    private void groupRecordsFrom(final int from, final int end) {
        world.stepper = (stream, at) -> at.getRecordIndex() < from
                ? SteppingWorld.passedOver(stream, 0, at.getRecordIndex(), SteppingWorld.azureRecord("SharePoint"))
                : at.getRecordIndex() < end
                        ? SteppingWorld.stepFrom(stream, 0, at.getRecordIndex(),
                        SteppingWorld.azureRecord("ExchangeOnline"), AN_EVENT)
                        : null;
    }

    @Test
    void anXsltStepPastItsElementLimitIsToldTheSplitFilterAndTheDepth() {
        // The triage's group for Stroom's "Max element count ... exceeded" names this pipeline's SplitFilter and the
        // depth where the build's sample's records sit.
        final SteppedPipeline pipeline = Mockito.mock(SteppedPipeline.class);
        final MergedPipeline merged = MergedPipeline.of(List.of(PipelineLayers.layer("p").chain("Source", "Source",
                "jsonParser", "JSONParser", "splitFilter", "SplitFilter", "translationFilter", "XSLTFilter")
                .property("splitFilter", "splitDepth", "2").build()));
        Mockito.when(pipeline.types()).thenReturn(merged.elements());
        Mockito.when(pipeline.merged()).thenReturn(merged);
        Mockito.when(pipeline.name()).thenReturn("P");
        Mockito.when(pipeline.ref()).thenReturn(new DocRef("Pipeline", "p", "P"));
        Mockito.doReturn(Optional.of("b")).when(world.guard).buildOf(Mockito.any());
        Mockito.when(world.plan.sampleFormat("b")).thenReturn(Optional.of(Map.of("split_depth", 4)));
        final Map<String, Object> group = Map.of("class", "blocking", "reason", "... (stroom.pipeline.xslt."
                                                                                + "maxElements, 1,000,000 ...");

        final Map<String, Object> advised = world.stepping().withSplitAdvice(Map.of("groups", List.of(group,
                Map.of("reason", "other"))), pipeline);

        final List<?> groups = (List<?>) advised.get("groups");
        assertThat(((Map<?, ?>) groups.getFirst()).get("split_advice")).isEqualTo(
                "update_pipeline pipeline_uuid=p split={depth: 4} sets splitFilter's splitDepth (now 2) (the "
                + "build's sample's records sit at depth 4).");
        assertThat(((Map<?, ?>) groups.get(1)).containsKey("split_advice")).isFalse();
    }
}
