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
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestSuggestedPlacements {

    // What the vetting says becomes of a placement given no verdict.
    static final String HELD_BACK = "held back, not applied, except one that alone fills an element the schema "
                                    + "requires (applied, and put to the user to check).";
    private static final String LOOK = "You place";
    private static final String REVIEW = "You review";
    private static final String MAP = "You map";
    private static final String VET = "You vet";
    private static final String TYPE_ID = "Authenticate-LogonFailed";
    private static final EventSchema SCHEMA = schema();
    private static final List<String> DATA = List.of("Result (10/10, e.g. 'Failed')",
            "FailureReason (10/10, e.g. 'Unknown user name or bad password.')");
    private static final List<String> LISTED = List.of("Groups (10/10, e.g. 'Adminsg1')",
            "Settings (10/10, e.g. 'Reasonbad password')", "Changes (10/10, e.g. 'ModeOldNew')");
    private static final List<String> LISTS = List.of(
            "Groups: items with Name, Id, Kind — a for_each group on an element the schema repeats types each",
            "Changes: an old/new list (old values in OldValue, new in NewValue, by the keys' names); properties: Mode",
            "Settings: a name/value list; names: Reason (10), Ok (10), Mode (10) — its pairs are Data");

    @Test
    void aPlacementIntoATrueOrFalseElementIsAppliedWithTheMapASideCallGives() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": \"Outcome/Success\", \"FailureReason\": \"Outcome/Description\"}"),
                MAP, "{\"map\": {\"Success\": true, \"Failed\": false}, \"default\": false}"));

        final List<SuggestedPlacements.Suggested> suggested = SuggestedPlacements.of(sideCalls, "build-1",
                catalogue(), check(), SCHEMA);

        // A change a placement, so that one the check refuses holds back no other.
        assertThat(suggested).extracting(SuggestedPlacements.Suggested::said).containsExactly(
                TYPE_ID + ": Result -> Outcome/Success", TYPE_ID + ": FailureReason -> Outcome/Description");
        assertThat(suggested.getFirst().change()).containsEntry("op", "change").containsEntry("type_id", TYPE_ID)
                .containsEntry("placements", List.of(Map.of("path", "Outcome/Success", "field", "Result", "map",
                        Map.of("Success", "true", "Failed", "false"), "default", "false")));
        assertThat(suggested.getLast().change()).containsEntry("placements", List.of(Map.of("path",
                "Outcome/Description", "field", "FailureReason")));
        // A value map asked only for the element that takes set values.
        assertThat(sideCalls.calls(MAP)).isEqualTo(1);
    }

    @Test
    void theLooksPlacementsAreVettedOneRejectedAndOneDoubtedNeitherApplied() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": {\"path\": \"Outcome/Success\", \"map\": {\"Failed\": false}}, "
                      + "\"FailureReason\": \"Outcome/Description\"}"),
                VET, "[{\"id\": 1, \"verdict\": \"reject\", \"reason\": \"Says why, not whether\"}, "
                     + "{\"id\": 2, \"verdict\": \"check\", \"reason\": \"Could be the reason\"}]"));

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-vet-1",
                catalogue(), check(), SCHEMA);

        assertThat(vetted.applied()).isEmpty();
        assertThat(vetted.rejected()).singleElement().satisfies(one -> {
            assertThat(one.suggested().said()).isEqualTo(TYPE_ID + ": Result -> Outcome/Success");
            assertThat(one.why()).isEqualTo("Says why, not whether");
        });
        assertThat(vetted.toCheck()).singleElement().satisfies(one -> {
            assertThat(one.suggested().said()).isEqualTo(TYPE_ID + ": FailureReason -> Outcome/Description");
            assertThat(one.why()).isEqualTo("Could be the reason");
        });
        // Each asked with its values and map, under its event type and action element.
        assertThat(sideCalls.questions(VET)).singleElement().asString()
                .contains("Event type " + TYPE_ID + " (action element Authenticate")
                .contains("id 1: field Result -> Outcome/Success by the map")
                .contains("id 2: field FailureReason -> Outcome/Description; values: (10/10, e.g. ");
    }

    @Test
    void aPlacementTheVettingKeepsIsAppliedAndOneItGivesNoVerdictOnIsHeldBackAsNotVetted() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": {\"path\": \"Outcome/Success\", \"map\": {\"Failed\": false}}, "
                      + "\"FailureReason\": \"Outcome/Description\"}"),
                VET, "[{\"id\": 1, \"verdict\": \"keep\", \"reason\": \"Fine\"}, "
                     + "{\"id\": 7, \"verdict\": \"reject\"}, {\"id\": 2, \"verdict\": \"maybe\"}]"));

        final SideCallRun run = new SideCallRun();
        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-vet-2",
                catalogue(), check(), SCHEMA, run);

        // An id not asked and a verdict not known are no verdict: never taken as kept.
        assertThat(vetted.applied()).extracting(SuggestedPlacements.Suggested::said).containsExactly(
                TYPE_ID + ": Result -> Outcome/Success");
        assertThat(vetted.notVetted()).extracting(SuggestedPlacements.Suggested::said).containsExactly(
                TYPE_ID + ": FailureReason -> Outcome/Description");
        assertThat(vetted.toCheck()).isEmpty();
        assertThat(vetted.rejected()).isEmpty();
        assertThat(run.said()).containsExactly("The vetting's answer gave no verdict on 1 placement(s) (left out, an "
                                               + "id not asked about, or a verdict other than keep, check or reject): "
                                               + HELD_BACK);
    }

    @Test
    void anUnreadableVettingHoldsBackEveryPlacementItWasAskedAboutAndSaysSo() {
        // Applied unvetted, about a third of the look's placements are doubtful or wrong.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"FailureReason\": \"Outcome/Description\"}"),
                VET, "I can't tell."));
        final SideCallRun run = new SideCallRun();

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-vet-3",
                catalogue(), check(), SCHEMA, run);

        assertThat(vetted.applied()).isEmpty();
        assertThat(vetted.notVetted()).extracting(SuggestedPlacements.Suggested::said)
                .containsExactly(TYPE_ID + ": FailureReason -> Outcome/Description");
        assertThat(sideCalls.calls(VET)).as("asked once more").isEqualTo(2);
        assertThat(run.said()).containsExactly("The vetting couldn't be had for 1 placement(s) (the model's answer "
                                               + "couldn't be read, twice): " + HELD_BACK);
        assertThat(SuggestedPlacements.of(sideCalls, "build-vet-3", catalogue(), check(), SCHEMA)).isEmpty();
    }

    @Test
    void aPlacementTheReviewReachedOnItsOwnIsNotVetted() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"FailureReason\": \"Outcome/Description\"}"),
                REVIEW, "{\"fields\": [{\"field\": \"FailureReason\", \"should_be\": \"Outcome/Description\", "
                        + "\"confidence\": \"high\"}]}",
                VET, "[{\"id\": 1, \"verdict\": \"reject\", \"reason\": \"No\"}]"));

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-vet-4",
                catalogue(), check(), SCHEMA);

        assertThat(vetted.applied()).singleElement().satisfies(one ->
                assertThat(one.origin()).isEqualTo("look and review"));
        assertThat(sideCalls.calls(VET)).isZero();
    }

    @Test
    void atMostFiveASetArePutToTheUserTheRestApplied() {
        final List<String> fields = IntStream.rangeClosed(1, 7).mapToObj(n -> "F" + n).toList();
        final List<String> paths = List.of("User/Id", "User/Name", "User/EmailAddress", "User/Domain",
                "Outcome/Description", "Device/HostName", "Device/IPAddress");
        final StringBuilder look = new StringBuilder("{");
        final StringBuilder vet = new StringBuilder("[");
        for (int index = 0; index < fields.size(); index++) {
            look.append(index == 0
                    ? ""
                    : ", ").append('"').append(fields.get(index)).append("\": \"").append(paths.get(index))
                    .append('"');
            vet.append(index == 0
                    ? ""
                    : ", ").append("{\"id\": ").append(index + 1).append(", \"verdict\": \"check\"}");
        }
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(LOOK, answer(look + "}"), VET, vet + "]"));

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-vet-6",
                catalogue(), check(fields.stream().map(field -> field + " (10/10, e.g. 'x')").toList()), SCHEMA);

        assertThat(vetted.toCheck()).hasSize(SuggestedPlacements.MOST_TO_CHECK_A_SET);
        assertThat(vetted.applied()).hasSize(fields.size() - SuggestedPlacements.MOST_TO_CHECK_A_SET);
    }

    @Test
    void aPathGivenWithTheActionElementOrWithoutItsParentsIsTheSchemasWhereItIsTheOnlyOne() {
        // "Chat/SessionId" for Payload/Chat/SessionId, held back by the check as no child of Send.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": \"Authenticate/Outcome/Description\", \"FailureReason\": \"Description\", "
                      + "\"Host\": \"Location/Building\"}")));

        // Description is the name of several of Authenticate's elements: left as given, for the check to say so.
        assertThat(SuggestedPlacements.of(sideCalls, "build-paths", catalogue(), check(Map.of()), SCHEMA))
                .extracting(SuggestedPlacements.Suggested::said)
                .contains(TYPE_ID + ": Result -> Outcome/Description", TYPE_ID + ": FailureReason -> Description");
    }

    @Test
    void aPathGivenInAnotherCaseIsTheSchemasWhereEachStepNamesOneChild() {
        // The look's "object/Name" for Object/Name, held back by the check as no child of Authorise, and the team's
        // three placements with it.
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Authorise", "object/Name")).isEqualTo("Object/Name");
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Authenticate", "outcome/SUCCESS")).isEqualTo("Outcome/Success");
        // One already as the schema has it is left alone, and one with no such child in any case is left as given.
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Authenticate", "Outcome/Success")).isEqualTo("Outcome/Success");
        assertThat(FocusedLooks.pathUnder(SCHEMA, "Authenticate", "outcome/Nothing")).isEqualTo("outcome/Nothing");
    }

    @Test
    void aListsItemsAreSuggestedAsAGroupAndANameValueListsPairsByName() {
        // Told the lists, the look places their items' keys or their pairs; without them it would place a team's
        // members flat (held back) or nothing, and the values would stay Data.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Groups\": {\"each\": \"Group\", \"fields\": {\"Name\": \"Group/Name\", "
                              + "\"Id\": \"Id\", "
                      + "\"Kind\": \"Data\"}}, \"Settings\": {\"pairs\": {\"Reason\": \"Outcome/Description\", "
                      + "\"Ok\": \"Outcome/Success\", \"Mode\": \"Data\"}}}")));

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-lists",
                catalogue(), check(LISTED, Map.of(), LISTS), SCHEMA);

        assertThat(vetted.applied()).extracting(SuggestedPlacements.Suggested::said).containsExactly(
                TYPE_ID + ": Groups[] -> Group (Name -> Name, Id -> Id)",
                // A pair into a true or false element is left out: no value map for a pair yet.
                TYPE_ID + ": Settings[Reason] -> Outcome/Description");
        assertThat(vetted.applied().getFirst().placement()).isEqualTo(Map.of("path", "Group", "for_each",
                Map.of("array", "Groups"), "fields", List.of(Map.of("path", "Name", "field", "Name"),
                        Map.of("path", "Id", "field", "Id"))));
        assertThat(vetted.applied().getLast().placement()).isEqualTo(Map.of("path", "Outcome/Description", "pair",
                Map.of("list", "Settings", "name", "Reason")));
        // The look is told the lists as the check words them, without the agent's hints, old/new lists left out.
        assertThat(sideCalls.questions(LOOK)).singleElement().asString()
                .contains("Lists (fields whose values are lists of things):\n- Groups: items with Name, Id, Kind\n"
                          + "- Settings: a name/value list; names: Reason (10), Ok (10), Mode (10)\n")
                .doesNotContain("for_each", "old/new");
        // The vetting sees a group whole, with what its items hold.
        assertThat(sideCalls.questions(VET)).singleElement().asString()
                .contains("field Groups[] -> Group (Name -> Name, Id -> Id); values: items with Name, Id, Kind");
    }

    @Test
    void aPairIsVettedByItsOwnValuesNotItsLists() {
        // Shown the list's line, the vetting judges the pairs' names (or a value running a pair's name and value
        // together, 'NameFW to personal') and doubts a rule's name placed at its Name.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Settings\": {\"pairs\": {\"Reason\": \"Outcome/Description\"}}}")));

        SuggestedPlacements.vetted(sideCalls, "build-pair-values", catalogue(), check(LISTED,
                Map.of(CatalogueCheckResult.Typing.pairKey("Settings", "Reason"), List.of("Locked out", "Expired")),
                LISTS), SCHEMA);

        assertThat(sideCalls.questions(VET)).singleElement().asString()
                .contains("field Settings[Reason] -> Outcome/Description; values: 'Locked out', 'Expired'")
                .doesNotContain("Settings[Reason] -> Outcome/Description; values: a name/value list");
    }

    @Test
    void aGroupOverAnElementTheTypeWritesIsNotSuggested() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Groups\": {\"each\": \"Group\", \"fields\": {\"Name\": \"Name\", \"Id\": \"Id\"}}}")));

        assertThat(SuggestedPlacements.of(sideCalls, "build-lists-written", catalogue(List.of(Map.of("path",
                "Group/Id", "field", "GroupId"))), check(LISTED, Map.of(), LISTS), SCHEMA)).isEmpty();
    }

    @Test
    void aPlacementIntoATrueOrFalseElementWithNoMapToBeHadIsHeldBackWithWhy() {
        // Dropped without a word, the agent never learnt the look placed the field.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": \"Outcome/Success\", "
                                              + "\"FailureReason\": \"Outcome/Description\"}"),
                MAP, "{\"map\": [], \"default\": \"\"}"));

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-2", catalogue(),
                check(), SCHEMA);

        assertThat(vetted.applied()).extracting(SuggestedPlacements.Suggested::said)
                .containsExactly(TYPE_ID + ": FailureReason -> Outcome/Description");
        assertThat(vetted.heldBack()).containsExactly(TYPE_ID + ": Result -> Outcome/Success (held back: its "
                                                      + "element takes only true or false, and no value map could be "
                                                      + "given for its field's values)");
    }

    @Test
    void aPlacementWhoseValueMapCouldntBeHadIsHeldBackWithWhy() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": \"Outcome/Success\"}"),
                MAP, "Not sure."));

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-no-map-had",
                catalogue(), check(), SCHEMA);

        assertThat(vetted.applied()).isEmpty();
        assertThat(vetted.heldBack()).containsExactly(TYPE_ID + ": Result -> Outcome/Success (held back: its "
                                                      + "element takes only true or false, and its value map couldn't "
                                                      + "be had: the model's answer couldn't be read, twice)");
    }

    @Test
    void aPlacementWithAMapOfItsOwnIsAppliedAsItIs() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": {\"path\": \"Outcome/Success\", \"map\": {\"Failed\": false}}}")));

        assertThat(SuggestedPlacements.of(sideCalls, "build-3", catalogue(), check(), SCHEMA))
                .extracting(SuggestedPlacements.Suggested::said)
                .containsExactly(TYPE_ID + ": Result -> Outcome/Success");
        assertThat(sideCalls.calls(MAP)).isZero();
    }

    @Test
    void aMapThatLeavesOutAValueTheRecordsHoldIsAskedAgainWithEveryValue() {
        // Otherwise the look's {"Success": true} is applied, and the records' "Partial Success" written with no
        // outcome.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": {\"path\": \"Outcome/Success\", \"map\": {\"Success\": true}}}"),
                MAP, "{\"map\": {\"Success\": true, \"Partial Success\": true}}"));

        final List<SuggestedPlacements.Suggested> suggested = SuggestedPlacements.of(sideCalls, "build-6",
                catalogue(), check(Map.of("Result", List.of("Success", "Partial Success"))), SCHEMA);

        assertThat(suggested).singleElement().satisfies(one -> assertThat(one.change()).containsEntry("placements",
                List.of(Map.of("path", "Outcome/Success", "field", "Result", "map",
                        Map.of("Success", "true", "Partial Success", "true")))));
        assertThat(sideCalls.questions(MAP)).singleElement().asString()
                .contains("each to be mapped: 'Success', 'Partial Success'");
    }

    @Test
    void aMapAnsweredWithoutEveryValueTheRecordsHoldIsLeftOut() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": \"Outcome/Success\"}"),
                MAP, "{\"map\": {\"Success\": true}}"));

        final SuggestedPlacements.Suggestions vetted = SuggestedPlacements.vetted(sideCalls, "build-7", catalogue(),
                check(Map.of("Result", List.of("Success", "Partial Success"))), SCHEMA);
        assertThat(vetted.applied()).isEmpty();
        assertThat(vetted.heldBack()).singleElement().asString().endsWith("and the value map given doesn't cover "
                                                                          + "every value its field holds)");
    }

    @Test
    void aMapCoversTheValuesWithADefaultOrEachValueAndMoreValuesThanAreKeptNeedADefault() {
        final List<String> many = IntStream.rangeClosed(0, CatalogueCheckResult.Typing.MOST_VALUES)
                .mapToObj(n -> "v" + n)
                .toList();
        assertThat(SuggestedPlacements.covers(Map.of("map", Map.of("a", "true")), List.of("a", "b"))).isFalse();
        assertThat(SuggestedPlacements.covers(Map.of("map", Map.of("a", "true", "b", "false")), List.of("a", "b")))
                .isTrue();
        assertThat(SuggestedPlacements.covers(Map.of("map", Map.of("a", "true"), "default", "false"),
                List.of("a", "b"))).isTrue();
        assertThat(SuggestedPlacements.covers(Map.of("map", Map.of("a", "true")), null)).isTrue();
        assertThat(SuggestedPlacements.covers(Map.of("map", Map.of("v0", "true")), many)).isFalse();
        assertThat(SuggestedPlacements.covers(Map.of(), List.of("a"))).isFalse();
    }

    @Test
    void theReviewsFixedTrueOrFalseValueIsAppliedOnlyWhereTheElementTakesJustThose() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                REVIEW, "{\"missing\": [{\"path\": \"Outcome/Success\", \"value\": \"false\", "
                        + "\"confidence\": \"high\"}, {\"path\": \"Outcome/Description\", \"value\": \"true\", "
                        + "\"confidence\": \"high\"}]}"));

        final List<SuggestedPlacements.Suggested> suggested = SuggestedPlacements.of(sideCalls, "build-8",
                catalogue(), check(), SCHEMA);

        assertThat(suggested).singleElement().satisfies(one -> {
            assertThat(one.said()).isEqualTo(TYPE_ID + ": the fixed value false -> Outcome/Success");
            assertThat(one.change()).containsEntry("placements", List.of(Map.of("path", "Outcome/Success",
                    "value", "false")));
        });
        assertThat(sideCalls.calls(MAP)).isZero();
    }

    @Test
    void theLooksPlacementAtAPathComesBeforeTheReviews() {
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"FailureReason\": \"Outcome/Description\"}"),
                REVIEW, "{\"fields\": [{\"field\": \"Result\", \"should_be\": \"Outcome/Description\", "
                        + "\"confidence\": \"high\"}]}"));

        assertThat(SuggestedPlacements.of(sideCalls, "build-4", catalogue(), check(), SCHEMA))
                .extracting(SuggestedPlacements.Suggested::said)
                .containsExactly(TYPE_ID + ": FailureReason -> Outcome/Description");
    }

    @Test
    void nothingIsSuggestedAtAPathTheTypeWrites() {
        // The review's OBJECTID -> After/Object/Id must not replace the agent's own EBELN there.
        final StubSideCalls sideCalls = new StubSideCalls(Map.of(
                LOOK, answer("{\"Result\": \"Outcome/Description\", \"FailureReason\": \"Outcome/Reason\"}"),
                MAP, "{\"map\": {\"Unknown user name or bad password.\": \"IncorrectUsernameOrPassword\"}}"));

        assertThat(SuggestedPlacements.of(sideCalls, "build-written", catalogue(List.of(Map.of("path",
                "Outcome/Description", "field", "Placed"))), check(), SCHEMA))
                .extracting(SuggestedPlacements.Suggested::said)
                .containsExactly(TYPE_ID + ": FailureReason -> Outcome/Reason");
    }

    @Test
    void eachPlacementSaysWhereItCameFrom() {
        // For tuning the low-confidence flags.
        final Map<String, Object> placement = Map.of("field", "Result", "path", "Outcome/Description");
        assertThat(SuggestedPlacements.origin(placement, Map.of("Result", "Outcome/Description"), Map.of()))
                .isEqualTo("look");
        assertThat(SuggestedPlacements.origin(placement, Map.of(), Map.of("Result", "Outcome/Description")))
                .isEqualTo("review");
        assertThat(SuggestedPlacements.origin(placement, Map.of("Result", "Outcome/Description"),
                Map.of("Result", "Outcome/Description"))).isEqualTo("look and review");
        assertThat(SuggestedPlacements.origin(placement, Map.of("Result", "Outcome/Description"),
                Map.of("Result", "Outcome/Reason"))).isEqualTo("look Outcome/Description, review Outcome/Reason");
        assertThat(SuggestedPlacements.origin(Map.of("path", "Outcome/Success", "value", "false"), Map.of(),
                Map.of())).isEqualTo("review: fixed value");
    }

    @Test
    void nothingIsSuggestedWithNoModelToCall() {
        assertThat(SuggestedPlacements.of(ModelSideCalls.NONE, "build-5", catalogue(), check(), SCHEMA)).isEmpty();
    }

    @Test
    void theSetValuesAnElementTakesAreSaid() {
        assertThat(SuggestedPlacements.setValues(SCHEMA.resolve("EventDetail/Authenticate/Outcome/Success")
                .getLast().decl(), SCHEMA)).contains("true or false");
        assertThat(SuggestedPlacements.setValues(SCHEMA.resolve("EventDetail/Authenticate/Action").getLast().decl(),
                SCHEMA)).hasValueSatisfying(takes -> assertThat(takes).startsWith("one of ").contains("Logon"));
        assertThat(SuggestedPlacements.setValues(SCHEMA.resolve("EventDetail/Authenticate/Outcome/Description")
                .getLast().decl(), SCHEMA)).isEmpty();
    }

    // The look's answer, from where it places each field.
    private static String answer(final String keyed) {
        return TestFocusedLooks.answer(keyed);
    }

    private static Catalogue catalogue() {
        return catalogue(List.of());
    }

    private static Catalogue catalogue(final List<Map<String, Object>> placements) {
        final Map<String, Object> type = new LinkedHashMap<>();
        if (!placements.isEmpty()) {
            type.put("placements", placements);
        }
        type.put("type_id", TYPE_ID);
        type.put("title", "Logon failed");
        type.put("description", "A logon failed.");
        type.put("event_detail", "Authenticate");
        type.put("action", "Logon");
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "EventID", "equals", "4625")),
                "names", List.of())));
        type.put("basis", "agent_knowledge");
        type.put("confidence", "high");
        type.put("op", "add");
        final CatalogueProposals.Applied applied = CatalogueProposals.apply(
                Catalogue.fromJson(Map.of("event_types", List.of())), List.of(type));
        assertThat(applied.refused()).isEmpty();
        return applied.catalogue();
    }

    private static CatalogueCheckResult check() {
        return check(Map.of());
    }

    private static CatalogueCheckResult check(final Map<String, List<String>> values) {
        return check(DATA, values);
    }

    private static CatalogueCheckResult check(final List<String> data) {
        return check(data, Map.of());
    }

    private static CatalogueCheckResult check(final List<String> data, final Map<String, List<String>> values) {
        return check(data, values, List.of());
    }

    private static CatalogueCheckResult check(final List<String> data,
                                              final Map<String, List<String>> values,
                                              final List<String> lists) {
        final CatalogueCheckResult.DataToAccount toAccount = new CatalogueCheckResult.DataToAccount(data, List.of(),
                lists, "Authenticate", List.of("Outcome (Success, Reason, Description)"), Map.of());
        return new CatalogueCheckResult(Map.of(), List.of(), CatalogueCheckResult.Uncatalogued.NONE,
                CatalogueCheckResult.Unparsed.NONE, List.of(), List.of(), List.of(), List.of(), List.of(),
                Map.of(TYPE_ID, new CatalogueCheckResult.Typing(0, data.size(), Map.of(), 0, toAccount, values)));
    }

    private static EventSchema schema() {
        try (final InputStream in = TestSuggestedPlacements.class.getResourceAsStream("event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // Side calls answering by the question's instructions (its system prompt's start), counting the calls of each.
    private static final class StubSideCalls implements ModelSideCalls {

        private final Map<String, String> answers;
        private final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        private final Map<String, List<String>> questions = new ConcurrentHashMap<>();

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
            for (final Map.Entry<String, String> entry : answers.entrySet()) {
                if (question.system().startsWith(entry.getKey())) {
                    calls.computeIfAbsent(entry.getKey(), key -> new AtomicInteger()).incrementAndGet();
                    questions.computeIfAbsent(entry.getKey(), key -> new CopyOnWriteArrayList<>()).add(question.user());
                    return new Answer(entry.getValue(), 0, 0);
                }
            }
            if (question.system().startsWith(VET)) {
                // A vetting not set keeps every placement it is asked about.
                calls.computeIfAbsent(VET, key -> new AtomicInteger()).incrementAndGet();
                questions.computeIfAbsent(VET, key -> new CopyOnWriteArrayList<>()).add(question.user());
                return new Answer(TestPlacementVetting.keepAll(question.user()), 0, 0);
            }
            return new Answer("{}", 0, 0);
        }

        private int calls(final String kind) {
            return calls.getOrDefault(kind, new AtomicInteger()).get();
        }

        private List<String> questions(final String kind) {
            return questions.getOrDefault(kind, List.of());
        }
    }
}
