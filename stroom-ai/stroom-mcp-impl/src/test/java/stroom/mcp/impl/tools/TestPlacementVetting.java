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

import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class TestPlacementVetting {

    private static final Pattern ID = Pattern.compile("(?m)^id (\\d+): ");
    private static final Map<String, List<Map<String, Object>>> PROPOSED = Map.of("T", List.of(
            Map.of("path", "User/Id", "field", "Who"),
            Map.of("path", "Outcome/Description", "field", "Why"),
            Map.of("path", "Outcome/Reason", "field", "How")));

    /// @param question A vetting's question.
    /// @return An answer keeping every placement it asks about.
    static String keepAll(final String question) {
        final List<String> verdicts = new ArrayList<>();
        final Matcher matcher = ID.matcher(question);
        while (matcher.find()) {
            verdicts.add("{\"id\": " + matcher.group(1) + ", \"verdict\": \"keep\", \"reason\": \"fine\"}");
        }
        return "{\"verdicts\": [" + String.join(", ", verdicts) + "]}";
    }

    @Test
    void theVerdictsAreReadFromTheirObjectOrAListAloneAndNoneIsNull() {
        assertThat(PlacementVetting.read("{\"verdicts\": [{\"id\": 1, \"verdict\": \"keep\"}]}"))
                .containsExactly(Map.of("id", 1, "verdict", "keep"));
        assertThat(PlacementVetting.read("Here: [{\"id\": 2, \"verdict\": \"check\"}]"))
                .containsExactly(Map.of("id", 2, "verdict", "check"));
        assertThat(PlacementVetting.read("I can't tell.")).isNull();
        assertThat(PlacementVetting.read("{\"answer\": \"keep all\"}")).isNull();
        TestSideCallJson.assertStrict(PlacementVetting.SCHEMA);
    }

    @Test
    void aPlacementGivenNoVerdictIsNotVettedSaidAndTheAnswerNotKept() {
        // A missing, unknown or malformed id, or a verdict other than keep, check or reject, mustn't be read as kept,
        // nor kept as the answer, which would leave the placement unvetted for good.
        final Counting sideCalls = new Counting(question -> "{\"verdicts\": [{\"id\": 1, \"verdict\": \"keep\", "
                + "\"reason\": \"fine\"}, {\"id\": \"two\", \"verdict\": \"keep\"}, {\"id\": 9, \"verdict\": "
                + "\"reject\"}, {\"id\": 3, \"verdict\": \"maybe\"}]}");
        final SideCallRun run = new SideCallRun();

        final Map<String, Map<String, PlacementVetting.Verdict>> vetted = PlacementVetting.vetted(sideCalls,
                "build-partial", null, null, PROPOSED, run);

        assertThat(vetted).isEqualTo(Map.of("T", Map.of("User/Id", new PlacementVetting.Verdict(
                PlacementVetting.Kind.KEEP, "fine"))));
        assertThat(run.said()).singleElement().asString().startsWith("The vetting's answer gave no verdict on 2 "
                                                                     + "placement(s)");
        PlacementVetting.vetted(sideCalls, "build-partial", null, null, PROPOSED, new SideCallRun());
        assertThat(sideCalls.asked).as("asked again").hasValue(2);
    }

    @Test
    void aWholeAnswerIsKept() {
        final Counting sideCalls = new Counting(question -> keepAll(question.user()));

        assertThat(PlacementVetting.vetted(sideCalls, "build-whole", null, null, PROPOSED).get("T")).hasSize(3);
        assertThat(PlacementVetting.vetted(sideCalls, "build-whole", null, null, PROPOSED).get("T")).hasSize(3);
        assertThat(sideCalls.asked).hasValue(1);
        assertThat(sideCalls.schemas).containsExactly(PlacementVetting.SCHEMA);
    }

    @Test
    void aVettingThatCouldntBeHadGivesNoVerdictAndIsSaid() {
        final Counting sideCalls = new Counting(question -> {
            throw new ModelSideCalls.SideCallException("the model is down");
        });
        final SideCallRun run = new SideCallRun();

        assertThat(PlacementVetting.vetted(sideCalls, "build-down", null, null, PROPOSED, run)).isEmpty();
        assertThat(run.said()).containsExactly("The vetting couldn't be had for 3 placement(s) (the model is down): "
                                               + TestSuggestedPlacements.HELD_BACK);
    }

    @Test
    void aVerdictIsReadWhateverItsCaseAndAnUnknownOneIsNone() {
        assertThat(PlacementVetting.Kind.of(" Reject ")).isEqualTo(PlacementVetting.Kind.REJECT);
        assertThat(PlacementVetting.Kind.of("CHECK")).isEqualTo(PlacementVetting.Kind.CHECK);
        assertThat(PlacementVetting.Kind.of("unsure")).isNull();
        assertThat(PlacementVetting.Kind.of(null)).isNull();
    }

    @Test
    void aGroupIsAskedWithEachKeysOwnValuesNotItsArraysRunTogether() {
        // The array's values run each item's keys together ('AAMk1\\InboxAAMk2'), and the vetting doubted groups for
        // that alone.
        final Map<String, List<String>> values = new LinkedHashMap<>();
        values.put("event.Folders", List.of("AAMk1\\Inbox", "AAMk2\\Sent Items"));
        values.put(CatalogueCheckResult.Typing.itemKey("event.Folders", "Id"), List.of("AAMk1", "AAMk2", "AAMk3",
                "AAMk4", "AAMk5"));
        values.put(CatalogueCheckResult.Typing.itemKey("event.Folders", "Path"), List.of("\\Inbox", "\\Sent Items"));
        final CatalogueCheckResult check = new CatalogueCheckResult(Map.of(), List.of(),
                CatalogueCheckResult.Uncatalogued.NONE, CatalogueCheckResult.Unparsed.NONE, List.of(), List.of(),
                List.of(), List.of(), List.of(), Map.of("View-Folders", new CatalogueCheckResult.Typing(0, 1, Map.of(),
                0, null, values)));
        final Map<String, Object> group = Map.of("path", "Folder", "for_each", Map.of("array", "event.Folders"),
                "fields", List.of(Map.of("path", "Id", "field", "Id"), Map.of("path", "Path", "field", "Path")));

        final String question = PlacementVetting.question(List.of(new PlacementVetting.Asked(1, "View-Folders",
                group)), null, check);

        assertThat(question).isEqualTo("""
                Event type View-Folders:
                id 1: field event.Folders[] -> Folder (Id -> Id, Path -> Path); values: Id: 'AAMk1', 'AAMk2', \
                'AAMk3', 'AAMk4'; Path: '\\Inbox', '\\Sent Items'""");
        // A key the check holds no values of: the array's values as before.
        final Map<String, Object> unknown = Map.of("path", "Folder", "for_each", Map.of("array", "event.Folders"),
                "fields", List.of(Map.of("path", "Name", "field", "DisplayName")));
        assertThat(PlacementVetting.question(List.of(new PlacementVetting.Asked(1, "View-Folders", unknown)), null,
                check)).endsWith("values: 'AAMk1\\Inbox', 'AAMk2\\Sent Items'");
    }

    @Test
    void aFixedValueIsAskedAsOneAndATypeNotInTheCatalogueByItsTypeIdAlone() {
        final String question = PlacementVetting.question(List.of(
                new PlacementVetting.Asked(1, "Gone-Type", Map.of("path", "Outcome/Success", "value", "false")),
                new PlacementVetting.Asked(2, "Gone-Type", Map.of("path", "User/Id", "field", "Who"))), null, null);

        assertThat(question).isEqualTo("""
                Event type Gone-Type:
                id 1: fixed value false -> Outcome/Success
                id 2: field Who -> User/Id""");
    }

    @Test
    void nothingIsAskedWhereThereIsNothingToVetOrNoSideCalls() {
        final AtomicInteger asked = new AtomicInteger();
        final ModelSideCalls sideCalls = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "the test model";
            }

            @Override
            public Answer ask(final Question question) {
                asked.incrementAndGet();
                return new Answer("[]", 0, 0);
            }
        };

        assertThat(PlacementVetting.vetted(sideCalls, "build-none", null, null, Map.of())).isEmpty();
        assertThat(PlacementVetting.vetted(null, "build-none", null, null,
                Map.of("T", List.of(Map.of("path", "User/Id", "field", "Who"))))).isEmpty();
        assertThat(asked).hasValue(0);
    }

    // Side calls answering by the given function, counting the calls and keeping the schemas asked with.
    private static final class Counting implements ModelSideCalls {

        private final Function<Question, String> answer;
        private final AtomicInteger asked = new AtomicInteger();
        private final List<String> schemas = new CopyOnWriteArrayList<>();

        private Counting(final Function<Question, String> answer) {
            this.answer = answer;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String via() {
            return "the counting model";
        }

        @Override
        public Answer ask(final Question question) {
            asked.incrementAndGet();
            schemas.add(question.schema());
            return new Answer(answer.apply(question), 0, 0);
        }
    }
}
