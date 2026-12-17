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

import stroom.ai.impl.tools.sample.JsonStringValues;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Where processing cuts a build's long JSON string values, by the user's choice: the catalogue's check and the
/// mapping's drop rules are checked against the records as cut there.
class TestLongValues {

    private final PipelineWorld pipelines = new PipelineWorld();

    @Test
    void valuesKeptWholeAreCutOnlyPastTheParsersRaisedLimit() {
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "whole", "limit", 60_000,
                "longest", 25_486, "fields", List.of("event"), "recorded", "2026-11-26"));

        assertThat(LongValues.cutLength(pipelines.world.records(), PipelineWorld.BUILD)).isEqualTo(60_000);
    }

    @Test
    void elseTheyAreCutAtTheParsersDefault() {
        assertThat(LongValues.cutLength(pipelines.world.records(), PipelineWorld.BUILD))
                .isEqualTo(JsonStringValues.DEFAULT_TRUNCATE_LENGTH);
        assertThat(LongValues.cutLength(null, PipelineWorld.BUILD)).isEqualTo(JsonStringValues.DEFAULT_TRUNCATE_LENGTH);

        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "cut", "longest", 25_486,
                "fields", List.of("event"), "recorded", "2026-11-26"));
        assertThat(LongValues.cutLength(pipelines.world.records(), PipelineWorld.BUILD))
                .isEqualTo(JsonStringValues.DEFAULT_TRUNCATE_LENGTH);
    }

    @Test
    void buildRecordsThatCantBeReadGiveTheParsersDefaultNotAFailure() {
        // build_translation_xslt's check of the drop rules read the build records unguarded: a failure reading them
        // failed the call, where the catalogue's reading fell back to the default.
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "whole", "limit", 60_000,
                "longest", 25_486, "fields", List.of("event"), "recorded", "2026-11-26"));

        assertThat(LongValues.cutLengthOrDefault(() -> pipelines.world.records(), PipelineWorld.BUILD))
                .isEqualTo(60_000);
        assertThat(LongValues.cutLengthOrDefault(() -> {
            throw new IllegalStateException("No build records here");
        }, PipelineWorld.BUILD)).isEqualTo(JsonStringValues.DEFAULT_TRUNCATE_LENGTH);
        assertThat(LongValues.cutLengthOrDefault(null, PipelineWorld.BUILD))
                .isEqualTo(JsonStringValues.DEFAULT_TRUNCATE_LENGTH);
    }

    @Test
    void theFormOffersToKeepThemWholeAtTwiceTheLongestRoundedUp() {
        // The limit kept whole is unchanged (2026-12-03): twice the longest, rounded up to a multiple of 10,000.
        final List<Map<String, Object>> longest = List.of(Map.of("field", "body", "length", 25_486, "record", 2,
                "records", 1));

        assertThat(LongValues.answers(longest, LongValues.LongField.of(longest, Map.of(), Map.of())))
                .containsExactly(Map.entry("Cut them at 10,000 characters (recommended)", LongValues.CUT),
                        Map.entry("Keep them whole (raise the JSON parser's limit to 60,000 characters)",
                                LongValues.WHOLE));
        assertThat(LongValues.answers(List.of(Map.of("field", "body", "length", 12_000)), List.of()))
                .containsKey("Keep them whole (raise the JSON parser's limit to 30,000 characters)");
    }

    @Test
    void aFreeTextFieldLosesOnlyItsEndAndCuttingIsRecommended() {
        final List<Map<String, Object>> longest = List.of(Map.of("field", "body", "length", 25_000, "record", 2,
                "records", 3));
        final List<LongValues.LongField> fields = LongValues.LongField.of(longest, Map.of("input", "json"),
                Map.of());

        assertThat(fields).singleElement().satisfies(field -> assertThat(field.hasDependants()).isFalse());
        assertThat(LongValues.question(longest, fields)).startsWith("Some values are longer than Stroom's JSON "
                                                                    + "parser keeps (10,000 characters): body, the "
                                                                    + "longest 25,000 characters.")
                .contains("'body' (3 sample records) is free text: cut, only its end is lost.",
                        "Recommended: cut them");
        assertThat(LongValues.answers(longest, fields).values()).first().isEqualTo(LongValues.CUT);
    }

    @Test
    void aHeldFieldReadInsideNamesWhatFailsWhereItIsCutAndKeepingWholeIsRecommended() {
        // Seen in a PEGA chat (2026-12-03): 'event' held JSON cut on 42 records, a drop rule read inside it.
        final List<Map<String, Object>> longest = List.of(
                Map.of("field", "event", "length", 25_000, "record", 7, "records", 42),
                Map.of("field", "detail", "length", 11_000, "record", 3, "records", 1));
        final Map<String, Object> mapping = Map.of("input", "json", "json_fields", List.of("event"), "events",
                List.of(Map.of("name", "security", "fields", List.of(Map.of("path", "User/Id", "field",
                        "event.user"), Map.of("path", "Action", "field", "action")))));
        final Map<String, Object> notes = Map.of(RecordSourceNotesTool.CONFIRMING, Map.of("held_cuts", List.of(
                Map.of("type_id", "Operational", "field", "event.logger_name", "held", "event", "records", 42,
                        "drop", true))));

        final List<LongValues.LongField> fields = LongValues.LongField.of(longest, mapping, notes);

        assertThat(LongValues.question(longest, fields))
                .contains("'event' (42 sample records) holds JSON read field by field: cut, it can't be read at all "
                          + "on those records, so these fail there: drop rule Operational's condition on "
                          + "event.logger_name; the mapped field event.user (rule 'security').",
                        "'detail' (1 sample record) is free text: cut, only its end is lost.",
                        "Recommended: keep them whole, as what reads 'event' goes otherwise on the records where it "
                        + "is cut.");
        assertThat(LongValues.answers(longest, fields)).containsExactly(
                Map.entry("Keep them whole (raise the JSON parser's limit to 50,000 characters) (recommended)",
                        LongValues.WHOLE),
                Map.entry("Cut them at 10,000 characters", LongValues.CUT));
        // The form's message short, the fields and the recommendation shown before it (decided by the user
        // 2026-12-17; seen in the 2026-12-17 audit: per-field detail and a 'Recommended' line in a 316-character
        // message).
        assertThat(LongValues.shortQuestion(longest, fields)).isEqualTo("Some values are longer than Stroom's JSON "
                                                                        + "parser keeps (10,000 characters; the "
                                                                        + "longest 25,000). Keep them whole or cut "
                                                                        + "them? The fields are listed above.");
        assertThat(LongValues.detail(longest, fields)).isEqualTo("""
                Values longer than Stroom's JSON parser keeps (10,000 characters):

                | Field | Sample records | If cut |
                |---|---|---|
                | event | 42 | JSON read field by field: cut, it can't be read at all on those records, so these \
                fail there: drop rule Operational's condition on event.logger_name; the mapped field event.user (rule \
                'security'). |
                | detail | 1 | free text: cut, only its end is lost. |

                Recommended: keep them whole, as what reads 'event' goes otherwise on the records where it is cut.""");
        assertThat(fields.getFirst().lostWhenCut()).contains("inside 'event' (42 sample records): drop rule "
                                                             + "Operational's condition on event.logger_name; the "
                                                             + "mapped field event.user (rule 'security')");
        assertThat(fields.get(1).lostWhenCut()).isEmpty();
    }

    @Test
    void aHeldFieldNothingReadsInsideIsSaidSoAndPairsReadFromAFieldDependOnIt() {
        final List<Map<String, Object>> longest = List.of(
                Map.of("field", "payload", "length", 15_000, "records", 2),
                Map.of("field", "msg", "length", 12_000, "records", 1));
        final Map<String, Object> mapping = Map.of("input", "json", "xml_fields", List.of("payload"), "pairs",
                List.of(Map.of("field", "msg", "keys", List.of("usr"), "names", Map.of("usr", "user"))), "events",
                List.of(Map.of("name", "r", "fields", List.of(Map.of("path", "User/Id", "field", "user")))));

        final List<LongValues.LongField> fields = LongValues.LongField.of(longest, mapping, Map.of());

        assertThat(fields.getFirst().cutSaid()).isEqualTo("'payload' (2 sample records) holds XML read field by "
                                                          + "field: cut, it can't be read at all on those records, "
                                                          + "though nothing here reads inside it.");
        assertThat(fields.get(1).cutSaid()).contains("holds pairs", "the mapped field user (rule 'r')");
    }

    @Test
    void afterACutTheDocumentationNamesWhatFails() {
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "cut", "longest", 25_000,
                "fields", List.of("event"), "recorded", "2026-12-03", "cut_loses", List.of("inside 'event' (42 sample "
                                                                                         + "records): drop rule "
                                                                                         + "Operational's condition on "
                                                                                         + "event.logger_name")));

        assertThat(LongValues.documented(pipelines.world.records(), PipelineWorld.BUILD)).hasValueSatisfying(said ->
                assertThat(said).contains("On the records where they are cut, these can't be read: inside 'event' "
                                          + "(42 sample records): drop rule Operational's condition on "
                                          + "event.logger_name.", "Open items"));
    }

    @Test
    void aFreeTextFieldNamesTheConditionsThatReadPastItsCut() {
        // Decided by the user 2026-12-03: a condition on a plain field the cut decides, and one that may depend on
        // what lies past the cut, are named; only the first makes keeping the values whole the recommendation.
        final List<Map<String, Object>> longest = List.of(Map.of("field", "body", "length", 25_000, "records", 4));
        final Map<String, Object> mayOnly = Map.of(RecordSourceNotesTool.CONFIRMING, Map.of("held_cuts", List.of(
                Map.of("type_id", "Error-Report", "field", "body", "held", "body", "records", 4, "decided", 0,
                        "drop", false, "kind", "may"))));

        final List<LongValues.LongField> may = LongValues.LongField.of(longest, Map.of("input", "json"), mayOnly);

        assertThat(may.getFirst().cutSaid()).isEqualTo("'body' (4 sample records) is free text: cut, only its end is "
                                                       + "lost, which these read: event type Error-Report's condition "
                                                       + "on body (may depend on what lies past the cut).");
        assertThat(LongValues.question(longest, may)).contains("Recommended: cut them, as no sampled record goes "
                                                               + "otherwise as cut");
        assertThat(LongValues.answers(longest, may).values()).first().isEqualTo(LongValues.CUT);

        final Map<String, Object> decided = Map.of(RecordSourceNotesTool.CONFIRMING, Map.of("held_cuts", List.of(
                Map.of("type_id", "Noise", "field", "body", "held", "body", "records", 4, "decided", 2, "drop", true,
                        "kind", "cut"))));
        final List<LongValues.LongField> cut = LongValues.LongField.of(longest, Map.of("input", "json"), decided);

        assertThat(cut.getFirst().cutSaid()).contains("drop rule Noise's condition on body (goes otherwise as cut on "
                                                      + "2 sample record(s))");
        assertThat(cut.getFirst().heldAs()).isNull();
        assertThat(LongValues.answers(longest, cut).values()).first().isEqualTo(LongValues.WHOLE);
        assertThat(cut.getFirst().lostWhenCut()).contains("'body' (4 sample records): drop rule Noise's condition "
                                                          + "on body (goes otherwise as cut on 2 sample record(s))");
    }

    @Test
    @SuppressWarnings("unchecked")
    void leavingOutGivesEachEntryReadingABinaryFieldTheTransformInGroupsTooAndSaysWhatIsUnmapped() {
        final Map<String, Object> url = new LinkedHashMap<>(Map.of("path", "Data", "data_name", "url", "field",
                "url"));
        final Map<String, Object> other = new LinkedHashMap<>(Map.of("path", "Data", "data_name", "n", "field",
                "name", "transform", "lower"));
        final Map<String, Object> files = new LinkedHashMap<>(Map.of("path", "Data", "for_each", Map.of("array",
                "files"), "fields", List.of(url, other)));
        final Map<String, Object> messages = new LinkedHashMap<>(Map.of("path", "EventDetail/Unknown/Data",
                "for_each", Map.of("array", "messages"), "fields", List.of(files)));
        final Map<String, Object> body = new LinkedHashMap<>(Map.of("path", "Data", "field", "request.body",
                "transform", "trim"));
        final Map<String, Object> mapping = Map.of("events", List.of(Map.of("name", "r", "fields",
                List.of(messages, body))));
        final Map<String, Object> result = new LinkedHashMap<>(Map.of("notes", List.of()));

        LongValues.leaveOut(mapping, List.of("messages[].files[].url", "request.body", "avatar"), result);

        assertThat(url).containsEntry("transform", "leave_out");
        assertThat(other).containsEntry("transform", "lower");
        assertThat(body).containsEntry("transform", "trim");
        assertThat((List<String>) result.get("notes")).anySatisfy(note -> assertThat(note)
                        .contains("'messages[].files[].url' have transform leave_out"))
                .anySatisfy(note -> assertThat(note).startsWith("'request.body' read with another transform"))
                .anySatisfy(note -> assertThat(note).startsWith("'avatar' (binary data the user chose to leave out) "
                                                                + "is read by no entry"));
    }

    @Test
    void aBinaryFieldIsSaidSoAndLeavingItOutIsOfferedFirst() {
        final List<Map<String, Object>> longest = List.of(Map.of("field", "url", "length", 40_000, "records", 2,
                JsonStringValues.BINARY, "image/png, 30.0 KB"), Map.of("field", "body", "length", 12_000));
        final List<LongValues.LongField> fields = LongValues.LongField.of(longest, Map.of("input", "json"),
                Map.of());

        assertThat(fields.getFirst().isBinary()).isTrue();
        assertThat(fields.get(1).isBinary()).isFalse();
        assertThat(LongValues.question(longest, fields)).contains("or leave the binary data out?",
                "'url' (2 sample records) holds binary data (image/png, 30.0 KB): leave out recommended.",
                "'body' (1 sample record) is free text");
        assertThat(LongValues.shortQuestion(longest, fields)).endsWith("Keep them whole, cut them, or leave the "
                                                                       + "binary data out? The fields are listed "
                                                                       + "above.");
        assertThat(LongValues.detail(longest, fields)).contains(
                "| url | 2 | binary data (image/png, 30.0 KB): leave out recommended. |",
                "| body | 1 | free text: cut, only its end is lost. |", "Recommended: leave the binary data out");
        assertThat(LongValues.answers(longest, fields).keySet()).first().asString()
                .isEqualTo("Leave the binary data out (write each value's media type and length) (recommended)");
        assertThat(LongValues.answers(longest, fields)).hasSize(3).containsValues(LongValues.WHOLE, LongValues.CUT)
                .values().first().isEqualTo(LongValues.LEAVE_OUT);
        // With no binary field, leaving out isn't offered.
        assertThat(LongValues.answers(longest.subList(1, 2), LongValues.LongField.of(longest.subList(1, 2),
                Map.of(), Map.of())).values()).containsExactly(LongValues.CUT, LongValues.WHOLE);
    }

    @Test
    void leftOutValuesAreReadWholeByTheCheckAndThePipeline() {
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "leave_out", "limit",
                90_000, "longest", 40_000, "fields", List.of("url"), "left_out", List.of("url"), "recorded",
                "2026-12-03"));

        assertThat(LongValues.cutLength(pipelines.world.records(), PipelineWorld.BUILD)).isEqualTo(90_000);
        assertThat(LongValues.accepted(pipelines.world.records(), PipelineWorld.BUILD)).isEmpty();
        assertThat(LongValues.stillCut(pipelines.world.records(), PipelineWorld.BUILD)).isPresent();
        assertThat(LongValues.parserLimit(pipelines.world.records(), PipelineWorld.BUILD, Map.of("p", "JSONParser"),
                Map.of())).isPresent();
    }
}
