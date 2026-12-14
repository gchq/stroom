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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.KeepFieldsRule;
import stroom.ai.impl.tools.timeline.TimelineKeptFields.Asked;
import stroom.ai.impl.tools.timeline.TimelineKeptFields.Kept;
import stroom.ai.impl.tools.timeline.TimelineKeptFields.SourceFields;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestTimelineKeptFields {

    private static final Asked SKILL_PROXY = new Asked(new KeepFieldsRule("Proxy", List.of("bytes_out",
            "destination.domain"), null), "the skill 'staging'");
    private static final Asked EVERY = new Asked(new KeepFieldsRule(InstructionRules.ANY_SOURCE,
            List.of("bytes_out", "nowhere"), null), TimelineKeptFields.FROM_CALL);

    @Test
    void eachSourceKeepsTheFieldsOfTheLinesForItOrEverySourceThatItsIndexHas() {
        final Kept kept = TimelineKeptFields.choose(List.of(
                new SourceFields("Proxy", "proxy-uuid", Set.of("bytes_out", "destination.domain"), List.of(
                        SKILL_PROXY, EVERY)),
                new SourceFields("Endpoint", "endpoint-uuid", Set.of("process.name"), List.of(SKILL_PROXY,
                        EVERY))), TimelineTables.EVENT_COLUMNS);

        // Each field once; the Endpoint lacks bytes_out, which another source has, so nothing is said of it.
        assertThat(kept.of(0)).containsExactly("bytes_out", "destination.domain");
        assertThat(kept.of(1)).isEmpty();
        assertThat(kept.of(2)).isEmpty();
        assertThat(kept.columns()).containsExactly("bytes_out", "destination.domain");
        assertThat(kept.notes()).containsExactly(
                "nowhere (the call's keep_fields): no source has such a field, so it isn't kept.");
    }

    @Test
    void aFieldALineNamesForAnIndexThatLacksItIsSaidWithWhereItCameFrom() {
        final Kept kept = TimelineKeptFields.choose(List.of(new SourceFields("Proxy", "proxy-uuid",
                Set.of("bytes_out"), List.of(SKILL_PROXY))), TimelineTables.EVENT_COLUMNS);

        assertThat(kept.of(0)).containsExactly("bytes_out");
        assertThat(kept.notes()).containsExactly("destination.domain (the skill 'staging'): Proxy has no such field, "
                                                 + "so it isn't kept.");
    }

    @Test
    void atMostTenAreKeptOfASourceAndTheRestSaid() {
        final List<String> fields = IntStream.rangeClosed(1, 12).mapToObj(i -> "f" + i).toList();
        final Kept kept = TimelineKeptFields.choose(List.of(new SourceFields("Proxy", "proxy-uuid",
                        Set.copyOf(fields), List.of(new Asked(new KeepFieldsRule("proxy-uuid", fields, "/"),
                        "the AGENTS doc in /")))), TimelineTables.EVENT_COLUMNS);

        assertThat(kept.of(0)).hasSize(InstructionRules.MAX_KEPT_FIELDS).startsWith("f1").endsWith("f10");
        assertThat(kept.notes()).containsExactly("Proxy: at most 10 fields are kept of a source, so f11, f12 "
                                                 + "aren't.");
    }

    @Test
    void anObjectOrArrayOfObjectsNamedIsKeptWholeAndCountsTowardsTheCap() {
        final Asked asked = new Asked(new KeepFieldsRule(InstructionRules.ANY_SOURCE, List.of("Recipients",
                "Recipients.Name", "Subject"), null), TimelineKeptFields.FROM_CALL);
        final Kept kept = TimelineKeptFields.choose(List.of(new SourceFields("Mail", "mail-uuid",
                Set.of("Recipients.Name", "Subject"), List.of(asked), Set.of("Recipients"))),
                TimelineTables.EVENT_COLUMNS);

        assertThat(kept.of(0)).containsExactly("Recipients.Name", "Subject");
        assertThat(kept.wholeOf(0)).containsExactly("Recipients");
        assertThat(kept.wholeFields()).containsExactly("Recipients");
        // Not a column of events.csv.
        assertThat(kept.columns()).containsExactly("Recipients.Name", "Subject");
        assertThat(kept.notes()).isEmpty();
        // A call's object no source has is unknown; one a source has isn't.
        assertThat(TimelineKeptFields.unknownOfCall(List.of("Recipients", "Nope"), List.of(new SourceFields("Mail",
                "mail-uuid", Set.of("Recipients.Name"), List.of(), Set.of("Recipients"))))).containsExactly("Nope");

        final List<String> many = IntStream.rangeClosed(1, 10).mapToObj(i -> "f" + i).toList();
        final List<String> asks = new ArrayList<>(many);
        asks.add("Recipients");
        final Kept full = TimelineKeptFields.choose(List.of(new SourceFields("Mail", "mail-uuid", Set.copyOf(many),
                List.of(new Asked(new KeepFieldsRule(InstructionRules.ANY_SOURCE, asks, null),
                        TimelineKeptFields.FROM_CALL)), Set.of("Recipients"))), TimelineTables.EVENT_COLUMNS);
        assertThat(full.wholeOf(0)).isEmpty();
        assertThat(full.notes()).singleElement().asString().contains("so Recipients aren't");
    }

    @Test
    void aFieldNamedAsOneOfTheTimelinesOwnColumnsIsNotKeptAsOne() {
        final Kept kept = TimelineKeptFields.choose(List.of(new SourceFields("Proxy", "proxy-uuid",
                Set.of("host", "bytes"), List.of(new Asked(new KeepFieldsRule(InstructionRules.ANY_SOURCE,
                        List.of("host", "bytes"), null), TimelineKeptFields.FROM_CALL)))),
                TimelineTables.EVENT_COLUMNS);

        assertThat(kept.columns()).containsExactly("bytes");
        assertThat(kept.notes()).containsExactly("host: events.csv has a column of its own of that name, so the "
                                                 + "field isn't kept as one.");
    }

    @Test
    void nothingAskedKeepsNothingAndTheCallsUnknownFieldsAreFound() {
        final SourceFields proxy = new SourceFields("Proxy", "proxy-uuid", Set.of("bytes_out"), List.of());

        assertThat(TimelineKeptFields.choose(List.of(proxy), TimelineTables.EVENT_COLUMNS).isEmpty()).isTrue();
        assertThat(Kept.NONE.of(0)).isEmpty();
        assertThat(TimelineKeptFields.unknownOfCall(List.of("bytes_out", "nowhere"), List.of(proxy)))
                .containsExactly("nowhere");
        assertThat(TimelineKeptFields.unknownOfCall(List.of(), List.of(proxy))).isEmpty();
    }
}
