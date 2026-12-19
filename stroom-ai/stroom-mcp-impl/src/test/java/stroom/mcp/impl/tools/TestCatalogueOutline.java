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

import stroom.ai.impl.ToolOutputs;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// A catalogue_event_types result too large for a client outside Stroom: seen in eval case 68 (300 event types) on
/// Haiku, results of 61,000 to 93,000 characters that Claude Code saved to files of its own.
class TestCatalogueOutline {

    private static final int LIMIT = LargeResults.WHOLE_RESULT_CHARS;
    private static final String SAVED = "/outputs/catalogue_event_types/acme-v1.json";

    @Test
    void aCheckOfThreeHundredEventTypesIsOutlinedKeepingWhatTheAgentActsOn() {
        final ChatWorkspace chats = TestLargeResults.writable();
        final Map<String, Object> result = checked(300, 120);
        final Map<String, Object> before = JsonUtil.readValue(JsonUtil.writeValueAsString(result, false), Map.class);
        assertThat(LargeResults.length(result)).isGreaterThan(LIMIT);

        final boolean outlined = CatalogueOutline.outlineIfLarge(TestLargeResults.CLIENT,
                Optional.of(new SessionWorkspace(chats, 1)), "acme-v1", result, LIMIT);

        assertThat(outlined).isTrue();
        assertThat(LargeResults.length(result)).isLessThanOrEqualTo(LIMIT);
        for (final String kept : List.of("status", "recorded", "source_notes", "refused", "table", "hint", "next",
                "listing")) {
            assertThat(result.get(kept)).as(kept).isEqualTo(before.get(kept));
        }
        final Map<?, ?> check = (Map<?, ?>) result.get("check");
        final Map<?, ?> checkBefore = (Map<?, ?>) before.get("check");
        for (final String kept : List.of("problems", "overlaps", "uncatalogued", "several")) {
            assertThat(check.get(kept)).as(kept).isEqualTo(checkBefore.get(kept));
        }
        assertThat(check.containsKey("order")).isFalse();
        assertThat(TestCatalogueOutline.<Object, Object>asMap(check.get("counts"))).as("counted, beside the table")
                .isEqualTo(Map.of("event_types", 300, "records", 360, "event_types_with_none", 120));
        assertThat(TestCatalogueOutline.<Object, Object>asMap(result.get("catalogue")))
                .containsEntry("event_types", 300)
                .containsEntry("by_status", Map.of("proposed", 300));
        assertThat((String) result.get("not_in_sample")).startsWith("120 event type(s) not in the sample");
        final Map<?, ?> saved = JsonUtil.readValue(TestLargeResults.written(chats, SAVED), Map.class);
        assertThat(saved.get("catalogue")).isEqualTo(before.get("catalogue"));
        assertThat(saved.get("check")).isEqualTo(before.get("check"));
        assertThat(((Map<?, ?>) result.get(LargeResults.WHOLE_RESULT)).get("saved")).isEqualTo(SAVED);
    }

    @Test
    void aCheckWhoseKeptPartsAlonePassTheLimitIsShortenedToFitKeepingWhatBlocks() {
        // Seen in eval case 170 on Haiku (2026-12-18): 33 event types, the kept parts alone 51,000 to 60,000
        // characters (unplaced 17,000, several 10,500, refused 10,800), given whole past the limit, which Claude Code
        // showed the agent as a preview of the first 2,000 characters.
        final ChatWorkspace chats = TestLargeResults.writable();
        final Map<String, Object> result = checked(33, 0);
        final Map<String, Object> check = asMap(result.get("check"));
        final List<Object> several = new ArrayList<>();
        final List<Object> unplaced = new ArrayList<>();
        final List<Object> refused = new ArrayList<>();
        final Map<String, Object> blocking = new LinkedHashMap<>();
        blocking.put("type_id", "Process-Seed");
        blocking.put("by_field", Map.of("field", "Action", "values", Map.of("Run", 3, "Stop", 2)));
        blocking.put("shapes", List.of());
        blocking.put("blocking", true);
        several.add(blocking);
        final Map<String, Integer> users = new LinkedHashMap<>();
        for (int u = 0; u < 8; u++) {
            users.put("domain.com\\user.number" + u, 9 - u);
        }
        for (int k = 0; k < 39; k++) {
            final String typeId = "Process-Code%03d".formatted(k);
            if (k < 33) {
                several.add(Map.of("type_id", typeId, "by_field", Map.of("field", "By_User", "values", users),
                        "shapes", List.of(), "blocking", false));
            }
            unplaced.add(Map.of("type_id", typeId, "way", -1, "problem", "event type " + typeId
                    + ": EventDetail/Update/After is required by the schema, and nothing the catalogue gives is "
                    + "written there: " + "give a placement at the element below it that means the value ".repeat(20)));
            if (k < 19) {
                refused.add(Map.of("proposal", k, "type_id", typeId, "why", "not recorded: it brings problems: "
                        + "placement 'Outcome/Reason': 4 of its 4 distinct value(s) aren't valid ".repeat(10)));
            }
        }
        check.put("several", several);
        check.put("unplaced", unplaced);
        check.put("uncatalogued", Map.of("records", 242, "shapes", List.of(Map.of("signature", "Action=Checkout",
                "records", 31, "examples", List.of("<Event>" + "x".repeat(3_000) + "</Event>")))));
        result.put("refused", refused);
        final Map<String, Object> before = JsonValues.deepCopy(result);
        assertThat(LargeResults.length(several) + LargeResults.length(unplaced) + LargeResults.length(refused))
                .as("the kept parts alone").isGreaterThan(LIMIT);

        CatalogueOutline.outlineIfLarge(TestLargeResults.CLIENT, Optional.of(new SessionWorkspace(chats, 1)),
                "acme-v1", result, LIMIT);

        assertThat(LargeResults.length(result)).isLessThanOrEqualTo(LIMIT);
        for (final String kept : List.of("status", "hint", "next", "source_notes", "table")) {
            assertThat(result.get(kept)).as(kept).isEqualTo(before.get(kept));
        }
        final Map<String, Object> shown = asMap(result.get("check"));
        final Map<String, Object> checkBefore = asMap(before.get("check"));
        assertThat(shown.get("problems")).isEqualTo(checkBefore.get("problems"));
        // What blocks confirmation whole; the others by their TypeIds.
        final List<?> severalShown = (List<?>) shown.get("several");
        assertThat(severalShown.getFirst()).isEqualTo(blocking);
        assertThat((String) severalShown.getLast()).startsWith("33 event type(s) may be several, none blocking")
                .contains("Process-Code000, Process-Code001");
        // The unplaced elements, the first whole, then how many more and how to read them.
        final List<?> unplacedShown = (List<?>) shown.get("unplaced");
        assertThat(unplacedShown.getFirst()).isEqualTo(unplaced.getFirst());
        final Matcher more = Pattern.compile("\\((\\d+) more in the saved file: read them with jq, "
                                             + "query='\\.check\\.unplaced\\[(\\d+):]\\[]'")
                .matcher((String) unplacedShown.getLast());
        assertThat(more.find()).as(String.valueOf(unplacedShown.getLast())).isTrue();
        assertThat(Integer.parseInt(more.group(2))).isEqualTo(unplacedShown.size() - 1);
        assertThat(Integer.parseInt(more.group(1)) + Integer.parseInt(more.group(2))).isEqualTo(39);
        assertThat(unplacedShown.subList(0, unplacedShown.size() - 1))
                .isEqualTo(unplaced.subList(0, unplacedShown.size() - 1));
        // The refused proposals shortened before the unplaced elements, in the same way.
        final List<?> refusedShown = (List<?>) result.get("refused");
        assertThat(refusedShown.getFirst()).isEqualTo(refused.getFirst());
        assertThat((String) refusedShown.getLast()).contains("query='.refused[" + (refusedShown.size() - 1) + ":][]'");
        assertThat(asMap(shown.get("uncatalogued"))).containsEntry("records", 242)
                .containsEntry("examples", "left out of each shape here: in the saved file");
        final Map<?, ?> saved = JsonUtil.readValue(TestLargeResults.written(chats, SAVED), Map.class);
        assertThat(saved.get("check")).isEqualTo(before.get("check"));
        assertThat(saved.get("refused")).isEqualTo(before.get("refused"));
    }

    @Test
    void aCheckWhoseKeptPartsFitIsNotShortenedFurther() {
        // The last resort only while past the limit: several and unplaced stay whole when the rest's cut is enough.
        final ChatWorkspace chats = TestLargeResults.writable();
        final Map<String, Object> result = checked(300, 120);
        final Map<String, Object> check = asMap(result.get("check"));
        final List<Object> several = List.of(Map.of("type_id", "Process-Code001", "by_field",
                Map.of("field", "By_User", "values", Map.of("a", 1, "b", 1)), "shapes", List.of(), "blocking", false));
        check.put("several", several);
        check.put("unplaced", List.of(Map.of("type_id", "Process-Code002", "problem", "After required")));

        CatalogueOutline.outlineIfLarge(TestLargeResults.CLIENT, Optional.of(new SessionWorkspace(chats, 1)),
                "acme-v1", result, LIMIT);

        assertThat(LargeResults.length(result)).isLessThanOrEqualTo(LIMIT);
        assertThat(asMap(result.get("check")).get("several")).isEqualTo(several);
        assertThat(asMap(result.get("check")).get("unplaced")).isEqualTo(check.get("unplaced"));
    }

    @Test
    void firstEntriesKeepsTheFirstEvenWithoutRoomAndALongListFittingAsItIs() {
        final LargeResults.Outliner first = LargeResults.firstEntries("check.unplaced");
        final List<String> three = List.of("a".repeat(100), "b".repeat(100), "c".repeat(100));
        assertThat(first.outline(three, new LargeResults.Room(10_000, 400, SAVED))).isSameAs(three);
        assertThat(first.outline(three, new LargeResults.Room(0, 400, SAVED)))
                .isEqualTo(List.of("a".repeat(100), "(2 more in the saved file: read them with jq, "
                                                  + "query='.check.unplaced[1:][]', path as whole_result says)"));
        assertThat(first.outline("not a list", new LargeResults.Room(0, 400, SAVED))).isEqualTo("not a list");
    }

    @Test
    void aSummaryTooLargeToGiveWholeIsCutByLinesSayingWhereTheRestIs() {
        // From a review: the cut took the set's table for a Markdown table (a header of two lines, "rows"), though
        // the set is shown as a summary, prose first.
        final ChatWorkspace chats = TestLargeResults.writable();
        final List<EventType> set = new ArrayList<>();
        for (int k = 0; k < 1_400; k++) {
            set.add(EventType.builder()
                    .typeId("Process-Code%04d".formatted(k))
                    .title("Code " + k + " run")
                    .description("Code " + k + " was run")
                    .eventDetail("Element%04d".formatted(k))
                    .basis(EventType.AGENT_KNOWLEDGE)
                    .confidence("high")
                    .status(EventType.PROPOSED)
                    .build());
        }
        final String summary = CatalogueSummary.summary(set, null, "'Acme source notes'");
        final Map<String, Object> result = checked(10, 0);
        result.put("table", summary);
        assertThat(LargeResults.length(summary)).isGreaterThan(LIMIT);

        CatalogueOutline.outlineIfLarge(TestLargeResults.CLIENT, Optional.of(new SessionWorkspace(chats, 1)),
                "acme-v1", result, LIMIT);

        assertThat(LargeResults.length(result)).isLessThanOrEqualTo(LIMIT);
        final String shown = (String) result.get("table");
        final List<String> lines = summary.lines().toList();
        final Matcher said = Pattern.compile("these are the first (\\d+) of its " + lines.size() + " lines. Show "
                                             + "the user all of it, as it is: these lines, then the other (\\d+), "
                                             + "read with jq \\(path=" + SAVED + ", query='\\.table\\[(\\d+):]"
                                             + "\\[]', raw=true\\)")
                .matcher(shown);
        assertThat(said.find()).as(shown.substring(shown.length() - 400)).isTrue();
        final int linesShown = Integer.parseInt(said.group(1));
        assertThat(Integer.parseInt(said.group(2))).isEqualTo(lines.size() - linesShown);
        assertThat(Integer.parseInt(said.group(3))).isEqualTo(linesShown);
        // The summary's prose first, whole lines.
        assertThat(shown).startsWith(lines.getFirst() + "\n")
                .startsWith(String.join("\n", lines.subList(0, linesShown)) + "\n");
        final List<?> savedLines = (List<?>) JsonUtil.readValue(TestLargeResults.written(chats, SAVED), Map.class)
                .get("table");
        assertThat(savedLines).isEqualTo(lines);
    }

    @Test
    void aSmallResultOrOneForStroomAisChatOrWithoutAWorkspaceIsGivenWhole() {
        final ChatWorkspace chats = Mockito.mock(ChatWorkspace.class);
        final Map<String, Object> small = checked(10, 2);
        final Map<String, Object> smallBefore = new LinkedHashMap<>(small);
        assertThat(CatalogueOutline.outlineIfLarge(TestLargeResults.CLIENT,
                Optional.of(new SessionWorkspace(chats, 1)), "acme-v1", small, LIMIT)).isFalse();
        assertThat(small).isEqualTo(smallBefore);

        final Map<String, Object> chat = checked(300, 120);
        final Map<String, Object> chatBefore = new LinkedHashMap<>(chat);
        assertThat(CatalogueOutline.outlineIfLarge(ToolCaller.STROOM_AI_CHAT,
                Optional.of(new SessionWorkspace(chats, 1)), "acme-v1", chat, LIMIT)).isFalse();
        assertThat(chat).isEqualTo(chatBefore);
        Mockito.verifyNoInteractions(chats);

        final Map<String, Object> noWorkspace = checked(300, 120);
        final Map<String, Object> noWorkspaceBefore = new LinkedHashMap<>(noWorkspace);
        assertThat(CatalogueOutline.outlineIfLarge(TestLargeResults.CLIENT, Optional.empty(), "acme-v1",
                noWorkspace, LIMIT)).isFalse();
        assertThat(noWorkspace).isEqualTo(noWorkspaceBefore);
    }

    @Test
    void theChatsStubOfACheckCarriesItsProblemsUnplacedAndItsDataToAccountFor() {
        // Seen in chat 183: a check's problems, unplaced fields and typing read with jq, in four rounds.
        final ChatWorkspace chats = TestLargeResults.writable();
        final Map<String, Object> result = checked(120, 10);
        result.put("status", "checked");
        final Map<String, Object> check = asMap(result.get("check"));
        final Map<String, Object> unplaced = new LinkedHashMap<>();
        unplaced.put("field", "src_port");
        unplaced.put("problem", "placed in no event type");
        check.put("unplaced", List.of(unplaced));
        check.put("typing", Map.of("Process-Code007", Map.of("typed", 2, "data", 9,
                "to_account", Map.of("fields", List.of("pid -> Process/Id")))));
        final Map<String, Object> before = JsonValues.deepCopy(result);

        final Map<String, Object> outline = LargeResults.forCaller(ToolCaller.STROOM_AI_CHAT, result,
                (caller, said, limit) -> CatalogueOutline.outlineIfLarge(caller,
                        Optional.of(new SessionWorkspace(chats, 1)), "acme-v1", said, limit));
        final String stub = ToolOutputs.stub(ToolOutputs.forSaving(JsonUtil.writeValueAsString(result, false)),
                "/outputs/turn-1/call-2.txt", outline);

        assertThat(result).isEqualTo(before);
        assertThat(outline).isNotNull().containsKey(LargeResults.WHOLE_RESULT);
        assertThat(stub)
                .contains("refused:\n- {")
                .containsPattern("check.problems:\n- \\{[^\n]*\"problem\":\"a regex too long\"")
                .contains("check.unplaced:\n- {\"field\":\"src_port\",\"problem\":\"placed in no event type\"}")
                .contains("check.typing:\n- Process-Code007: {")
                .contains("\"to_account\":{\"fields\":[\"pid -> Process/Id\"]}")
                .contains("The tool's outline of it")
                .contains("Its next: {\"call\":{")
                .doesNotContain("It starts with these");
        // The problems said once, above the outline.
        assertThat(stub.split("a regex too long", -1)).hasSize(2);
    }

    @SuppressWarnings("unchecked")
    static <K, V> Map<K, V> asMap(final Object value) {
        return (Map<K, V>) value;
    }

    // A checked result as the tool gives it: the set's table, the check, the catalogue and those not in the sample.
    private static Map<String, Object> checked(final int types, final int notInSample) {
        final StringBuilder table = new StringBuilder("| Event type | Recognised by | Records | Translated as |\n"
                                                      + "| --- | --- | --- | --- |\n");
        final List<Map<String, Object>> eventTypes = new ArrayList<>();
        final Map<String, Object> counts = new LinkedHashMap<>();
        final List<String> order = new ArrayList<>();
        final List<String> absent = new ArrayList<>();
        for (int k = 0; k < types; k++) {
            final String typeId = "Process-Code%03d".formatted(k);
            table.append("| `").append(typeId).append("` Code ").append(k).append(" run | code is E").append(k)
                    .append(" | 2 | Process, who acted: user, acted on: object_id (User/Id) |\n");
            eventTypes.add(Map.of("type_id", typeId, "title", "Code " + k + " run", "status", "proposed"));
            counts.put(typeId, Map.of("records", k < notInSample
                    ? 0
                    : 2, "by_way", List.of(2)));
            order.add(typeId);
            if (k < notInSample) {
                absent.add(typeId + ": not in the sample (kept, and said so in the review)");
            }
        }
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("counts", counts);
        check.put("overlaps", List.of(Map.of("record", 3, "type_ids", List.of("A-B", "C-D"))));
        check.put("uncatalogued", Map.of("records", 1, "shapes", List.of("code=Z")));
        check.put("unparsed", Map.of("records", 0, "why", List.of()));
        check.put("several", List.of());
        check.put("problems", List.of(Map.of("type_id", "A-B", "problem", "a regex too long")));
        check.put("order", order);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "checked");
        result.put("recorded", true);
        result.put("source_notes", Map.of("uuid", "u1", "name", "Acme source notes"));
        result.put("refused", List.of(Map.of("proposal", 0, "type_id", "Bad Id", "why", "not Verb-Object")));
        result.put("check", check);
        if (!absent.isEmpty()) {
            result.put("not_in_sample", absent);
        }
        result.put("table", table.toString());
        result.put("catalogue", Map.of("event_types", eventTypes, "catch_all", Map.of("status", "proposed")));
        result.put("listing", "/outputs/catalogue/acme-v1.json");
        result.put("hint", "When the catalogue is right, confirm=true puts it to the user.");
        result.put("next", Map.of("call", Map.of("tool", "catalogue_event_types",
                "arguments", Map.of("build", "acme-v1", "confirm", true))));
        return result;
    }
}
