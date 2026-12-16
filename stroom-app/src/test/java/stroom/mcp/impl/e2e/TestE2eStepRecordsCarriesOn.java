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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiSteppingConfig;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.test.ConfigMapperSpy;
import stroom.util.config.AbstractConfigUtil;
import stroom.util.shared.PropertyPath;
import stroom.util.time.StroomDuration;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/// step_records on a record deep in a large multi-part stream, through the real tools on a real Stroom, with a call's
/// time for stepping too short for Stroom's capture to reach it in one call (seen 2026-12-03: SAP SM20 records in
/// part 29 of a large stream, each call made again capturing the stream from part 0 and cut at the same place). The
/// capture now starts at the part asked for (gh-6149), so the record here is deep within the last part.
///
/// The first call is cut before the capture reaches the record, and says where the capture had got to; the stepping
/// session is kept, so the capture goes on after the call returns, and the calls made again carry on from where it
/// got to until the record is stepped. The session is still kept once the record is found, so the next record, and
/// the same record with edited code, are each stepped in one call.
class TestE2eStepRecordsCarriesOn extends AbstractE2eTest {

    private static final String BUILD = "e2e-carries-on";
    private static final String FEED = "E2E-CARRIES-ON";
    // Stroom's capture starts at the part asked for (gh-6149), so the record is deep within its part: the capture
    // still reads every record before it in the part.
    private static final int PARTS = 3;
    private static final int RECORDS_A_PART = 100_000;
    private static final int DEEP_RECORD = 99_000;
    private static final String HEADER = "time,user,host,ip,result\n";
    // The stepping a call has: the session's time limit for a call less the margin kept for the work after it.
    private static final Duration CALL_TIME = Duration.ofSeconds(1);
    // The longest the calls made again may take, in all, to reach the record.
    private static final Duration RETRYING = Duration.ofMinutes(3);
    // The most stepping sessions kept on the node, set so the test doesn't depend on the machine's free temp space.
    private static final int KEPT_ON_NODE = 4;

    @Inject
    private ConfigMapperSpy configMapperSpy;

    @AfterEach
    void restoreTheConfig() {
        configMapperSpy.setConfigValueMappers(Map.of());
    }

    @Test
    void aCallCutBeforeADeepRecordIsReachedIsCarriedOnByTheCallsMadeAgain() {
        createFeed(BUILD, FEED);
        final long stream = storeParts(FEED, parts());
        final String converter = saveTextConverter(BUILD, FEED, CSV_SPLITTER);
        final String xslt = saveXslt(BUILD, FEED + "-Events", CSV_XSLT);
        final String pipelineUuid = uuidOf(agreed("create_pipeline", args("build", BUILD, "name", FEED + "-Events",
                "template_uuid", templateUuid("translation", "Event Data (Text)"), "set_properties", List.of(
                        docProperty("dsParser", "textConverter", converter, "TextConverter"),
                        docProperty("translationFilter", "xslt", xslt, "XSLT")))));
        final Map<String, Object> deep = Map.of("stream", stream, "part", PARTS - 1, "record", DEEP_RECORD);
        withCallTimeLimit(CALL_TIME);

        final Map<String, Object> first = json("step_records", args("pipeline_uuid", pipelineUuid,
                "locations", List.of(deep)));
        dump("step_records, first call", first);
        assertThat(first).containsEntry("verdict", "blocking").containsEntry("stopped_early", true)
                .satisfies(result -> assertThat(number(result.get("records_stepped"))).isZero());
        final Map<String, Object> notReached = list(first, "records_not_reached").getFirst();
        assertThat(number(notReached.get("part"))).isEqualTo(PARTS - 1);
        assertThat(number(notReached.get("record"))).isEqualTo(DEEP_RECORD);
        assertThat(String.valueOf(first.get("hint"))).startsWith("No record was stepped")
                .contains("the stepping session is kept");

        // Made again, each call carries on in the session kept, until the record is stepped.
        final List<Object> reached = new ArrayList<>();
        reached.add(notReached.get("capture_reached"));
        final Instant giveUp = Instant.now().plus(RETRYING);
        Map<String, Object> again = first;
        while (number(again.get("records_stepped")) == 0 && Instant.now().isBefore(giveUp)) {
            again = json("step_records", args("pipeline_uuid", pipelineUuid, "locations", List.of(deep)));
            if (again.get("records_not_reached") != null) {
                reached.add(list(again, "records_not_reached").getFirst().get("capture_reached"));
            }
        }
        dump("step_records, capture reached by each call", reached);
        assertThat(again).as("stepped after %s calls: %s", reached.size(), again)
                .containsEntry("verdict", "clean")
                .doesNotContainKey("records_not_reached");
        assertThat(number(again.get("records_stepped"))).isEqualTo(1);

        // The session is kept after a walk that found its record too (seen 2026-12-04: the next record captured the
        // stream again from part 0), so the next record is stepped in one call.
        final Map<String, Object> next = json("step_records", args("pipeline_uuid", pipelineUuid,
                "locations", List.of(Map.of("stream", stream, "part", PARTS - 1, "record", DEEP_RECORD + 1))));
        dump("step_records, the next record", next);
        assertThat(next).as("the next record, in one call: %s", next).doesNotContainKey("records_not_reached");
        assertThat(number(next.get("records_stepped"))).isEqualTo(1);

        // And across a code edit: Stroom reprocesses the record with the new code from the capture it has.
        final Map<String, Object> edited = json("step_pipeline", args("pipeline_uuid", pipelineUuid,
                "stream_id", stream, "part", PARTS - 1, "record", DEEP_RECORD + 1,
                "draft_code", Map.of("translationFilter", CSV_XSLT.replace("<Generator>e2e-translation</Generator>",
                        "<Generator>e2e-edited</Generator>"))));
        dump("step_pipeline, the next record with edited code", edited);
        assertThat(edited).as("the edited code's step, in one call: %s", edited).containsKey("elements");
        assertThat(String.valueOf(map(map(edited, "elements"), "translationFilter").get("output")))
                .contains("<Generator>e2e-edited</Generator>")
                .doesNotContain("e2e-translation");
    }

    // The stream's parts, each a CSV with its header line and as many records.
    private static List<Map.Entry<Map<String, String>, String>> parts() {
        final List<Map.Entry<Map<String, String>, String>> parts = new ArrayList<>();
        for (int part = 0; part < PARTS; part++) {
            final StringBuilder text = new StringBuilder(HEADER);
            for (int record = 0; record < RECORDS_A_PART; record++) {
                text.append("2026-09-28T10:")
                        .append(String.format("%02d:%02d", (record / 60) % 60, record % 60))
                        .append(",user").append(record % 50)
                        .append(",ws").append(part)
                        .append(",10.0.").append(part).append('.').append(record % 250)
                        .append(record % 7 == 0
                                ? ",fail"
                                : ",ok")
                        .append('\n');
            }
            parts.add(Map.entry(Map.of("Feed", FEED), text.toString()));
        }
        return parts;
    }

    // Gives each call this long for stepping, besides the margin kept for its work after; and keeps sessions whatever
    // the test machine's temp space (by default none are kept with too little: SteppingNodeCap).
    private void withCallTimeLimit(final Duration stepping) {
        configMapperSpy.setConfigValueMapper(AiConfig.class, config -> {
            final PropertyPath path = Objects.requireNonNullElse(config.getBasePath(),
                    PropertyPath.fromParts("stroom", "ai"));
            return AbstractConfigUtil.mutateTree(config, path, Map.of(path.merge("workspace"),
                    new AiWorkspaceConfig(null, null, null, null, null, null,
                            StroomDuration.of(stepping.plusSeconds(10)), null, null, null, null, null, null, null,
                            null, null, null, null),
                    path.merge("stepping"), new AiSteppingConfig(KEPT_ON_NODE, null)));
        });
    }
}
