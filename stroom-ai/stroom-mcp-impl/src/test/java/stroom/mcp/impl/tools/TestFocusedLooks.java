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
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFocusedLooks {

    private static final String LOOK = "You place";
    private static final String TYPE_ID = "Authorise-GroupMemberAdded";
    private static final List<String> DATA = List.of("TargetUserName (18/18, e.g. 'Domain Admins')",
            "Result (18/18, e.g. 'Success')", "Extra (3/18, e.g. 'x')");

    @Test
    void theFieldsTheLookPlacesArePlacementsBelowTheActionElementAndThoseKeptAsDataAreLeftOut() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, "Here: {\"placements\": [{\"field\": "
                + "\"TargetUserName\", \"path\": \"EventDetail/Authorise/AddGroups/Group/Name\", \"map\": []}, "
                + "{\"field\": \"Result\", \"path\": \"Outcome/Success\", \"map\": [{\"value\": \"Success\", "
                + "\"to\": true}]}, {\"field\": \"Extra\", \"path\": \"Data\", \"map\": []}], \"lists\": [], "
                + "\"pairs\": []}"));

        final Map<String, List<Map<String, Object>>> placements = FocusedLooks.placements(sideCalls, "build-1",
                catalogue(type(TYPE_ID, "Authorise")), check(TYPE_ID, "Authorise", DATA));

        assertThat(placements).containsOnlyKeys(TYPE_ID);
        assertThat(placements.get(TYPE_ID)).containsExactly(
                Map.of("path", "AddGroups/Group/Name", "field", "TargetUserName"),
                // The map's values as strings, as a placement takes them (a model answers true for "true").
                Map.of("path", "Outcome/Success", "field", "Result", "map", Map.of("Success", "true")));
    }

    @Test
    void eachObjectIsNamedInTheQuestionNeverAsAnObjectOrWhereTheCheckSaysItsLeaves() {
        // Said as "object" with its leaves in check.objects_all, a model answered the word for the element
        // ('Authorise/object') and put a list's members in a different object.
        final List<String> questions = new CopyOnWriteArrayList<>();
        final StubSideCalls sideCalls = new StubSideCalls(question -> {
            questions.add(question.user());
            return placements("TargetUserName", "AddGroups/Group/Name");
        });
        final Map<String, String> objects = new LinkedHashMap<>();
        objects.put(CatalogueCheckResult.EVERY_OBJECT, "Id, Name");
        objects.put("User", "EmailAddress");
        objects.put("Group", CatalogueCheckResult.ONLY_WHAT_EVERY_OBJECT_HAS);
        final CatalogueCheckResult.DataToAccount toAccount = new CatalogueCheckResult.DataToAccount(DATA, List.of(),
                List.of(), "Authorise", List.of(
                CatalogueCheckResult.ONE_OF_THE_OBJECTS + "User, Group" + CatalogueCheckResult.OBJECTS_SAID_END,
                "AddGroups: Group/{Id, Name}; " + CatalogueCheckResult.ONE_OR_MORE_OF_THE_OBJECTS + "User"
                + CatalogueCheckResult.OBJECTS_SAID_END), objects);

        FocusedLooks.of(sideCalls, "build-objects", catalogue(type(TYPE_ID, "Authorise")),
                check(TYPE_ID, toAccount)).orElseThrow();

        assertThat(questions).singleElement().asString()
                .contains("""
                        whose children are:
                        - one of User, Group (the element the action is on; each one's leaves below)
                        - AddGroups: Group/{Id, Name}; one or more of User (each one's leaves below)
                        - every one of the 2 elements above has: Id, Name
                        - User: EmailAddress
                        - Group: only what every one has
                        """)
                .doesNotContainIgnoringCase("object");
    }

    @Test
    void theLookTheReviewAndTheVettingAreEachToldWhereAGroupsMemberAndTheGroupGo() {
        // Not told, they put a member added to a role under Authorise/Object and kept the role's name, in a list of
        // changed properties, as Data.
        assertThat(List.of(FocusedLooks.SYSTEM, FocusedJudge.SYSTEM, PlacementVetting.SYSTEM)).allSatisfy(system ->
                assertThat(system).contains("an account added to (or removed from) a group or role is the action "
                                            + "element's User (e.g. Authorise/User); the group or role is "
                                            + "AddGroups/Group (RemoveGroups/Group), its name at Group/Name, also "
                                            + "when that name sits in a list of modified properties."));
    }

    @Test
    void theFieldsStillOpenAreSaidToActOn() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK,
                placements("TargetUserName", "AddGroups/Group/Name")));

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
                placements("TargetUserName", "AddGroups/Group/Name", "Result", "Group/Id", "Extra",
                        "Outcome/Description")));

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
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, placements("Extra", "Outcome/Description")));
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
    void anUnreadableAnswerIsAskedAgainSaidAndNeverKeptAsOneThatPlacesNothing() {
        // Kept as an empty answer, the type's fields would never be looked at again in the build.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, "I can't tell."));
        final Catalogue catalogue = catalogue(type(TYPE_ID, "Authorise"));
        final CatalogueCheckResult check = check(TYPE_ID, "Authorise", DATA);
        final SideCallRun run = new SideCallRun();

        assertThat(FocusedLooks.placements(sideCalls, "build-unreadable", catalogue, check, run)).isEmpty();
        assertThat(sideCalls.calls()).as("asked once more").isEqualTo(2);
        assertThat(run.said()).singleElement().asString()
                .startsWith("The focused look couldn't be had for 1 event type(s): " + TYPE_ID + " (the model's "
                            + "answer couldn't be read, twice)");

        // Not asked again in the same call; asked again in the next.
        FocusedLooks.of(sideCalls, "build-unreadable", catalogue, check, Set.of(), run);
        assertThat(sideCalls.calls()).isEqualTo(2);
        FocusedLooks.placements(sideCalls, "build-unreadable", catalogue, check, new SideCallRun());
        assertThat(sideCalls.calls()).isEqualTo(4);
    }

    @Test
    void aReadableAnswerPlacingNothingIsKept() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK,
                "```json\n{\"placements\": [], \"lists\": [], \"pairs\": []}\n```"));
        final Catalogue catalogue = catalogue(type(TYPE_ID, "Authorise"));
        final CatalogueCheckResult check = check(TYPE_ID, "Authorise", DATA);

        assertThat(FocusedLooks.placements(sideCalls, "build-none-placed", catalogue, check)).isEmpty();
        assertThat(FocusedLooks.placements(sideCalls, "build-none-placed", catalogue, check)).isEmpty();
        assertThat(sideCalls.calls()).isEqualTo(1);
    }

    @Test
    void theLookIsAskedWithAStrictSchemaOfItsAnswer() {
        TestSideCallJson.assertStrict(FocusedLooks.SCHEMA);
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, "{}"));

        FocusedLooks.placements(sideCalls, "build-schema", catalogue(type(TYPE_ID, "Authorise")),
                check(TYPE_ID, "Authorise", DATA));

        assertThat(sideCalls.schemas()).containsExactly(FocusedLooks.SCHEMA);
    }

    @Test
    void listsAndPairsAreReadFromTheirRows() {
        final FocusedLooks.Look look = FocusedLooks.read("{\"placements\": [], \"lists\": [{\"field\": \"Groups\", "
                + "\"each\": \"AddGroups/Group\", \"fields\": [{\"key\": \"Name\", \"path\": \"Name\"}]}], "
                + "\"pairs\": [{\"field\": \"Settings\", \"pairs\": [{\"name\": \"Reason\", \"path\": "
                + "\"Outcome/Description\"}]}]}", List.of("Groups", "Settings"));

        assertThat(look.placed()).isEqualTo(Map.of(
                "Groups", Map.of("each", "AddGroups/Group", "fields", Map.of("Name", "Name")),
                "Settings", Map.of("pairs", Map.of("Reason", "Outcome/Description"))));
        assertThat(FocusedLooks.asPlacements("Settings", look.placed().get("Settings"))).containsExactly(
                Map.of("path", "Outcome/Description", "pair", Map.of("list", "Settings", "name", "Reason")));
        assertThat(FocusedLooks.read("{\"answer\": \"none\"}", List.of("Groups"))).as("none of its lists")
                .isNull();
        assertThat(FocusedLooks.read("{}", List.of("Groups"))).isEqualTo(new FocusedLooks.Look(Map.of(),
                List.of()));
    }

    @Test
    void aRowsFieldIsMatchedInAnyCaseOrWithoutItsEventStartWhereOnlyOneMatchesElseSaidAsUnmatched() {
        // Otherwise a row naming targetusername for TargetUserName is dropped without a word.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, placements("targetusername",
                "AddGroups/Group/Name", "event.Result", "Outcome/Description", "Nope", "Group/Id")));
        final SideCallRun run = new SideCallRun();

        final Map<String, List<Map<String, Object>>> placements = FocusedLooks.placements(sideCalls,
                "build-matching", catalogue(type(TYPE_ID, "Authorise")), check(TYPE_ID, "Authorise", DATA), run);

        assertThat(placements.get(TYPE_ID)).containsExactly(
                Map.of("path", "AddGroups/Group/Name", "field", "TargetUserName"),
                Map.of("path", "Outcome/Description", "field", "Result"));
        assertThat(run.said()).containsExactly(TYPE_ID + ": the focused look named field(s) it wasn't asked "
                                               + "about, left out: Nope.");
    }

    @Test
    void anAskedFieldIsOnlyTakenWhereOneMatches() {
        final List<String> fields = List.of("event.User", "event.user", "Name", "event.Host", "Host");

        assertThat(FocusedLooks.askedField("Name", fields)).isEqualTo("Name");
        assertThat(FocusedLooks.askedField("NAME", fields)).isEqualTo("Name");
        assertThat(FocusedLooks.askedField("event.Name", fields)).isEqualTo("Name");
        assertThat(FocusedLooks.askedField("Host", fields)).isEqualTo("Host");
        assertThat(FocusedLooks.askedField("EVENT.USER", fields)).as("two in any case").isNull();
        assertThat(FocusedLooks.askedField("user", fields)).as("two without the start").isNull();
        assertThat(FocusedLooks.askedField("host", fields)).as("one in any case").isEqualTo("Host");
        assertThat(FocusedLooks.askedField("Other", fields)).isNull();
    }

    @Test
    void aLookNotAnsweredWithinTheWaitIsGivenUpOnWithoutWaitingForIt() {
        // Waited for to its end, a hung side call held the tool past its wait.
        final StubSideCalls sideCalls = new StubSideCalls(question -> {
            try {
                Thread.sleep(60_000);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ModelSideCalls.SideCallException("interrupted");
            }
            return "{}";
        });
        final SideCallRun run = new SideCallRun(Duration.ofMillis(200));
        final long start = System.nanoTime();

        assertThat(FocusedLooks.placements(sideCalls, "build-hung", catalogue(type(TYPE_ID, "Authorise")),
                check(TYPE_ID, "Authorise", DATA), run)).isEmpty();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        assertThat(run.said()).singleElement().asString().contains(TYPE_ID + " (no answer within 200 ms)");
    }

    @Test
    void aStoppedRunStopsTheLook() {
        // A stop swallowed as a look that couldn't be had would let a stopped run carry on.
        final StubSideCalls stopped = new StubSideCalls(question -> {
            throw new TaskTerminatedException();
        });
        assertThatThrownBy(() -> FocusedLooks.placements(stopped, "build-stopped", catalogue(type(TYPE_ID,
                "Authorise")), check(TYPE_ID, "Authorise", DATA))).isInstanceOf(TaskTerminatedException.class);

        final StubSideCalls slow = new StubSideCalls(question -> {
            try {
                Thread.sleep(60_000);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "{}";
        });
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> FocusedLooks.placements(slow, "build-interrupted", catalogue(type(TYPE_ID,
                    "Authorise")), check(TYPE_ID, "Authorise", DATA))).isInstanceOf(TaskTerminatedException.class);
            assertThat(Thread.currentThread().isInterrupted()).as("the interrupt kept").isTrue();
        } finally {
            Thread.interrupted();
        }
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
    void aLookAnsweringNoneInWordsPlacesNothing() {
        assertThat(FocusedLooks.asPlacements("Time", "none (time is written elsewhere for every event)")).isEmpty();
        assertThat(FocusedLooks.asPlacements("Noise", "Data (noise)")).isEmpty();
        assertThat(FocusedLooks.asPlacements("Sources", "DataSources/DataSource")).containsExactly(
                Map.of("path", "DataSources/DataSource", "field", "Sources"));
    }

    @Test
    void aPathOutsideTheActionElementOrWithWordsAfterItPlacesNothing() {
        // A review answered "EventTime/TimeCreated (outside the action element)" for the time field: taken as a path
        // below the action element, it was held back as a JSON key run into the path's string.
        assertThat(FocusedLooks.asPlacements("event.@timestamp", "EventTime/TimeCreated (outside the action element)"))
                .isEmpty();
        assertThat(FocusedLooks.asPlacements("event.@timestamp", "EventTime/TimeCreated")).isEmpty();
        assertThat(FocusedLooks.asPlacements("user", "EventSource/User/Id")).isEmpty();
        assertThat(FocusedLooks.asPlacements("type", "EventDetail/TypeId")).isEmpty();
        assertThat(FocusedLooks.asPlacements("reason", "Outcome/Reason (when it failed)")).isEmpty();
        assertThat(FocusedLooks.placed("EventTime/TimeCreated (outside the action element)")).isFalse();
        // Below the action element, as before; an element whose name starts as one outside does too.
        assertThat(FocusedLooks.asPlacements("reason", "EventDetail/Search/Outcome/Reason")).containsExactly(
                Map.of("path", "Outcome/Reason", "field", "reason"));
        assertThat(FocusedLooks.placed("Outcome/Data[@Name='a b']")).isTrue();
        assertThat(FocusedLooks.placed("EventTimes/Value")).isTrue();
        // A list's key placed outside the action element is left out of the group.
        assertThat(FocusedLooks.asPlacements("event.Target", Map.of("each", "User", "fields",
                Map.of("ID", "EventSource/User/Id")))).isEmpty();
    }

    @Test
    void aPathIsSaidBelowTheActionElement() {
        assertThat(FocusedLooks.pathOf("EventDetail/Authenticate/Outcome/Success")).isEqualTo("Outcome/Success");
        assertThat(FocusedLooks.pathOf(Map.of("path", " Outcome/Reason "))).isEqualTo("Outcome/Reason");
        assertThat(FocusedLooks.pathOf("User/Id")).isEqualTo("User/Id");
    }

    /// A look's answer, as its schema has it, from where it places each field keyed by the field's name: a path; a
    /// path with a map, `{"path": ..., "map": {<value>: <the element's>}}`; a list's items, `{"each": ...,
    /// "fields": {<key>: <path>}}`; or a name/value list's pairs, `{"pairs": {<name>: <path>}}`.
    ///
    /// @param keyed Where the look places each field, by field.
    /// @return The answer.
    static String answer(final String keyed) {
        final List<Map<String, Object>> placements = new ArrayList<>();
        final List<Map<String, Object>> lists = new ArrayList<>();
        final List<Map<String, Object>> pairs = new ArrayList<>();
        JsonUtil.readValue(keyed, Map.class).forEach((field, to) -> {
            final Map<String, Object> row = new LinkedHashMap<>();
            row.put("field", field);
            if (to instanceof final Map<?, ?> given && given.containsKey("each")) {
                row.put("each", given.get("each"));
                row.put("fields", rows((Map<?, ?>) given.get("fields"), "key", "path"));
                lists.add(row);
            } else if (to instanceof final Map<?, ?> given && given.containsKey("pairs")) {
                row.put("pairs", rows((Map<?, ?>) given.get("pairs"), "name", "path"));
                pairs.add(row);
            } else if (to instanceof final Map<?, ?> given) {
                row.put("path", given.get("path"));
                row.put("map", rows((Map<?, ?>) given.get("map"), "value", "to"));
                placements.add(row);
            } else {
                row.put("path", to);
                row.put("map", List.of());
                placements.add(row);
            }
        });
        return JsonUtil.writeValueAsString(Map.of("placements", placements, "lists", lists, "pairs", pairs));
    }

    private static List<Map<String, Object>> rows(final Map<?, ?> map, final String key, final String value) {
        final List<Map<String, Object>> out = new ArrayList<>();
        if (map != null) {
            map.forEach((from, to) -> out.add(Map.of(key, String.valueOf(from), value, String.valueOf(to))));
        }
        return out;
    }

    // A look's answer placing each field (then its path) given.
    private static String placements(final String... fieldsAndPaths) {
        final StringBuilder out = new StringBuilder("{\"placements\": [");
        for (int i = 0; i < fieldsAndPaths.length; i += 2) {
            out.append(i == 0
                    ? ""
                    : ", ").append("{\"field\": \"").append(fieldsAndPaths[i]).append("\", \"path\": \"")
                    .append(fieldsAndPaths[i + 1]).append("\", \"map\": []}");
        }
        return out.append("], \"lists\": [], \"pairs\": []}").toString();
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
        return check(typeId, new CatalogueCheckResult.DataToAccount(data, List.of(), List.of(), detail,
                List.of("Outcome (Success, Description)", "Group (Name, Id)"), Map.of()));
    }

    // A check whose typing gives the event type the Data fields to account for as given.
    private static CatalogueCheckResult check(final String typeId, final CatalogueCheckResult.DataToAccount toAccount) {
        return new CatalogueCheckResult(Map.of(), List.of(), CatalogueCheckResult.Uncatalogued.NONE,
                CatalogueCheckResult.Unparsed.NONE, List.of(), List.of(), List.of(), List.of(), List.of(),
                Map.of(typeId, new CatalogueCheckResult.Typing(0, toAccount.data().size(), Map.of(), 0, toAccount)));
    }

    // Side calls answering by the question's instructions (its system prompt's start), counting the calls.
    private static final class StubSideCalls implements ModelSideCalls {

        private final Function<Question, String> answers;
        private final AtomicInteger calls = new AtomicInteger();
        private final List<String> systems = new CopyOnWriteArrayList<>();
        private final List<String> schemas = new CopyOnWriteArrayList<>();

        private StubSideCalls(final Map<String, String> answers) {
            this(question -> answers.entrySet().stream()
                    .filter(entry -> question.system().startsWith(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse("{}"));
        }

        private StubSideCalls(final Function<Question, String> answers) {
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
            if (question.schema() != null) {
                schemas.add(question.schema());
            }
            return new Answer(answers.apply(question), 0, 0);
        }

        private List<String> schemas() {
            return schemas;
        }

        private int calls() {
            return calls.get();
        }

        private List<String> systems() {
            return systems;
        }
    }
}
