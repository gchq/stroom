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
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.validation.EventSchema;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFocusedJudge {

    private static final EventSchema SCHEMA = schema();
    private static final String REVIEW = "You review";
    private static final String MAP = "You map";
    private static final String TYPE_ID = "Authorise-GroupMemberAdded";
    private static final String VERDICT = "{\"action_element\": {\"verdict\": \"change\", \"should_be\": "
            + "\"Authenticate\", \"why\": \"a logon\"}, \"fields\": ["
            + "{\"field\": \"TargetUserName\", \"should_be\": \"EventDetail/Authorise/AddGroups/Group/Name\", "
            + "\"why\": \"the group\", \"confidence\": \"high\"}, "
            + "{\"field\": \"Medium\", \"should_be\": \"Outcome/Reason\", \"why\": \"?\", "
            + "\"confidence\": \"medium\"}, "
            + "{\"field\": \"ToData\", \"should_be\": \"Data\", \"why\": \"noise\", \"confidence\": \"high\"}, "
            + "{\"field\": \"Placed\", \"should_be\": \"Outcome/Description\", \"why\": \"same\", "
            + "\"confidence\": \"high\"}, "
            + "{\"field\": \"Kept\", \"should_be\": \"Group/Id\", \"why\": \"an id\", \"confidence\": \"high\"}], "
            + "\"missing\": [{\"path\": \"Outcome/Success\", \"how\": \"a fixed value\", \"why\": "
            + "\"it worked\", \"confidence\": \"high\"}]}";

    @Test
    void anAnswerKeepingAFieldOutOfATypedElementInWordsIsNoMove() {
        // "none (...)" had been taken as a path, EventDetail/<element>/none (...), and held back with a misleading
        // reason; an element whose name starts so (DataSources) is still one.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{\"action_element\": {\"verdict\": "
                + "\"ok\", \"should_be\": \"\", \"why\": \"\"}, \"fields\": ["
                + "{\"field\": \"Time\", \"should_be\": \"none (time is written elsewhere for every event)\", "
                + "\"why\": \"x\", \"confidence\": \"high\"}, "
                + "{\"field\": \"Noise\", \"should_be\": \"Data (noise)\", \"why\": \"x\", "
                + "\"confidence\": \"high\"}, "
                + "{\"field\": \"Kept\", \"should_be\": \"keep as Data\", \"why\": \"x\", "
                + "\"confidence\": \"high\"}, "
                + "{\"field\": \"Sources\", \"should_be\": \"DataSources/DataSource\", \"why\": \"x\", "
                + "\"confidence\": \"high\"}], \"missing\": []}"));

        assertThat(FocusedJudge.moves(sideCalls, "build-none-words", catalogue(), check(), null).get(TYPE_ID))
                .containsExactly(Map.of("path", "DataSources/DataSource", "field", "Sources"));
    }

    @Test
    void aReviewRecommendingAnotherActionElementMovesNothing() {
        // Its paths are below the element it recommends: below the type's own they never apply.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, VERDICT));

        assertThat(FocusedJudge.moves(sideCalls, "build-other-element", catalogue(), check(), null)).isEmpty();
    }

    @Test
    void onlyConfidentMovesIntoTypedElementsAreMovesAndAFieldTheAgentKeptAsDataIsLeftToIt() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, VERDICT.replace(
                "\"verdict\": \"change\"", "\"verdict\": \"ok\"")));

        final Map<String, List<Map<String, Object>>> moves = FocusedJudge.moves(sideCalls, "build-1", catalogue(),
                check(), null);

        // Not Medium (medium confidence), ToData (to Data), Placed (already there) or Kept (kept as Data).
        assertThat(moves).isEqualTo(Map.of(TYPE_ID, List.of(Map.of("path", "AddGroups/Group/Name", "field",
                "TargetUserName"))));
    }

    @Test
    void theFindingsRaisedAskOfTheActionElementThenSayWhatNothingWritesThenTheMoves() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, VERDICT));

        final Map<String, Object> review = FocusedJudge.of(sideCalls, "build-2", catalogue(), check(), null)
                .orElseThrow();

        assertThat(review.get("findings")).asInstanceOf(InstanceOfAssertFactories.list(String.class)).containsExactly(
                TYPE_ID + ": is Authenticate a better action element than Authorise? a logon",
                TYPE_ID + ": nothing writes Outcome/Success (a fixed value; it worked)",
                TYPE_ID + ": TargetUserName -> EventDetail/Authorise/AddGroups/Group/Name (the group)",
                TYPE_ID + ": Kept -> Group/Id (an id)");
    }

    @Test
    void aValueMapIsTheAnswersMapAndDefaultAsTextAndNoneWithoutAMap() {
        assertThat(FocusedJudge.valueMap(new StubSideCalls(Map.of(MAP, "{\"map\": {\"Success\": true, "
                + "\"Failed\": false}, \"default\": false}")), "build-3", TYPE_ID, "Result", "Outcome/Success",
                "true or false", null))
                .contains(Map.of("map", Map.of("Success", "true", "Failed", "false"), "default", "false"));
        assertThat(FocusedJudge.valueMap(new StubSideCalls(Map.of(MAP, "{}")), "build-4", TYPE_ID, "Result",
                "Outcome/Success", "true or false", null)).isEmpty();
        // Unreadable: never taken (nor kept) as no map.
        assertThatThrownBy(() -> FocusedJudge.valueMap(new StubSideCalls(Map.of(MAP, "no idea")), "build-5", TYPE_ID,
                "Result", "Outcome/Success", "true or false", null))
                .isInstanceOf(ModelSideCalls.SideCallException.class);
        assertThat(FocusedJudge.valueMap(ModelSideCalls.NONE, "build-6", TYPE_ID, "Result", "Outcome/Success",
                "true or false", null)).isEmpty();
    }

    @Test
    void aValueMapIsReadFromItsRowsAndOneGivingNoMapIsKept() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(MAP, "{\"map\": [{\"value\": \"Success\", \"to\": "
                + "\"true\"}, {\"value\": \"Failed\", \"to\": \"false\"}], \"default\": \"\"}"));
        assertThat(FocusedJudge.valueMap(sideCalls, "build-rows", TYPE_ID, "Result", "Outcome/Success",
                "true or false", null)).contains(Map.of("map", Map.of("Success", "true", "Failed", "false")));
        assertThat(sideCalls.schemas()).containsExactly(FocusedJudge.VALUE_MAP_SCHEMA);
        TestSideCallJson.assertStrict(FocusedJudge.VALUE_MAP_SCHEMA);

        final StubSideCalls none = new StubSideCalls(Map.of(MAP, "{\"map\": [], \"default\": \"\"}"));
        assertThat(FocusedJudge.valueMap(none, "build-no-map", TYPE_ID, "Result", "Outcome/Success",
                "true or false", null)).isEmpty();
        assertThat(FocusedJudge.valueMap(none, "build-no-map", TYPE_ID, "Result", "Outcome/Success",
                "true or false", null)).isEmpty();
        assertThat(none.calls()).isEqualTo(1);
    }

    @Test
    void anUnreadableReviewIsAskedAgainSaidAndNeverKeptAsOneThatFoundNothing() {
        // Kept as a review that found nothing, the type would never be reviewed again in the build.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "Looks fine to me."));
        final SideCallRun run = new SideCallRun();

        assertThat(FocusedJudge.moves(sideCalls, "build-unreadable", catalogue(), check(), null, run)).isEmpty();
        assertThat(sideCalls.calls()).as("asked once more").isEqualTo(2);
        assertThat(run.said()).singleElement().asString()
                .startsWith("The review couldn't be had for 1 event type(s): " + TYPE_ID + " (the model's answer "
                            + "couldn't be read, twice)");

        // The rest of the call sees the same: not asked again for the fixed values or the findings.
        assertThat(FocusedJudge.fixedValues(sideCalls, "build-unreadable", catalogue(), check(), null, run))
                .isEmpty();
        assertThat(FocusedJudge.of(sideCalls, "build-unreadable", catalogue(), check(), null, run)).isEmpty();
        assertThat(sideCalls.calls()).isEqualTo(2);

        // The next call asks again.
        FocusedJudge.moves(sideCalls, "build-unreadable", catalogue(), check(), null, new SideCallRun());
        assertThat(sideCalls.calls()).isEqualTo(4);
    }

    @Test
    void theReviewIsAskedWithAStrictSchemaAndItsMapRowsAreRead() {
        TestSideCallJson.assertStrict(FocusedJudge.SCHEMA);
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{\"action_element\": {\"verdict\": "
                + "\"ok\", \"should_be\": \"\", \"why\": \"\"}, \"fields\": [{\"field\": \"TargetUserName\", "
                + "\"should_be\": \"Outcome/Success\", \"map\": [{\"value\": \"Domain Admins\", \"to\": \"true\"}], "
                + "\"why\": \"x\", \"confidence\": \"high\"}], \"missing\": []}"));

        assertThat(FocusedJudge.moves(sideCalls, "build-review-rows", catalogue(), check(), null).get(TYPE_ID))
                .containsExactly(Map.of("path", "Outcome/Success", "field", "TargetUserName", "map",
                        Map.of("Domain Admins", "true")));
        assertThat(sideCalls.schemas()).containsExactly(FocusedJudge.SCHEMA);
        assertThat(FocusedJudge.readReview("{\"verdict\": \"fine\"}")).as("none of its keys").isNull();
    }

    @Test
    void theConfidentFixedTrueOrFalseValuesForWhatNothingWritesAreFixedValues() {
        // A failed logon's Success, false by the review, would otherwise never be written.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{\"missing\": ["
                + "{\"path\": \"Outcome/Success\", \"how\": \"a fixed value\", \"value\": \"False\", "
                + "\"confidence\": \"high\"}, "
                + "{\"path\": \"EventDetail/Authorise/Outcome/Permitted\", \"value\": true, \"confidence\": \"high\"}, "
                + "{\"path\": \"Outcome/Reason\", \"value\": \"false\", \"confidence\": \"medium\"}, "
                + "{\"path\": \"Outcome/Description\", \"value\": \"it failed\", \"confidence\": \"high\"}, "
                + "{\"path\": \"Outcome/Description\", \"value\": \"true\", \"confidence\": \"high\"}]}"));

        // Not Reason (medium confidence), Description's words (not true or false), Description's true (a
        // placement writes it), nor Permitted's true (the schema's default when omitted).
        final String failed = "Authenticate-LogonFailed";
        final Map<String, Object> type = type(failed, "Authenticate");
        type.put("placements", List.of(Map.of("path", "Outcome/Description", "field", "Placed")));
        assertThat(FocusedJudge.fixedValues(sideCalls, "build-8", catalogue(type), check(), null))
                .isEqualTo(Map.of(failed, List.of(Map.of("path", "Outcome/Success", "value", "false"))));
    }

    @Test
    void aFixedOutcomeIsNeverTrueAndFalseOnlyWhereTheTypeSaysItFailed() {
        // Success=true is never fixed, as for Teams messages and mail moves: it is the schema's default where Outcome
        // is omitted.
        final EventType sent = only(type("Send-TeamsMessage", "Send"));
        assertThat(FocusedJudge.outcomeSettled(sent, "Outcome/Success", "true")).isFalse();
        assertThat(FocusedJudge.outcomeSettled(sent, "Outcome/Permitted", "true")).isFalse();
        assertThat(FocusedJudge.outcomeSettled(sent, "Outcome/Success", "false")).as("nothing says it failed")
                .isFalse();
        assertThat(FocusedJudge.outcomeSettled(only(type("Authenticate-LogonFailed", "Authenticate")),
                "Outcome/Success", "false")).as("its name").isTrue();
        assertThat(FocusedJudge.outcomeSettled(only(told("Authenticate-Logon", Map.of("field", "Operation",
                "equals", "UserLoginFailed"))), "Outcome/Success", "false")).as("the value it is told by").isTrue();
        assertThat(FocusedJudge.outcomeSettled(only(told("Authenticate-Logon", Map.of("field", "FailureReason",
                "present", true))), "Outcome/Success", "false")).as("a field's name isn't read").isFalse();
        assertThat(FocusedJudge.outcomeSettled(only(told("Authenticate-Logon", Map.of("field", "Operation",
                "one_of", List.of("UserLoggedIn", "UserLoginFailed")))), "Outcome/Success", "false"))
                .as("some of its values succeeded").isFalse();
        assertThat(FocusedJudge.outcomeSettled(only(told("Authenticate-Logon", Map.of("field", "Status",
                "equals", "Failed", "not", true))), "Outcome/Success", "false")).as("a test that must not hold")
                .isFalse();
        // Another true or false element is as the review gives it.
        assertThat(FocusedJudge.outcomeSettled(sent, "Payload/Email/Encrypted", "true")).isTrue();
    }

    @Test
    void aPathWithoutItsParentsIsTheShallowestPlaceItFitsWhereThatIsTheOnlyOne() {
        // A look giving Chat/SessionId for a Send would be held back by the check; Chat is also deeper
        // (Payload/Association/Objects/Chat).
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Send", "Chat/SessionId")).isEqualTo("Payload/Chat/SessionId");
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Send", "Send/Outcome/Success")).isEqualTo("Outcome/Success");
        assertThat(FocusedLooks.pathUnder(SCHEMA, "View", "Permitted")).isEqualTo("Outcome/Permitted");
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Send", "Payload/Chat/Id")).isEqualTo("Payload/Chat/Id");
        // Several as shallow: left as given, for the check to say where it fits.
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Authenticate", "Description")).isEqualTo("Description");
        assertThat(FocusedLooks.pathUnder(null, "Send", "Chat/SessionId")).isEqualTo("Chat/SessionId");
    }

    @Test
    void anOutcomeGivenUnderTheActionElementsNameIsNeverAFixedTrue() {
        // "Send/Outcome/Success" true would otherwise be passed as no outcome.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{\"missing\": ["
                + "{\"path\": \"Authenticate/Outcome/Permitted\", \"value\": \"true\", \"confidence\": \"high\"}, "
                + "{\"path\": \"Authenticate/Outcome/Success\", \"value\": \"false\", \"confidence\": \"high\"}]}"));
        final String failed = "Authenticate-LogonFailed";

        assertThat(FocusedJudge.fixedValues(sideCalls, "build-action-named", catalogue(type(failed, "Authenticate")),
                check(),
                SCHEMA)).isEqualTo(Map.of(failed, List.of(Map.of("path", "Outcome/Success", "value", "false"))));
    }

    @Test
    void anOutcomeGivenWithoutItsOutcomeParentIsReadAsTheOutcome() {
        // A review giving "Permitted": a fixed true would otherwise be passed as no outcome and held back by the
        // check (View has no child 'Permitted'), said to the agent as a problem.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{\"missing\": ["
                + "{\"path\": \"Permitted\", \"value\": \"true\", \"confidence\": \"high\"}, "
                + "{\"path\": \"Success\", \"value\": \"false\", \"confidence\": \"high\"}]}"));
        final String failed = "Authenticate-LogonFailed";

        assertThat(FocusedJudge.fixedValues(sideCalls, "build-bare-outcome", catalogue(type(failed, "Authenticate")),
                check(),
                null)).isEqualTo(Map.of(failed, List.of(Map.of("path", "Outcome/Success", "value", "false"))));
    }

    @Test
    void noFixedOutcomeIsGivenWhereTheTypeGivesItsOwn() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{\"missing\": [{\"path\": "
                + "\"Outcome/Success\", \"value\": \"false\", \"confidence\": \"high\"}]}"));
        final Map<String, Object> type = type(TYPE_ID, "Authorise");
        type.put("success", "true");

        assertThat(FocusedJudge.fixedValues(sideCalls, "build-9", catalogue(type), check(), null)).isEmpty();
    }

    @Test
    void aMovesMapIsAsText() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{\"fields\": [{\"field\": "
                + "\"TargetUserName\", \"should_be\": \"Outcome/Success\", \"map\": {\"Domain Admins\": true}, "
                + "\"confidence\": \"high\"}]}"));

        assertThat(FocusedJudge.moves(sideCalls, "build-10", catalogue(), check(), null).get(TYPE_ID)).containsExactly(
                Map.of("path", "Outcome/Success", "field", "TargetUserName", "map", Map.of("Domain Admins", "true")));
    }

    @Test
    void theActionElementsAreSaidFromTheSchemaEachWithItsActionValuesAndChildren() {
        // The schema's own names, in place of a list written for event-logging 4.
        final String lines = FocusedJudge.actionLines(SCHEMA);

        assertThat(lines.lines()).anySatisfy(line -> assertThat(line)
                        .startsWith("Authenticate (Used to record authentication events such as logon and logoff.): "
                                    + "Action Logon|Logoff|")
                        .contains("; LogonType; User;")
                        .contains("; Outcome"))
                .anySatisfy(line -> assertThat(line)
                        .isEqualTo("Authorise (All events related to account management such as adding and removing "
                                   + "user and system accounts.): Action Request|Modify; one of Association, "
                                   + "Banner, Chat, Configuration, Criteria, Document, Email, File, Folder, Group, "
                                   + "GroupChat, Object, SearchResults, Shortcut, User, VirtualSession, VOIP, "
                                   + "Resource; AddGroups; RemoveGroups; Outcome"))
                // The element's own documentation, not another of the same name's (a disposition's Process).
                .anySatisfy(line -> assertThat(line).startsWith("Process (Whenever processes such as applications"))
                .anySatisfy(line -> assertThat(line).startsWith("Send (Used for send events that are at a higher "
                                                                + "level than a network/send event, e.g. sending an "
                                                                + "email"))
                .anySatisfy(line -> assertThat(line).startsWith("Network ("))
                .noneSatisfy(line -> assertThat(line).matches(".*(; Data(;|$)|TypeId|Meta).*"))
                // Never "an object": a model then writes the words into a path ('Authorise/<object: User>').
                .noneSatisfy(line -> assertThat(line).contains("an object"));
        assertThat(FocusedJudge.actionLines(null)).isEmpty();
    }

    @Test
    void aForkedSchemasOwnActionElementsAreSaidFromItsOwnNamespace() {
        // The action lines come from the build's schema, so a fork's own activity (Charge)
        // is said, with its own documentation, and the shared ones still are, in a namespace of the fork's own.
        final String lines = FocusedJudge.actionLines(EventSchema.parse(TranslationWorld.resource(
                "test-fork-events.xsd")));

        assertThat(lines.lines())
                .anySatisfy(line -> assertThat(line).startsWith("Charge (The fork's own activity: a charge made to an "
                                                                + "account.)"))
                .anySatisfy(line -> assertThat(line).startsWith("Authorise (All events related to account "
                                                                + "management"))
                .anySatisfy(line -> assertThat(line).startsWith("Authenticate ("));
        assertThat(FocusedJudge.actionLines(SCHEMA)).doesNotContain("Charge (");
    }

    @Test
    void theReviewIsToldTheSchemasActionElements() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, VERDICT));

        FocusedJudge.of(sideCalls, "build-11", catalogue(), check(), SCHEMA);

        assertThat(sideCalls.lastUser()).contains("The action elements there are")
                .contains(FocusedJudge.actionLines(SCHEMA));
    }

    @Test
    void aPairOrAGroupPlacedIsSaidByWhatItReadsNotAsAFixedValue() {
        // Said as a fixed value, a pair read 'Outcome/Description = null'.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(REVIEW, "{}"));
        final Map<String, Object> type = type(TYPE_ID, "Authorise");
        type.put("placements", List.of(
                Map.of("path", "Outcome/Success", "value", "true"),
                Map.of("path", "Outcome/Description", "pair", Map.of("list", "event.ExtendedProperties", "name",
                        "ResultStatusDetail")),
                Map.of("path", "User", "for_each", Map.of("array", "event.Target"), "fields", List.of(
                        Map.of("path", "Id", "field", "ID"), Map.of("path", "Type", "field", "Type")))));

        FocusedJudge.of(sideCalls, "build-read", catalogue(type), check(), SCHEMA);

        assertThat(sideCalls.lastUser())
                .contains("Fixed values written: Outcome/Success = true\n"
                          + "Read from lists: event.ExtendedProperties[ResultStatusDetail] -> Outcome/Description; "
                          + "event.Target[] -> User (ID -> Id, Type -> Type)\n")
                .doesNotContain("= null");
    }

    @Test
    void noModelToCallReviewsNothing() {
        assertThat(FocusedJudge.moves(ModelSideCalls.NONE, "build-7", catalogue(), check(), null)).isEmpty();
        assertThat(FocusedJudge.of(ModelSideCalls.NONE, "build-7", catalogue(), check(), null)).isEmpty();
    }

    private static EventSchema schema() {
        try (final InputStream in = TestFocusedJudge.class.getResourceAsStream("event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Catalogue catalogue() {
        final Map<String, Object> type = type(TYPE_ID, "Authorise");
        type.put("placements", List.of(Map.of("path", "Outcome/Description", "field", "Placed")));
        type.put("kept_as_data", Map.of("Kept", "an internal id"));
        return catalogue(type);
    }

    private static CatalogueCheckResult check() {
        return check(TYPE_ID, "Authorise", List.of("TargetUserName (18/18, e.g. 'Domain Admins')",
                "Medium (2/18, e.g. 'x')", "ToData (18/18, e.g. 'y')"));
    }

    private static Catalogue catalogue(final Map<String, Object> type) {
        final Map<String, Object> add = new LinkedHashMap<>(type);
        add.put("op", "add");
        final CatalogueProposals.Applied applied = CatalogueProposals.apply(
                Catalogue.fromJson(Map.of("event_types", List.of())), List.of(add));
        assertThat(applied.refused()).isEmpty();
        return applied.catalogue();
    }

    private static EventType only(final Map<String, Object> type) {
        return catalogue(type).eventTypes().getFirst();
    }

    // A type told by one condition.
    private static Map<String, Object> told(final String typeId, final Map<String, Object> condition) {
        final Map<String, Object> type = type(typeId, "Authenticate");
        type.put("recognised_by", List.of(Map.of("when", List.of(condition), "names", List.of())));
        return type;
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
        private final List<String> schemas = new CopyOnWriteArrayList<>();
        private volatile String lastUser;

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
            lastUser = question.user();
            if (question.schema() != null) {
                schemas.add(question.schema());
            }
            return answers.entrySet().stream()
                    .filter(entry -> question.system().startsWith(entry.getKey()))
                    .map(entry -> new Answer(entry.getValue(), 0, 0))
                    .findFirst()
                    .orElse(new Answer("{}", 0, 0));
        }

        private int calls() {
            return calls.get();
        }

        private List<String> schemas() {
            return schemas;
        }

        private String lastUser() {
            return lastUser;
        }
    }
}
