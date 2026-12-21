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
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class TestFocusedLooks {

    private static final String LOOK = "You place";
    private static final String TYPE_ID = "Authorise-GroupMemberAdded";
    private static final List<String> DATA = List.of("TargetUserName (18/18, e.g. 'Domain Admins')",
            "Result (18/18, e.g. 'Success')", "Extra (3/18, e.g. 'x')");

    @Test
    void theFieldsTheLookPlacesArePlacementsBelowTheActionElementAndThoseKeptAsDataAreLeftOut() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, "Here: {\"TargetUserName\": "
                + "\"EventDetail/Authorise/AddGroups/Group/Name\", \"Result\": {\"path\": \"Outcome/Success\", "
                + "\"map\": {\"Success\": true}}, \"Extra\": \"Data\"}"));

        final Map<String, List<Map<String, Object>>> placements = FocusedLooks.placements(sideCalls, "build-1",
                catalogue(type(TYPE_ID, "Authorise")), check(TYPE_ID, "Authorise", DATA));

        assertThat(placements).containsOnlyKeys(TYPE_ID);
        assertThat(placements.get(TYPE_ID)).containsExactly(
                Map.of("path", "AddGroups/Group/Name", "field", "TargetUserName"),
                // The map's values as strings, as a placement takes them (a model answers true for "true").
                Map.of("path", "Outcome/Success", "field", "Result", "map", Map.of("Success", "true")));
    }

    @Test
    void theFieldsStillOpenAreSaidToActOn() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK,
                "{\"TargetUserName\": \"AddGroups/Group/Name\"}"));

        final Map<String, Object> look = FocusedLooks.of(sideCalls, "build-2", catalogue(type(TYPE_ID, "Authorise")),
                check(TYPE_ID, "Authorise", DATA)).orElseThrow();

        assertThat(look.get("by_type")).isEqualTo(Map.of(TYPE_ID, Map.of("TargetUserName", "AddGroups/Group/Name")));
        assertThat((String) look.get("open")).contains("(1): " + TYPE_ID + ": TargetUserName -> AddGroups/Group/Name.");
    }

    @Test
    void aPlacementTheVettingSetAsideIsNotSaidToActOn() {
        // The open list would otherwise tell the agent to place one the user had been asked about. Left out by its key
        // as the look gave the path or as it was resolved below the action element.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK,
                "{\"TargetUserName\": \"AddGroups/Group/Name\", \"Result\": \"Group/Id\", "
                + "\"Extra\": \"Outcome/Description\"}"));

        final Map<String, Object> look = FocusedLooks.of(sideCalls, "build-set-aside",
                catalogue(type(TYPE_ID, "Authorise")), check(TYPE_ID, "Authorise", DATA),
                Set.of(TYPE_ID + " AddGroups/Group/Name", TYPE_ID + " AddGroups/Group/Id")).orElseThrow();

        assertThat(look.get("by_type")).isEqualTo(Map.of(TYPE_ID, Map.of("Extra", "Outcome/Description")));
        assertThat((String) look.get("open")).contains("(1): " + TYPE_ID + ": Extra -> Outcome/Description.");
        assertThat(FocusedLooks.of(sideCalls, "build-set-aside", catalogue(type(TYPE_ID, "Authorise")),
                check(TYPE_ID, "Authorise", DATA), Set.of(TYPE_ID + " AddGroups/Group/Name",
                        TYPE_ID + " AddGroups/Group/Id", TYPE_ID + " Outcome/Description"))).isEmpty();
    }

    @Test
    void aTypeAskedAgainUnchangedInTheSameBuildIsNotAskedAgain() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, "{\"Extra\": \"Outcome/Description\"}"));
        final Catalogue catalogue = catalogue(type(TYPE_ID, "Authorise"));
        final CatalogueCheckResult check = check(TYPE_ID, "Authorise", DATA);

        FocusedLooks.placements(sideCalls, "build-3", catalogue, check);
        FocusedLooks.placements(sideCalls, "build-3", catalogue, check);
        assertThat(sideCalls.calls()).isEqualTo(1);

        // Another build's look is its own.
        FocusedLooks.placements(sideCalls, "build-4", catalogue, check);
        assertThat(sideCalls.calls()).isEqualTo(2);
    }

    @Test
    void noModelToCallOrAnUnreadableAnswerPlacesNothing() {
        final Catalogue catalogue = catalogue(type(TYPE_ID, "Authorise"));
        final CatalogueCheckResult check = check(TYPE_ID, "Authorise", DATA);

        assertThat(FocusedLooks.placements(ModelSideCalls.NONE, "build-5", catalogue, check)).isEmpty();
        assertThat(FocusedLooks.of(ModelSideCalls.NONE, "build-5", catalogue, check)).isEmpty();
        assertThat(FocusedLooks.placements(new StubSideCalls(Map.of(LOOK, "I can't tell.")), "build-6", catalogue,
                check)).isEmpty();
        assertThat(FocusedLooks.placements(new StubSideCalls(Map.of(LOOK, "{not json")), "build-7", catalogue,
                check)).isEmpty();
    }

    @Test
    void theLookIsAskedOnlyForTheFieldsItWouldPlace() {
        // Answering every field, most of them "Data", made a type with many fields run past the answer's tokens.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, "{}"));

        FocusedLooks.placements(sideCalls, "build-9", catalogue(type(TYPE_ID, "Authorise")),
                check(TYPE_ID, "Authorise", DATA));

        assertThat(sideCalls.systems()).singleElement().satisfies(system -> {
            assertThat(system).contains("only the fields you would place");
            assertThat(system).contains("Leave out every field that stays as Data");
            assertThat(system).doesNotContain("or \"Data\"");
        });
    }

    @Test
    void aPathIsSaidBelowTheActionElement() {
        assertThat(FocusedLooks.pathOf("EventDetail/Authenticate/Outcome/Success")).isEqualTo("Outcome/Success");
        assertThat(FocusedLooks.pathOf(Map.of("path", " Outcome/Reason "))).isEqualTo("Outcome/Reason");
        assertThat(FocusedLooks.pathOf("User/Id")).isEqualTo("User/Id");
    }

    private static Catalogue catalogue(final Map<String, Object> type) {
        final Map<String, Object> add = new LinkedHashMap<>(type);
        add.put("op", "add");
        final CatalogueProposals.Applied applied = CatalogueProposals.apply(
                Catalogue.fromJson(Map.of("event_types", List.of())), List.of(add));
        assertThat(applied.refused()).isEmpty();
        return applied.catalogue();
    }

    private static Map<String, Object> type(final String typeId, final String detail) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("title", typeId.replace('-', ' '));
        type.put("description", "Test: " + typeId);
        type.put("event_detail", detail);
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "EventID", "equals", "1")),
                "names", List.of())));
        type.put("basis", "agent_knowledge");
        type.put("confidence", "high");
        return type;
    }

    // A check whose typing gives the event type the Data fields to account for.
    private static CatalogueCheckResult check(final String typeId, final String detail, final List<String> data) {
        final CatalogueCheckResult.DataToAccount toAccount = new CatalogueCheckResult.DataToAccount(data, List.of(),
                List.of(), detail, List.of("Outcome (Success, Description)", "Group (Name, Id)"), Map.of());
        return new CatalogueCheckResult(Map.of(), List.of(), CatalogueCheckResult.Uncatalogued.NONE,
                CatalogueCheckResult.Unparsed.NONE, List.of(), List.of(), List.of(), List.of(), List.of(),
                Map.of(typeId, new CatalogueCheckResult.Typing(0, data.size(), Map.of(), 0, toAccount)));
    }

    // Side calls answering by the question's instructions (its system prompt's start), counting the calls.
    private static final class StubSideCalls implements ModelSideCalls {

        private final Map<String, String> answers;
        private final AtomicInteger calls = new AtomicInteger();
        private final List<String> systems = new CopyOnWriteArrayList<>();

        private StubSideCalls(final Map<String, String> answers) {
            this.answers = answers;
        }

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
            calls.incrementAndGet();
            systems.add(question.system());
            return answers.entrySet().stream()
                    .filter(entry -> question.system().startsWith(entry.getKey()))
                    .map(entry -> new Answer(entry.getValue(), 0, 0))
                    .findFirst()
                    .orElse(new Answer("{}", 0, 0));
        }

        private int calls() {
            return calls.get();
        }

        private List<String> systems() {
            return systems;
        }
    }
}
