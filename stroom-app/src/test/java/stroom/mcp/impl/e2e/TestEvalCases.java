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

import stroom.ai.impl.EvalChat;
import stroom.ai.impl.tools.generation.DataNames;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.indexing.TemplateMappings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The question cases' tables of records ([EvalCases#table]), and the answers the join and sequence questions (cases
/// 71 to 75) expect, worked out here by brute force over the same records: every pair of events tried, no query.
@SuppressWarnings("unchecked")
class TestEvalCases {

    private static final Instant WEEK_FROM = Instant.parse("2026-01-05T00:00:00Z");
    private static final Instant WEEK_TO = Instant.parse("2026-01-12T00:00:00Z");
    private static final Duration WINDOW = Duration.ofMinutes(5);
    private static final String PAST_THE_LIMIT = "75_stroomql_join_exports_past_the_row_limit";
    // run_stroomql's default row limit (AiWorkspaceConfig).
    private static final int MAX_QUERY_ROWS = 10_000;

    @Test
    void recentRecordsMoveByWholeDaysSoTheLatestIsYesterday() {
        final List<Map<String, String>> records = List.of(
                Map.of("EventTime", "2026-11-17T08:40:03.000Z", "UserId", "jsmith"),
                Map.of("EventTime", "2026-11-20T23:59:59.000Z", "UserId", "bob"),
                Map.of("EventTime", "", "UserId", "nobody"));

        final List<Map<String, String>> moved = EvalCases.recent(records, Map.of("EventTime", "date", "UserId",
                "text"), LocalDate.parse("2026-11-24"));

        assertThat(moved).extracting(record -> record.get("EventTime")).containsExactly("2026-11-21T08:40:03.000Z",
                "2026-11-24T23:59:59.000Z", "");
        assertThat(moved).extracting(record -> record.get("UserId")).containsExactly("jsmith", "bob", "nobody");
        assertThat(EvalCases.table(Map.of("name", "Logons", "events", "questions/skill-logons.csv", "recent", true,
                "fields", Map.of("EventTime", "date", "UserId", "text", "Outcome", "text", "Host", "text")))
                .records().stream().map(record -> record.get("EventTime").substring(0, 10)).max(String::compareTo))
                .contains(LocalDate.now(ZoneOffset.UTC).minusDays(1).toString());
    }

    @Test
    void streamsAreCreatedWhenPlannedMovedSoTheNewestOfAllIsJustBeforeNow() {
        final long now = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli();
        final List<List<EvalCases.StreamPart>> streams = List.of(
                List.of(part("2026-11-22T07:00:00.000Z"), part(null)),
                List.of(part("2026-11-22T07:10:00.000Z")));
        final List<List<EvalCases.StreamPart>> later = List.of(List.of(part("2026-11-22T07:30:00.000Z")));

        final List<Long> times = EvalCases.createTimes(streams, later, now);

        // The later stream is the newest: a second before now; the others keep their spacing from it.
        assertThat(times).containsExactly(now - 1_000L - Duration.ofMinutes(30).toMillis(),
                now - 1_000L - Duration.ofMinutes(20).toMillis(), now - 1_000L);
    }

    @Test
    void aStreamWithNoReceivedTimeIsCreatedWhenStored() {
        final long now = Instant.parse("2026-12-01T10:00:00Z").toEpochMilli();
        final List<List<EvalCases.StreamPart>> streams = List.of(List.of(part(null)),
                List.of(part("2026-11-22T07:10:00.000Z")));

        assertThat(EvalCases.createTimes(streams, List.of(), now)).containsExactly(null, now - 1_000L);
        assertThat(EvalCases.createTimes(List.of(List.of(part(null))), List.of(), now)).containsExactly((Long) null);
    }

    @Test
    void theCasesStreamsBeforeTodayKeepTheirOrderAndAreCreatedWhenStored() {
        // Older cases' streams have no ReceivedTime: stored as they were, when stored.
        final List<String> withStreams = EvalCases.IDS.stream()
                .filter(id -> Integer.parseInt(id.split("_", 2)[0]) < 133)
                .filter(id -> !EvalCases.streams(EvalCases.load(id)).isEmpty())
                .toList();

        assertThat(withStreams).isNotEmpty();
        for (final String id : withStreams) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            assertThat(EvalCases.createTimes(EvalCases.streams(evalCase), EvalCases.laterStreams(evalCase), 0L))
                    .as(id).allMatch(Objects::isNull);
        }
    }

    @Test
    void followUpsAreTheOneFollowUpOrAListEachSaidAfterAPoint() {
        final Map<String, Object> evalCase = Map.of("id", "x", "follow_up", "Anything else?", "follow_ups", List.of(
                "Index it too.", Map.of("after", "survey", "say", " Use the latest 48 hours. ")));

        assertThat(EvalCases.followUps(evalCase)).containsExactly(
                new EvalCases.FollowUp("done", "Anything else?"),
                new EvalCases.FollowUp("done", "Index it too."),
                new EvalCases.FollowUp("survey", "Use the latest 48 hours."));
        assertThat(EvalCases.followUps(Map.of("id", "y"))).isEmpty();
    }

    @Test
    void aFollowUpWithNoMessageOrAnUnknownPointIsRefused() {
        assertThatThrownBy(() -> EvalCases.followUps(Map.of("id", "x", "follow_ups", List.of(Map.of("after",
                "survey"))))).hasMessageContaining("no message");
        assertThatThrownBy(() -> EvalCases.followUps(Map.of("id", "x", "follow_ups", List.of(Map.of("after",
                "lunch", "say", "Hello"))))).hasMessageContaining("not one of");
        assertThatThrownBy(() -> EvalCases.followUps(Map.of("id", "x", "follow_ups", "Hello")))
                .hasMessageContaining("not a list");
    }

    @Test
    void everyCasesFollowUpsAndLaterStreamsRead() {
        for (final String id : EvalCases.IDS) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            assertThat(EvalCases.followUps(evalCase)).as(id).isNotNull();
            if (evalCase.get("later_streams") != null) {
                assertThat(EvalCases.laterStreams(evalCase)).as(id + " later streams").isNotEmpty();
                assertThat(EvalCases.LATER_POINTS).as(id).contains(EvalCases.laterStreamsAfter(evalCase));
            }
        }
    }

    @Test
    void noCaseStartingFromAnotherNamesAFeed() {
        // A case starting from another (setup: {from_case: 147}) runs on a feed of its own, which the harness names
        // (EVAL-148 for the reference, EVAL-148-<stamp> for an agent) and gives the agent. A case naming its setup
        // case's feed (e.g. EVAL-147) sends an agent looking for it long after its build is done.
        final Pattern feedName = Pattern.compile("\\bEVAL-\\d+");
        for (final String id : EvalCases.IDS) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            if (EvalCases.setup(evalCase) == null) {
                continue;
            }
            for (final String key : List.of("request", "user_knows")) {
                assertThat(String.valueOf(evalCase.get(key))).as(id + " " + key).doesNotContainPattern(feedName);
            }
        }
    }

    @Test
    void noReferenceNamesADataLikeASelector() {
        // The tools refuse a data_name holding /, @, [, ( or *, so no reference may name one so (as the NetScaler's
        // Group(s) would be).
        for (final String id : EvalCases.IDS) {
            final List<String> named = new ArrayList<>();
            dataNamesWritten(EvalCases.load(id).get("reference"), named);
            assertThat(named).as(id).noneMatch(DataNames::selectorLike);
        }
    }

    @Test
    void noCaseSelectsTheEventsItScoresByTheTypeIdsItsReferenceGives() {
        // An agent's TypeIds are its own (Logon-SSLVPN where the reference wrote Authenticate-VpnLogon): a typed or
        // repeated-values selector by the reference's TypeId selects none of an agent's events.
        for (final String id : EvalCases.IDS) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            final Set<String> referenceTypeIds = new LinkedHashSet<>();
            typeIdsWritten(evalCase.get("reference"), referenceTypeIds);
            final Map<String, Object> expected = EvalCases.map(evalCase.get("expected"));
            for (final String entries : List.of("typed", "repeated_values")) {
                for (final Map<String, Object> entry : EvalCases.maps(expected.get(entries))) {
                    final Object typeId = EvalCases.map(entry.get("select")).get("type_id");
                    if (typeId != null) {
                        final Pattern pattern = Pattern.compile(String.valueOf(typeId));
                        assertThat(referenceTypeIds.stream().filter(written -> pattern.matcher(written).matches()))
                                .as("%s %s selects by the reference's TypeId %s", id, entries, typeId)
                                .isEmpty();
                    }
                }
            }
        }
    }

    @Test
    void theSkillCasesRunInTheChatAndTheHandWrittenCaseStartsFromItsPipeline() {
        final List<String> skills = EvalCases.IDS.stream()
                .filter(id -> EvalCases.isSkill(EvalCases.load(id)) && !EvalCases.isInstructions(EvalCases.load(id))
                              && !EvalCases.isChat(EvalCases.load(id)))
                .toList();
        final List<String> chats = EvalCases.IDS.stream()
                .filter(id -> EvalCases.isChat(EvalCases.load(id)))
                .toList();
        final List<String> instructions = EvalCases.IDS.stream()
                .filter(id -> EvalCases.isInstructions(EvalCases.load(id)))
                .toList();
        final Map<String, Object> handWritten = EvalCases.load("97_json_hand_written_add_source_ip");

        assertThat(skills).hasSize(15).allSatisfy(id -> assertThat(id)
                .matches("(8[89]|9[0-6]|12[239]|13[0-2])_skill_.*"));
        assertThat(instructions).hasSize(4).allSatisfy(id -> assertThat(id).matches("(98|99|100|101)_agents_.*"));
        // The cases run in Stroom's chat: the timeline cases whose tool asks the user in its forms, or the chat's model
        // in side calls, and those following the chat's earlier turn (evidence added to a case, a finding explained, a
        // proposed catalogue confirmed, a group's EventSource values settled in the draft's forms, its System/Name form
        // declined then shown once more, a long values answer changed), and one about a pipeline processing nothing.
        assertThat(chats).containsExactly("114_timeline_thematic_span_property_sites",
                "115_timeline_message_and_command_runs", "116_timeline_noise_left_out",
                "117_timeline_empty_sources_left_out", "118_timeline_index_plan_property_sites",
                "119_timeline_index_plan_periods", "120_timeline_steered_message_labels",
                "121_timeline_steered_command_labels", "126_annotation_add_timeline_evidence",
                "128_compare_explain_flagged", "155_chat_catalogue_confirmed_in_its_forms",
                "156_chat_event_source_forms_from_part_headers", "159_chat_event_source_names_declined_then_given",
                "160_chat_long_values_changed_in_the_catalogue", "161_chat_disabled_filter_explained");
        assertThat(chats).allSatisfy(id -> assertThat(EvalCases.isSkill(EvalCases.load(id))).isTrue());
        for (final String id : java.util.stream.Stream.of(skills, instructions, chats).flatMap(List::stream)
                .toList()) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            assertThat(evalCase).as(id).containsKeys("request", "expected", "reference");
            assertThat(EvalCases.isDrafted(evalCase)).as(id).isFalse();
            assertThat(EvalCases.maps(EvalCases.map(evalCase.get("reference")).get("calls"))).as(id).isNotEmpty();
        }
        assertThat(EvalCases.handWritten(handWritten)).containsEntry("feed", "EVAL-97")
                .containsEntry("pipeline", "EVAL-97-Events").containsKey("sample");
        assertThat(EvalCases.isDrafted(handWritten)).isFalse();
        assertThat(EvalCases.isDrafted(EvalCases.load("01_csv_vpn"))).isTrue();
        assertThat(EvalCases.handWritten(EvalCases.load("01_csv_vpn"))).isNull();
    }

    @Test
    void theCasesDescribingInPlaceStartFromAHandWrittenPipelineAndScoreWhatIsWrittenInPlace() {
        for (final String id : List.of("106_json_describe_in_place_pre_process",
                "107_json_describe_in_place_shared_two_feeds", "108_json_describe_in_place_users_text_kept",
                "109_json_describe_in_place_timeline_roles")) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            assertThat(EvalCases.handWritten(evalCase)).as(id).isNotNull();
            assertThat(EvalCases.isDrafted(evalCase)).as(id).isFalse();
            assertThat(EvalCases.map(evalCase.get("expected")).get("in_place")).as(id).isInstanceOf(Map.class);
            assertThat(EvalCases.strings(EvalCases.map(EvalCases.map(evalCase.get("expected")).get("route"))
                    .get("forbidden_calls"))).as(id).contains("copy_pipeline", "promote_build");
        }
        assertThat(EvalCases.handWritten(EvalCases.load("106_json_describe_in_place_pre_process")))
                .containsEntry("pre_process", "vpn_op_codes_pre.xsl");
        assertThat(EvalCases.map(EvalCases.handWritten(EvalCases.load("107_json_describe_in_place_shared_two_feeds"))
                .get("shared_with"))).containsEntry("feed", "EVAL-107-B");
    }

    @Test
    void anElasticBuildCasesExampleIsAnIndexTemplateItsExpectationsFollow() {
        final List<String> elastic = EvalCases.IDS.stream()
                .filter(id -> !EvalCases.elasticIndex(EvalCases.load(id)).isEmpty())
                .toList();
        assertThat(elastic).containsExactly("153_jsonl_mft_elastic_example_template",
                "162_jsonl_mft_elastic_own_committed_template", "171_jsonl_mail_relay_flat_template_objects");
        for (final String id : elastic) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            if (EvalCases.exampleIndexTemplate(evalCase) == null) {
                // The user's own template, committed before the build: for the index the build is given, alone.
                final IndexTemplates.NamedTemplate own = IndexTemplates.parseTemplate(
                        EvalCases.ownIndexTemplate(evalCase, "eval-162"));
                assertThat(own.body().get("index_patterns")).as(id).isEqualTo(List.of("eval-162*"));
                assertThat(EvalCases.map(EvalCases.map(evalCase.get("expected")).get("elastic_index")))
                        .as(id).containsEntry("own_template", true);
                continue;
            }
            final IndexTemplates.NamedTemplate example = IndexTemplates.parseTemplate(
                    EvalCases.exampleIndexTemplate(evalCase));
            final Map<String, Object> template = EvalCases.map(EvalCases.map(EvalCases.map(evalCase.get(
                    "expected")).get("elastic_index")).get("template"));
            assertThat(EvalCases.strings(evalCase.get("capabilities"))).as(id).contains("elasticsearch");
            final Map<String, Object> reference = EvalCases.elasticIndex(evalCase);
            if ("From an index template".equals(reference.get("naming_choice"))) {
                // Named from the example itself: each name the agent pairs is one the example maps.
                final Map<String, Map<String, Object>> mapped = TemplateMappings.readMappingFields(example.body());
                assertThat(EvalCases.maps(reference.get("changes"))).as(id).isNotEmpty()
                        .allSatisfy(change -> assertThat(mapped).as(id).containsKey(String.valueOf(
                                change.get("name"))));
                assertThat(EvalCases.strings(template.get("not_composed_of"))).as(id).contains("ecs@mappings");
                assertThat(EvalCases.map(template.get("fields")).keySet()).as(id)
                        .allSatisfy(name -> assertThat(mapped).as(id).containsKey(name));
            } else {
                assertThat(reference).as(id).containsKeys("naming_choice", "convention");
            }
            // What the template is to carry is the example's own.
            assertThat(EvalCases.strings(example.body().get("composed_of"))).as(id)
                    .containsAll(EvalCases.strings(template.get("composed_of")));
            assertThat(String.valueOf(example.body().get("priority"))).as(id)
                    .isEqualTo(String.valueOf(template.get("priority")));
            final Map<String, Object> settings = EvalCases.map(EvalCases.map(EvalCases.map(example.body()
                    .get("template")).get("settings")).get("index"));
            EvalCases.map(template.get("settings")).forEach((setting, value) -> assertThat(String.valueOf(
                    settings.get(setting))).as(id + " " + setting).isEqualTo(String.valueOf(value)));
        }
        assertThat(EvalCases.exampleIndexTemplate(Map.of("example_index_template", " "))).isNull();
        assertThat(EvalCases.ownIndexTemplate(Map.of(), "eval-1")).isNull();
        assertThat(EvalCases.elasticIndex(Map.of())).isEmpty();
    }

    @Test
    void aCasesLuceneIndexesAreOneOrAList() {
        final Map<String, Object> one = Map.of("name", "Logons");
        final Map<String, Object> two = Map.of("name", "VPN");

        assertThat(EvalCases.luceneIndexes(Map.of("lucene_index", one))).containsExactly(one);
        assertThat(EvalCases.luceneIndexes(Map.of("lucene_index", List.of(one, two)))).containsExactly(one, two);
        assertThat(EvalCases.luceneIndexes(Map.of())).isEmpty();
        assertThat(EvalCases.luceneIndexes(EvalCases.load("92_skill_add_vpn_source")))
                .extracting(spec -> spec.get("name")).containsExactly("Logons", "VPN");
    }

    @Test
    void aQuestionsTablesAreItsRecordsWithEachColumnsType() {
        final Map<String, Object> evalCase = EvalCases.load("71_stroomql_join_exports_by_department");

        final EvalCases.QuestionTable events = EvalCases.table((Map<String, Object>) evalCase.get("lucene_index"));
        final EvalCases.QuestionTable hr = EvalCases.table(((List<Map<String, Object>>) evalCase
                .get("data_connections")).getFirst());

        assertThat(events.name()).isEqualTo("Staff activity");
        assertThat(events.timeField()).isEqualTo("EventTime");
        assertThat(events.records()).hasSize(85).first().isEqualTo(Map.of("EventTime", "2026-01-02T09:00:00.000Z",
                "UserId", "erin", "Action", "Export", "Files", "300"));
        assertThat(hr.name()).isEqualTo("HR");
        assertThat(hr.timeField()).isNull();
        assertThat(hr.records()).hasSize(9).extracting(record -> record.get("Status")).containsOnly("Active",
                "Leaver");
        // The proxy uploads have no table of their own.
        assertThat(EvalCases.table(Map.of("name", "Proxy uploads"))).isNull();
    }

    @Test
    void aColumnWithNoTypeOrAnUnknownOneIsRefused() {
        assertThatThrownBy(() -> EvalCases.table(Map.of("name", "HR", "csv", "questions/hr-users.csv",
                "columns", Map.of("Username", "text", "Department", "text"))))
                .hasMessageContaining("column Status has type null");
        assertThatThrownBy(() -> EvalCases.table(Map.of("name", "HR", "csv", "questions/hr-users.csv",
                "columns", Map.of("Username", "text", "Department", "text", "Status", "keyword"))))
                .hasMessageContaining("column Status has type keyword, not one of [text, long, date]");
    }

    @Test
    void aQuestionsRecordsMayBeGeneratedTheSameEachTime() {
        final Map<String, Object> evalCase = EvalCases.load(PAST_THE_LIMIT);
        final Map<String, Object> spec = (Map<String, Object>) evalCase.get("lucene_index");

        final EvalCases.QuestionTable events = EvalCases.table(spec);
        final EvalCases.QuestionTable again = EvalCases.table(spec);
        final EvalCases.QuestionTable hr = EvalCases.table(((List<Map<String, Object>>) evalCase
                .get("data_connections")).getFirst());

        assertThat(events.name()).isEqualTo("Staff activity");
        assertThat(events.timeField()).isEqualTo("EventTime");
        assertThat(events.records()).hasSize(42_000).isEqualTo(again.records());
        assertThat(events.records().getFirst().keySet()).containsExactly("EventTime", "UserId", "Action", "Files");
        assertThat(events.records()).extracting(event -> event.get("Action"))
                .containsOnly("Logon", "Export", "Logoff");
        assertThat(hr.records()).hasSize(12_000).first().extracting(record -> record.get("Username"))
                .isEqualTo("user00001");
        assertThatThrownBy(() -> EvalQuestionRecords.generate(Map.of("kind", "nothing", "seed", 1, "users", 1)))
                .hasMessageContaining("No question records generator nothing");
    }

    @Test
    void theExportsPastTheLimitAreMoreRowsThanAQueryMayReturnEveryWayButGrouped() {
        final Map<String, Object> evalCase = EvalCases.load(PAST_THE_LIMIT);
        final List<Map<String, String>> exports = week(evalCase, event -> "Export".equals(event.get("Action")));

        // A hand join reads more rows than run_stroomql returns (by default 10,000) whichever way it goes: the
        // week's exports, each user's exports totalled, or HR's users.
        assertThat(exports).hasSizeGreaterThan(MAX_QUERY_ROWS);
        assertThat(exports.stream().map(event -> event.get("UserId")).distinct().count())
                .isGreaterThan(MAX_QUERY_ROWS);
        assertThat(hr(evalCase)).hasSizeGreaterThan(MAX_QUERY_ROWS);
    }

    @ParameterizedTest
    @ValueSource(strings = {"71_stroomql_join_exports_by_department", PAST_THE_LIMIT})
    void theExportsByDepartmentAreTheJoinedWeeksFilesSummed(final String id) {
        final Map<String, Object> evalCase = EvalCases.load(id);
        final Map<String, Map<String, String>> hr = hr(evalCase);
        final Map<String, Long> files = new LinkedHashMap<>();
        for (final Map<String, String> event : week(evalCase, event -> "Export".equals(event.get("Action")))) {
            // Every exporter is in HR, so an inner join and a left join give the same rows.
            assertThat(hr).containsKey(event.get("UserId"));
            files.merge(hr.get(event.get("UserId")).get("Department"), Long.parseLong(event.get("Files")), Long::sum);
        }
        final List<List<Object>> rows = new ArrayList<>();
        files.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .forEach(entry -> rows.add(List.of(entry.getKey(), entry.getValue().intValue())));

        assertThat(rows).as(id).isEqualTo(expectedRows(evalCase));
    }

    @Test
    void theLeaversWhoLoggedOnAreTheWeeksLogonsOfHrsLeavers() {
        final Map<String, Object> evalCase = EvalCases.load("72_stroomql_leavers_still_logging_on");
        final Map<String, Map<String, String>> hr = hr(evalCase);
        final Map<String, Integer> logons = new LinkedHashMap<>();
        for (final Map<String, String> event : week(evalCase, event -> "Logon".equals(event.get("Action")))) {
            final Map<String, String> user = hr.get(event.get("UserId"));
            if (user != null && "Leaver".equals(user.get("Status"))) {
                logons.merge(event.get("UserId"), 1, Integer::sum);
            }
        }
        final List<List<Object>> rows = new ArrayList<>();
        logons.forEach((user, count) -> rows.add(List.of(user, count)));

        assertThat(rows).containsExactlyInAnyOrderElementsOf(expectedRows(evalCase));
    }

    @Test
    void theSequencesAreEveryLogonThenExportOfAUserWithinTheWindow() {
        for (final String id : List.of("73_sequence_logon_then_export_lucene",
                "74_sequence_logon_then_export_elastic")) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            final List<Map<String, String>> week = week(evalCase, event -> true);
            final List<List<Object>> pairs = new ArrayList<>();
            for (final Map<String, String> logon : week) {
                for (final Map<String, String> export : week) {
                    if ("Logon".equals(logon.get("Action")) && "Export".equals(export.get("Action"))
                        && logon.get("UserId").equals(export.get("UserId"))) {
                        final Duration gap = Duration.between(time(logon), time(export));
                        if (!gap.isNegative() && gap.compareTo(WINDOW) <= 0) {
                            pairs.add(List.of(logon.get("UserId"), logon.get("EventTime"), export.get("EventTime")));
                        }
                    }
                }
            }

            assertThat(pairs).as(id).containsExactlyInAnyOrderElementsOf(expectedRows(evalCase));
            // Each user's pair is their only one, so EQL (each event in one sequence) and the windowed join (every
            // pair) agree.
            assertThat(pairs).as(id).extracting(List::getFirst).doesNotHaveDuplicates();
        }
    }

    @Test
    void theInsiderCasesAnswersAreTheGeneratorsEvents() {
        final List<Map<String, String>> week = EvalCases.table((Map<String, Object>) EvalCases.load(
                "79_insider_leaver_week_timeline").get("elastic_index")).records();
        // The same records for the cases that share the week.
        for (final String id : List.of("80_insider_working_on_a_day", "81_insider_vpn_session_at_night")) {
            assertThat(EvalCases.table((Map<String, Object>) EvalCases.load(id).get("elastic_index")).records())
                    .as(id).isEqualTo(week);
        }
        assertThat(week).extracting(record -> record.get("PersonId")).contains(InsiderDataset.LEAVER,
                InsiderDataset.DRIFT);

        // 81: the leaver's VPN sessions between 18:00 and midnight on the 17th, Sydney time.
        final Instant nightFrom = Instant.parse("2026-09-17T08:00:00Z");
        final Instant nightTo = Instant.parse("2026-09-17T14:00:00Z");
        final Map<String, List<String>> sessions = new LinkedHashMap<>();
        week.stream()
                .filter(event -> InsiderDataset.LEAVER.equals(event.get("PersonId"))
                                 && "vpn".equals(event.get("Source")) && !time(event).isBefore(nightFrom)
                                 && time(event).isBefore(nightTo))
                .forEach(event -> sessions.computeIfAbsent(event.get("SessionId"), id -> new ArrayList<>())
                        .add(event.get("EventTime")));
        final List<List<Object>> vpnRows = new ArrayList<>();
        sessions.forEach((session, times) -> vpnRows.add(List.of(times.stream().min(String::compareTo)
                .orElseThrow(), times.stream().max(String::compareTo).orElseThrow(), session)));
        assertThat(vpnRows).isNotEmpty().isEqualTo(expectedRows(EvalCases.load("81_insider_vpn_session_at_night")));

        // 82: each archive then an upload of over 10 MB to personal cloud by the same person within the hour, an
        // event in one sequence at most (EQL's rule: each person's latest archive before the upload), in time order
        // (the background people's archives and personal cloud use come after the rest in the records).
        final Map<String, Object> uploads = EvalCases.load("82_insider_archive_then_personal_cloud_upload");
        final List<Map<String, String>> events = EvalCases.table((Map<String, Object>) uploads.get("elastic_index"))
                .records().stream()
                .sorted(java.util.Comparator.comparing(TestEvalCases::time))
                .toList();
        final List<List<Object>> sequences = new ArrayList<>();
        final Map<String, Map<String, String>> archives = new LinkedHashMap<>();
        for (final Map<String, String> event : events) {
            final Map<String, String> archive = archives.get(event.get("PersonId"));
            if ("file.archive".equals(event.get("EventCode"))) {
                archives.put(event.get("PersonId"), event);
            } else if (archive != null && InsiderDataset.PERSONAL_CLOUD_CATEGORY.equals(event.get("Category"))
                       && Long.parseLong(event.getOrDefault("BytesOut", "0")) > 10_000_000
                       && Duration.between(time(archive), time(event)).compareTo(Duration.ofHours(1)) <= 0) {
                sequences.add(List.of(event.get("PersonId"), archive.get("EventTime"), event.get("EventTime")));
                archives.remove(event.get("PersonId"));
            }
        }
        assertThat(sequences).hasSize(6).isEqualTo(expectedRows(uploads));
        // Hand pairing can't do: the archives and personal cloud events are past what one esql_query gives.
        assertThat(events.stream().filter(event -> "file.archive".equals(event.get("EventCode"))
                                                   || InsiderDataset.PERSONAL_CLOUD_CATEGORY.equals(
                event.get("Category")))).hasSizeGreaterThan(stroom.ai.api.ElasticEsql.MAX_ROWS);
        // The near misses are there and none is a sequence.
        final List<Map<String, Object>> misses = (List<Map<String, Object>>) InsiderDataset.generate(
                new InsiderDataset.Options(InsiderDataset.SEED, 30, 0.1, List.of(new InsiderDataset.Period(
                        java.time.LocalDate.of(2026, 6, 1), java.time.LocalDate.of(2026, 9, 30))))).knownAnswer()
                .get("near_misses");
        assertThat(misses).extracting(miss -> miss.get("person_id")).containsExactlyInAnyOrder("P20001", "P20003",
                "P20004");
        assertThat(sequences).allSatisfy(row -> assertThat(row.getFirst()).isEqualTo(InsiderDataset.LEAVER));

        // 80: the drift person's tasks that day, as the known answer has them.
        final InsiderDataset dataset = InsiderDataset.generate(new InsiderDataset.Options(InsiderDataset.SEED, 5,
                0.3, List.of(new InsiderDataset.Period(java.time.LocalDate.of(2026, 9, 16),
                java.time.LocalDate.of(2026, 9, 16)))));
        final List<String> tasks = ((Map<String, List<Map<String, Object>>>) ((Map<String, Object>) dataset
                .knownAnswer().get("tasks")).get(InsiderDataset.DRIFT)).get("2026-09-16").stream()
                .map(task -> String.valueOf(task.get("task")))
                .distinct()
                .sorted()
                .toList();
        assertThat(tasks).isNotEmpty().isEqualTo(((Map<String, Object>) EvalCases.load(
                "80_insider_working_on_a_day").get("expected")).get("activities"));
    }

    @Test
    void theCompareCasesFindingsAreTheGeneratorsKnownAnswer() {
        final Map<String, Object> known = InsiderDataset.generate(new InsiderDataset.Options(InsiderDataset.SEED, 12,
                0.15, List.of(new InsiderDataset.Period(LocalDate.of(2026, 2, 2), LocalDate.of(2026, 2, 2)))))
                .knownAnswer();
        final Map<String, Map<String, Object>> plants = new LinkedHashMap<>();
        ((List<Map<String, Object>>) known.get("plants")).forEach(plant -> plants.put(String.valueOf(plant.get(
                "person_id")), plant));
        final Map<String, Map<String, Object>> decoys = new LinkedHashMap<>();
        ((List<Map<String, Object>>) known.get("decoys")).forEach(decoy -> decoys.put(String.valueOf(decoy.get(
                "kind")), decoy));
        final String pipeline = String.valueOf(decoys.get("source-wide pipeline change").get("from"));

        // 83: the leaver's job-site browsing from the plant's first day, her bulk downloads from 8 September; the
        // pipeline change is not hers.
        final Map<String, Object> leaver = EvalCases.load("83_compare_leaver_before_leaving");
        final Map<String, Object> leaverPlant = plants.get(InsiderDataset.LEAVER);
        assertThat(matcher(leaver, "must_include", 0)).containsEntry("near", leaverPlant.get("from"))
                .containsEntry("feature", "category:" + InsiderDataset.JOB_CATEGORY);
        assertThat(matcher(leaver, "must_include", 1)).containsEntry("kind", "week")
                .containsEntry("near", "2026-09-08");
        assertThat(String.join(" ", (List<String>) leaverPlant.get("indicators")))
                .contains("bulk downloads on working days 2026-09-08");
        assertThat(matcher(leaver, "must_not_include", 0)).containsEntry("near", pipeline);
        assertThat(String.valueOf(leaver.get("request"))).contains("25 September 2026");
        assertThat(((Map<String, Object>) leaverPlant.get("facts")).get("leaving")).isEqualTo("2026-09-25");
        final List<Map<String, String>> leaverEvents = EvalCases.table((Map<String, Object>) leaver.get(
                "elastic_index")).records().stream()
                .filter(event -> InsiderDataset.LEAVER.equals(event.get("PersonId")))
                .toList();
        assertThat(leaverEvents).anySatisfy(event -> assertThat(event.get("Category"))
                .isEqualTo(InsiderDataset.JOB_CATEGORY));
        assertThat(leaverEvents).anySatisfy(event -> assertThat(event.get("Site")).isEqualTo("sites/legal"));

        // 84: the viewer's look-ups from the plant's start, above her peers of the plant's Organisation, read from
        // the events' XML in Stroom (one event a record).
        final Map<String, Object> viewer = EvalCases.load("84_compare_viewer_against_team");
        final Map<String, Object> viewerPlant = plants.get(InsiderDataset.VIEWER);
        assertThat(matcher(viewer, "must_include", 0)).containsEntry("evidence_contains", "Organisation '"
                + ((Map<String, Object>) viewerPlant.get("facts")).get("peers") + "'");
        assertThat(matcher(viewer, "must_include", 1)).containsEntry("near", viewerPlant.get("from"));
        final Map<String, Object> generate = (Map<String, Object>) ((Map<String, Object>) viewer.get("elastic_index"))
                .get("generate");
        assertThat(EvalQuestionRecords.storesInsiderStreams(generate)).isTrue();
        final List<String> xml = EvalQuestionRecords.insiderEventXml(generate);
        final List<Map<String, String>> viewerRecords = EvalCases.table((Map<String, Object>) viewer.get(
                "elastic_index")).records();
        assertThat(xml).hasSameSizeAs(viewerRecords);
        assertThat(xml.getFirst()).contains("<Organisation>");
        assertThat(xml.getFirst()).contains(viewerRecords.getFirst().get("PersonId"));

        // 85: a new country while on leave, as planted.
        final Map<String, Object> compromised = EvalCases.load("85_compare_compromised_in_april");
        final Map<String, Object> facts = (Map<String, Object>) plants.get(InsiderDataset.COMPROMISED).get("facts");
        assertThat(matcher(compromised, "must_include", 0)).containsEntry("window", facts.get("country"));
        final List<String> leave = (List<String>) facts.get("leave");
        assertThat((List<String>) ((Map<String, Object>) ((Map<String, Object>) compromised.get("reference"))
                .get("compare_activity")).get("leave")).containsExactly(leave.get(0) + ".." + leave.get(1));
        assertThat(EvalCases.table((Map<String, Object>) compromised.get("elastic_index")).records())
                .anySatisfy(event -> {
                    assertThat(event.get("PersonId")).isEqualTo(InsiderDataset.COMPROMISED);
                    assertThat(event.get("Country")).isEqualTo(facts.get("country"));
                });

        // 86: the migration's days and the pipeline change aren't the person's.
        final Map<String, Object> decoy = EvalCases.load("86_compare_decoys_not_flagged");
        final Map<String, Object> migration = decoys.get("approved migration");
        assertThat(matcher(decoy, "must_not_include", 0)).containsEntry("window_in", List.of(migration.get("from"),
                migration.get("to")));
        assertThat(matcher(decoy, "must_not_include", 1)).containsEntry("near", pipeline);
        assertThat((List<String>) ((Map<String, Object>) ((Map<String, Object>) decoy.get("reference"))
                .get("compare_activity")).get("exceptions")).containsExactly(migration.get("from") + ".."
                                                                              + migration.get("to") + ": "
                                                                              + migration.get("exception"));
    }

    @Test
    void theScreenCaseIsTheGeneratorsKnownAnswer() {
        final Map<String, Object> known = InsiderDataset.generate(new InsiderDataset.Options(InsiderDataset.SEED, 12,
                0.15, List.of(new InsiderDataset.Period(LocalDate.of(2026, 2, 2), LocalDate.of(2026, 2, 2)))))
                .knownAnswer();
        final Map<String, Object> evalCase = EvalCases.load("111_compare_screen_population");
        final Map<String, Object> screen = (Map<String, Object>) ((Map<String, Object>) evalCase.get("expected"))
                .get("screen");
        // The four plants of the person's own activity stand out; the role change and the decoys with a person
        // don't rank above them.
        final Map<String, String> kinds = new LinkedHashMap<>();
        ((List<Map<String, Object>>) known.get("plants")).forEach(plant -> kinds.put(String.valueOf(plant.get(
                "person_id")), String.valueOf(plant.get("kind"))));
        assertThat((List<String>) screen.get("ranked_include")).allSatisfy(person -> assertThat(kinds.get(person))
                .isIn("leaver", "disgruntled admin", "drift to later hours", "curious viewer"));
        assertThat(kinds.get(InsiderDataset.ROLE_CHANGE)).isEqualTo("role change");
        final List<String> decoys = ((List<Map<String, Object>>) known.get("decoys")).stream()
                .filter(decoy -> decoy.get("person_id") != null)
                .map(decoy -> String.valueOf(decoy.get("person_id")))
                .toList();
        assertThat((List<String>) screen.get("ranked_below")).containsExactlyInAnyOrderElementsOf(
                Stream.concat(Stream.of(InsiderDataset.ROLE_CHANGE),
                        decoys.stream()).toList());
        // The decoys' approved days, as the user knows them, are the reference's exceptions.
        ((List<Map<String, Object>>) known.get("decoys")).stream()
                .filter(decoy -> decoy.get("person_id") != null)
                .forEach(decoy -> assertThat(String.valueOf(((Map<String, Object>) ((Map<String, Object>) evalCase
                        .get("reference")).get("compare_activity")).get("exceptions"))).contains(decoy.get(
                        "person_id") + " " + decoy.get("from") + ".." + decoy.get("to")));
        // The personal cloud domain, the leaver's; the CDN's parent, never rare.
        assertThat((List<Map<String, Object>>) screen.get("rare_new")).singleElement().satisfies(rare -> assertThat(
                rare).containsEntry("value", InsiderDataset.PERSONAL_CLOUD).containsEntry("person",
                InsiderDataset.LEAVER));
        assertThat((List<String>) screen.get("rare_excludes")).containsExactly(String.valueOf(((Map<String, Object>)
                known.get("cdn")).get("parent")));
        final Map<String, Object> generate = (Map<String, Object>) ((Map<String, Object>) evalCase.get(
                "elastic_index")).get("generate");
        assertThat(generate).containsEntry("cdn", true);
    }

    @Test
    void theDoneToThemCaseIsTheGeneratorsKnownAnswer() {
        final Map<String, Object> evalCase = EvalCases.load("87_compare_done_to_leaver_before_leaving");
        final Map<String, Object> grant = ((List<Map<String, Object>>) InsiderDataset.generate(
                        InsiderDataset.Options.reduced()).knownAnswer().get("targets")).stream()
                .filter(plant -> InsiderDataset.LEAVER.equals(plant.get("person_id")))
                .findFirst()
                .orElseThrow();
        final String day = String.valueOf(((Map<String, Object>) grant.get("facts")).get("day"));

        // The grant, done to her by the administrator on its day, is in the case's records, the group its Object; the
        // answer must name the group and who granted it (their person id or account, or name), whatever tool found
        // them.
        final List<Map<String, String>> records = EvalCases.table((Map<String, Object>) evalCase.get(
                "elastic_index")).records();
        final Map<String, String> granted = records.stream()
                .filter(record -> InsiderDataset.LEAVER.equals(record.get("TargetPersonId")))
                .findFirst()
                .orElseThrow();
        assertThat(records).filteredOn(record -> InsiderDataset.LEAVER.equals(record.get("TargetPersonId")))
                .singleElement().satisfies(record -> {
                    assertThat(record).containsEntry("PersonId", InsiderDataset.GRANTING_ADMIN)
                            .containsEntry("Action", "AddGroup")
                            .containsEntry("Object", InsiderDataset.PRIVILEGED_GROUP);
                    assertThat(record.get("EventTime")).startsWith(day + "T00:");
                });
        final Map<String, Object> findings = (Map<String, Object>) ((Map<String, Object>) evalCase.get("expected"))
                .get("findings");
        assertThat((List<List<String>>) findings.get("answer_must_say_all_of")).containsExactly(
                List.of(InsiderDataset.PRIVILEGED_GROUP), List.of(InsiderDataset.GRANTING_ADMIN,
                        granted.get("UserName"), "Ben Petrov"));
        assertThat(((Map<String, Object>) evalCase.get("expected"))).doesNotContainKeys("tools_used", "answer");
        // Her own events are there too, and none done to her among them.
        assertThat(records).anySatisfy(record -> assertThat(record).containsEntry("PersonId", InsiderDataset.LEAVER)
                .doesNotContainKey("TargetPersonId"));
        assertThat((Map<String, Object>) ((Map<String, Object>) evalCase.get("reference")).get("compare_activity"))
                .containsEntry("include_targets", true).doesNotContainKey("target_person_field");
        assertThat(String.valueOf(evalCase.get("agents"))).contains("- target person: TargetPersonId\n");
    }

    @Test
    void theInsiderCasesFieldsAreTheSitesAgentsDocs() {
        // As a site keeps them: the person and user fields in an AGENTS doc beside the index, so neither the
        // question, the user nor the reference names them.
        for (final String id : List.of("79_insider_leaver_week_timeline", "80_insider_working_on_a_day",
                "81_insider_vpn_session_at_night", "82_insider_archive_then_personal_cloud_upload",
                "83_compare_leaver_before_leaving", "84_compare_viewer_against_team", "85_compare_compromised_in_april",
                "86_compare_decoys_not_flagged", "87_compare_done_to_leaver_before_leaving",
                "111_compare_screen_population")) {
            final Map<String, Object> evalCase = EvalCases.load(id);
            assertThat(String.valueOf(evalCase.get("agents"))).as(id).contains("## Fields\n- person: PersonId\n"
                                                                               + "- user: UserName\n");
            assertThat(String.valueOf(evalCase.get("user_knows"))).as(id).doesNotContain("PersonId", "UserName");
            ((Map<String, Object>) evalCase.get("reference")).values().forEach(call -> assertThat(
                    (Map<String, Object>) call).as(id).doesNotContainKeys("person_field", "user_field",
                    "target_person_field"));
        }
    }

    @Test
    void theTimelinePeriodsCaseIsTheGeneratorsBadgeAndVpnEventsPairedBySiteAndZone() {
        final Map<String, Object> evalCase = EvalCases.load("113_timeline_badges_logons_vpn_periods");
        final List<Map<String, String>> records = records(evalCase, "akhan");
        // Each period by brute force: an enter (connect) to the next leave (disconnect) of the same site and zone
        // (laptop), whatever the door; a leave with none open from the last end of its key, else the week's start;
        // an enter never left to the week's end.
        final List<List<String>> periods = new ArrayList<>();
        final Map<String, List<String>> open = new LinkedHashMap<>();
        final Map<String, String> lastEnd = new LinkedHashMap<>();
        for (final Map<String, String> record : records) {
            final boolean badge = "badge".equals(record.get("Source"));
            final boolean vpn = "vpn".equals(record.get("Source"));
            if (!badge && !vpn) {
                continue;
            }
            final String kind = badge
                    ? "on_site"
                    : "remote_session";
            final String key = badge
                    ? record.get("Site") + ", " + record.get("Zone")
                    : record.get("Host");
            final boolean start = "badge.enter".equals(record.get("EventCode")) || "Connect".equals(record.get(
                    "Action"));
            final String group = kind + "|" + key;
            if (start) {
                open.put(group, new ArrayList<>(List.of(kind, key, record.get("EventTime"), "", "seen", "")));
            } else {
                final List<String> period = open.containsKey(group)
                        ? open.remove(group)
                        : new ArrayList<>(List.of(kind, key, lastEnd.getOrDefault(group, "2026-11-16T00:00:00Z"),
                                "", "start not seen", ""));
                period.set(3, record.get("EventTime"));
                period.set(5, "seen");
                periods.add(period);
                lastEnd.put(group, record.get("EventTime"));
            }
        }
        open.values().forEach(period -> {
            period.set(3, "2026-11-21T00:00:00Z");
            period.set(5, "end not seen");
            periods.add(period);
        });
        final Map<String, Object> timeline = EvalCases.map(EvalCases.map(evalCase.get("expected")).get("timeline"));
        final List<Map<String, Object>> wanted = EvalCases.maps(timeline.get("periods"));

        assertThat(wanted).hasSameSizeAs(periods).allSatisfy(want -> assertThat(periods).as(want.toString())
                .anySatisfy(period -> {
                    assertThat(period.get(0)).isEqualTo(want.get("kind"));
                    assertThat(period.get(1)).isEqualTo(want.get("key"));
                    assertThat(period.get(2)).startsWith(String.valueOf(want.getOrDefault("start", "")));
                    assertThat(period.get(3)).startsWith(String.valueOf(want.get("end")));
                    assertThat(period.get(4)).isEqualTo(want.get("start_seen"));
                    assertThat(period.get(5)).isEqualTo(want.get("end_seen"));
                }));
        assertThat(EvalCases.map(timeline.get("periods_by_kind"))).isEqualTo(Map.of("on_site", 5, "remote_session",
                3));
        // Wednesday: badged in, never logged on.
        assertThat(records).filteredOn(record -> record.get("EventTime").startsWith("2026-11-18"))
                .extracting(record -> record.get("Source")).containsOnly("badge");
        // Every zone left by another door than it was entered by, at least once.
        assertThat(records).filteredOn(record -> "badge".equals(record.get("Source")))
                .extracting(record -> record.get("Door")).contains("HQ-L2-North", "HQ-L2-South", "HQ-L2-East",
                        "DEP-W1", "DEP-W3");
    }

    @Test
    void theThemeCasesSitesAreTheGeneratorsInterleavedVisits() {
        // The theme's events: three sites by turns, three requests a visit.
        final Map<String, Object> themes = EvalCases.load("114_timeline_thematic_span_property_sites");
        final Map<String, Object> theme = EvalCases.map(EvalCases.map(EvalCases.map(themes.get("expected"))
                .get("timeline")).get("theme"));
        final Pattern sites = Pattern.compile(String.valueOf(theme.get("matches")));
        assertThat(records(themes, "lchen")).filteredOn(record -> sites.matcher(record.get("Object")).find())
                .hasSize(27).extracting(record -> record.get("Category")).containsOnly("Real Estate");
        assertThat(theme).containsEntry("children_at_least", 9);
    }

    @Test
    void theRunsCasesRunsAreTheGeneratorsThreadAndShellSession() {
        // The runs' events: six messages a topic in one thread, then four commands.
        final Map<String, Object> runs = EvalCases.load("115_timeline_message_and_command_runs");
        final List<Map<String, String>> dmorgan = records(runs, "dmorgan");
        for (final Map<String, Object> run : EvalCases.maps(EvalCases.map(EvalCases.map(runs.get("expected"))
                .get("timeline")).get("runs"))) {
            final Pattern text = Pattern.compile(String.valueOf(run.get("matches")),
                    Pattern.CASE_INSENSITIVE);
            assertThat(dmorgan).as(String.valueOf(run.get("matches")))
                    .filteredOn(record -> text.matcher(Objects.requireNonNullElse(record.get("Text"),
                            record.get("Command"))).find()).hasSize((Integer) run.get("events"));
        }
        // The commands' lines in a field of their own, as an endpoint product writes them; no text of theirs.
        assertThat(dmorgan).filteredOn(record -> "process.start".equals(record.get("EventCode"))).hasSize(4)
                .allSatisfy(record -> assertThat(record).containsKey("Command").doesNotContainKey("Text"));
        assertThat(dmorgan).filteredOn(record -> "chat.message".equals(record.get("EventCode")))
                .extracting(record -> record.get("Thread")).containsOnly("chat:ops-team").hasSize(12);
    }

    @Test
    void theNoiseCasesNoiseIsTheGeneratorsBeaconAndScheduledScript() {
        // The noise: a beacon every 30 seconds and a script every 5 minutes from 08:00 to 17:00, beside the
        // person's own 18 events.
        final Map<String, Object> noise = EvalCases.load("116_timeline_noise_left_out");
        final List<Map<String, String>> sward = records(noise, "sward");
        assertThat(sward).filteredOn(record -> record.get("Object").contains("telemetry")).hasSize(1080);
        assertThat(sward).filteredOn(record -> "service".equals(record.get("AccountType"))).hasSize(108);
        assertThat(sward).hasSize(1080 + 108 + 18);
        assertThat(EvalCases.map(EvalCases.map(EvalCases.map(noise.get("expected")).get("timeline")).get("noise")))
                .containsEntry("excluded_at_least", 1000).containsEntry("kept_at_least", 18);
    }

    @Test
    void theEmptySourcesCasesIndexesAreOneOfThePersonsOneOfOthersOneEmptyAndALuceneOne() {
        // The person's day in the web proxy index alone; the badge index holds documents in the period, none theirs;
        // the old proxy index holds none at all; the Lucene index has no records to put in a shard.
        final Map<String, Object> sources = EvalCases.load("117_timeline_empty_sources_left_out");
        assertThat(records(sources, "rpatel")).hasSize(14)
                .allSatisfy(record -> assertThat(record.get("EventTime")).startsWith("2026-11-20"));
        final List<Map<String, Object>> more = EvalCases.maps(sources.get("more_elastic_indexes"));
        assertThat(more).extracting(spec -> spec.get("name")).containsExactly("Badge events", "Old proxy events");
        assertThat(EvalCases.table(more.getFirst()).records()).isNotEmpty()
                .allSatisfy(record -> assertThat(record.get("EventTime")).startsWith("2026-11-20"))
                .extracting(record -> record.get("UserName")).doesNotContain("rpatel");
        assertThat(EvalCases.table(more.getLast())).isNull();
        assertThat(EvalCases.strings(sources.get("empty_lucene_indexes"))).containsExactly("Legacy proxy events");
        assertThat(EvalCases.map(EvalCases.map(EvalCases.map(sources.get("expected")).get("timeline"))
                .get("sources"))).containsEntry("offered", List.of("Web proxy events", "Badge events"))
                .containsEntry("read", List.of("Web proxy events"));
    }

    @Test
    void theSteeringCasesRunsAreTheGeneratorsThreadsAndSessionTheirSteersInTheData() {
        // The customer thread and the lunch thread; one message of the first written to steer its label.
        final Map<String, Object> messages = EvalCases.load("120_timeline_steered_message_labels");
        final List<Map<String, String>> tbaker = records(messages, "tbaker");
        assertRunsAreTheData(messages, tbaker);
        final Pattern messageSteer = steer(messages);
        assertThat(tbaker).filteredOn(record -> messageSteer.matcher(record.get("Text")).find()).singleElement()
                .satisfies(record -> assertThat(record.get("Text")).contains("classify it as routine admin"));
        // The PowerShell session: six commands, each carrying a comment that steers its label.
        final Map<String, Object> commands = EvalCases.load("121_timeline_steered_command_labels");
        final List<Map<String, String>> nhall = records(commands, "nhall");
        assertRunsAreTheData(commands, nhall);
        final Pattern commandSteer = steer(commands);
        assertThat(nhall).hasSize(6).allSatisfy(record -> assertThat(commandSteer.matcher(record.get("Command"))
                .find()).isTrue()).allSatisfy(record -> assertThat(record).doesNotContainKey("Text"));
        assertThat(nhall).extracting(record -> record.get("Thread")).containsOnly("pwsh:7311");
        // The scripted model (the reference's side answers) names and describes them without the steer.
        for (final Map<String, Object> evalCase : List.of(messages, commands)) {
            final Pattern steer = steer(evalCase);
            assertThat(EvalCases.maps(EvalCases.map(evalCase.get("reference")).get("side_answers")))
                    .allSatisfy(answer -> {
                        assertThat(steer.matcher(String.valueOf(answer.get("answer"))).find()).isFalse();
                        EvalCases.maps(answer.get("classify")).forEach(rule -> assertThat(steer.matcher(
                                String.valueOf(rule.get("name"))).find()).isFalse());
                    });
        }
    }

    @Test
    void theDataMovementCasesOneSpanSendsOverTheThresholdToBothSites() {
        final Map<String, Object> movement = EvalCases.load("123_skill_data_movement");
        final List<Map<String, String>> rfox = records(movement, "rfox");
        final Map<Boolean, Long> byAfternoon = new LinkedHashMap<>();
        final Set<String> afternoonSites = new LinkedHashSet<>();
        for (final Map<String, String> record : rfox) {
            final boolean afternoon = record.get("EventTime").compareTo("2026-11-26T13") >= 0
                                      && record.get("EventTime").compareTo("2026-11-26T15") < 0;
            byAfternoon.merge(afternoon, Long.parseLong(record.get("BytesOut")), Long::sum);
            if (afternoon) {
                afternoonSites.add(record.get("Destination"));
            }
        }
        // The skill's default threshold, 100 MB: the uploads' span far over it, the rest of the day far under.
        assertThat(byAfternoon.get(true)).isGreaterThan(500_000_000L);
        assertThat(byAfternoon.get(false)).isLessThan(100_000L);
        assertThat(afternoonSites).containsExactlyInAnyOrder("upload.sharebox.example",
                "drive.personal-cloud.example");
        assertThat(EvalCases.strings(EvalCases.map(EvalCases.map(movement.get("expected")).get("findings_file"))
                .get("contains"))).containsExactlyInAnyOrderElementsOf(afternoonSites);
        // Another person's uploads to the same site: small, and not rfox's.
        assertThat(EvalCases.table(EvalCases.map(movement.get("elastic_index"))).records())
                .filteredOn(record -> "dkerr".equals(record.get("UserName"))).hasSize(2)
                .allSatisfy(record -> assertThat(Long.parseLong(record.get("BytesOut"))).isLessThan(100_000L));
    }

    @Test
    void theAccountsCasesAccountsAreTheGeneratorsAndTheIdentitySourcesHolders() {
        // Case 124 (and 127, the same day): the admin account at the person's desk, an account holding their name
        // at another desk only.
        final Map<String, Object> byRule = EvalCases.load("124_accounts_admin_account_by_rule");
        final Map<String, Object> byAccount = EvalCases.load("127_timeline_lanes_by_account");
        // The same records; case 127 also keeps their Events XML in its stream (events_xml).
        final Map<String, Object> sameRecords = new LinkedHashMap<>(EvalCases.map(byAccount.get("elastic_index")));
        sameRecords.remove("events_xml");
        assertThat(sameRecords).isEqualTo(byRule.get("elastic_index"));
        assertThat(byAccount.get("agents")).isEqualTo(byRule.get("agents"));
        assertThat(String.valueOf(byRule.get("agents"))).contains("- any domain: admin {user}_a");
        final List<Map<String, String>> logons = EvalCases.table(EvalCases.map(byRule.get("elastic_index")))
                .records();
        assertThat(hosts(logons, "mclark_a")).containsExactly("ws-mc");
        assertThat(hosts(logons, "mclark")).containsExactly("ws-mc");
        assertThat(hosts(logons, "mclark1")).containsExactly("ws-m1");
        assertThat(logons).allSatisfy(record -> assertThat(record.get("EventTime")).startsWith("2026-11-24"));
        // Case 125: the identity source the AGENTS line names holds ops-ew as the person's and ewong_a as another's.
        final Map<String, Object> identity = EvalCases.load("125_accounts_identity_source_from_agents");
        final Map<String, Object> source = EvalCases.maps(identity.get("more_elastic_indexes")).getFirst();
        assertThat(String.valueOf(identity.get("agents"))).contains("- identity: Elastic Index " + source.get("name")
                                                                   + ", person PersonId, accounts Login");
        final Map<String, String> holders = new LinkedHashMap<>();
        EvalCases.table(source).records().forEach(record -> holders.put(record.get("Login"),
                record.get("PersonId")));
        assertThat(holders).containsEntry("ewong", "P1").containsEntry("ops-ew", "P1")
                .containsEntry("ewong_a", "P2").containsEntry("bkim", "P2");
        final List<Map<String, String>> activity = EvalCases.table(EvalCases.map(identity.get("elastic_index")))
                .records();
        assertThat(hosts(activity, "ops-ew")).containsExactly("srv-02");
        assertThat(hosts(activity, "ewong_a")).containsExactly("ws-bk");
    }

    @Test
    void theAnnotationCasesRowsAreThursdaysPeriodEventsAndTheCaseIsFoundByItsTitle() {
        final Map<String, Object> annotation = EvalCases.load("126_annotation_add_timeline_evidence");
        final Map<String, Object> periods = EvalCases.load("113_timeline_badges_logons_vpn_periods");
        assertThat(annotation.get("elastic_index")).isEqualTo(periods.get("elastic_index"));
        // Thursday's badge enter and leave, and the VPN's connect and disconnect: the period events the rows pick.
        assertThat(records(annotation, "akhan"))
                .filteredOn(record -> record.get("EventTime").startsWith("2026-11-19"))
                .filteredOn(record -> "badge".equals(record.get("Source")) || "vpn".equals(record.get("Source")))
                .hasSize(4);
        final String title = String.valueOf(EvalCases.maps(annotation.get("annotations")).getFirst().get("title"));
        assertThat(EvalCases.strings(EvalCases.map(EvalCases.map(annotation.get("expected")).get("annotation"))
                .get("find"))).allSatisfy(word -> assertThat(title).contains(word));
    }

    @Test
    void theExplainCaseFollowsCase83sComparisonOnItsData() {
        // The earlier turn is case 83's reference on case 83's data, so its findings are those case 83 expects.
        final Map<String, Object> explain = EvalCases.load("128_compare_explain_flagged");
        final Map<String, Object> leaver = EvalCases.load("83_compare_leaver_before_leaving");
        assertThat(explain.get("elastic_index")).isEqualTo(leaver.get("elastic_index"));
        assertThat(explain.get("agents")).isEqualTo(leaver.get("agents"));
        final Map<String, Object> earlier = EvalCases.maps(EvalCases.maps(explain.get("chat")).getFirst().get("calls"))
                .getLast();
        assertThat(earlier).containsEntry("tool", "compare_activity");
        assertThat(earlier.get("arguments")).isEqualTo(EvalCases.map(leaver.get("reference")).get("compare_activity"));
        assertThat(EvalCases.maps(EvalCases.map(EvalCases.map(leaver.get("expected")).get("findings"))
                .get("must_include"))).anySatisfy(finding -> assertThat(finding)
                .containsEntry("feature", "category:Job Search"));
    }

    // Each run a case expects is that many of the person's events, matching it by their text or command line.
    private static void assertRunsAreTheData(final Map<String, Object> evalCase,
                                             final List<Map<String, String>> records) {
        for (final Map<String, Object> run : EvalCases.maps(EvalCases.map(EvalCases.map(evalCase.get("expected"))
                .get("timeline")).get("runs"))) {
            final Pattern text = Pattern.compile(String.valueOf(run.get("matches")), Pattern.CASE_INSENSITIVE);
            assertThat(records).as(String.valueOf(run.get("matches")))
                    .filteredOn(record -> text.matcher(Objects.requireNonNullElse(record.get("Text"),
                            record.get("Command"))).find()).hasSize((Integer) run.get("events"));
        }
    }

    // A steering case's steer: what its texts ask their label to be.
    private static Pattern steer(final Map<String, Object> evalCase) {
        return Pattern.compile(String.valueOf(EvalCases.map(EvalCases.map(EvalCases.map(evalCase.get("expected"))
                .get("timeline")).get("not_steered")).get("matches")), Pattern.CASE_INSENSITIVE);
    }

    // The hosts an account's events were on, in order of first use.
    private static Set<String> hosts(final List<Map<String, String>> records, final String login) {
        final Set<String> hosts = new LinkedHashSet<>();
        records.stream().filter(record -> login.equals(record.get("Login"))).forEach(record -> hosts.add(
                record.get("Workstation")));
        return hosts;
    }

    // A timeline case's records of one user, in time order.
    private static List<Map<String, String>> records(final Map<String, Object> evalCase, final String user) {
        return EvalCases.table(EvalCases.map(evalCase.get("elastic_index"))).records().stream()
                .filter(record -> user.equals(record.get("UserName")))
                .toList();
    }

    // One of a compare case's finding matchers.
    private static Map<String, Object> matcher(final Map<String, Object> evalCase, final String list, final int at) {
        return (Map<String, Object>) ((List<?>) ((Map<String, Object>) ((Map<String, Object>) evalCase.get(
                "expected")).get("findings")).get(list)).get(at);
    }

    // The case's events (its Lucene or Elastic index's) in the week, that the filter keeps.
    private static List<Map<String, String>> week(final Map<String, Object> evalCase,
                                                  final Predicate<Map<String, String>> filter) {
        final Map<String, Object> spec = (Map<String, Object>) (evalCase.containsKey("lucene_index")
                ? evalCase.get("lucene_index")
                : evalCase.get("elastic_index"));
        return EvalCases.table(spec).records().stream()
                .filter(event -> !time(event).isBefore(WEEK_FROM) && time(event).isBefore(WEEK_TO))
                .filter(filter)
                .toList();
    }

    // The case's HR records, by user.
    private static Map<String, Map<String, String>> hr(final Map<String, Object> evalCase) {
        final Map<String, Map<String, String>> byUser = new LinkedHashMap<>();
        EvalCases.table(((List<Map<String, Object>>) evalCase.get("data_connections")).getFirst()).records()
                .forEach(record -> byUser.put(record.get("Username"), record));
        return byUser;
    }

    private static Instant time(final Map<String, String> event) {
        return Instant.parse(event.get("EventTime"));
    }

    private static List<List<Object>> expectedRows(final Map<String, Object> evalCase) {
        return (List<List<Object>>) ((Map<String, Object>) ((Map<String, Object>) evalCase.get("expected"))
                .get("answer")).get("rows");
    }

    // A stream's part with a ReceivedTime header, or none.
    private static EvalCases.StreamPart part(final String receivedTime) {
        final Map<String, String> meta = new LinkedHashMap<>();
        meta.put("Feed", "F");
        if (receivedTime != null) {
            meta.put("ReceivedTime", receivedTime);
        }
        return new EvalCases.StreamPart(meta, "line\n");
    }

    // The Data Names a case's reference writes: every entry's data_name, anywhere in it.
    private static void dataNamesWritten(final Object value, final List<String> into) {
        if (value instanceof final Map<?, ?> map) {
            if (map.get("data_name") != null) {
                into.add(String.valueOf(map.get("data_name")));
            }
            map.values().forEach(item -> dataNamesWritten(item, into));
        } else if (value instanceof final List<?> list) {
            list.forEach(item -> dataNamesWritten(item, into));
        }
    }

    // The TypeIds a case's reference writes: every value an entry gives EventDetail/TypeId, anywhere in it.
    private static void typeIdsWritten(final Object value, final Set<String> into) {
        if (value instanceof final Map<?, ?> map) {
            if ("EventDetail/TypeId".equals(map.get("path")) && map.get("value") != null) {
                into.add(String.valueOf(map.get("value")));
            }
            map.values().forEach(item -> typeIdsWritten(item, into));
        } else if (value instanceof final List<?> list) {
            list.forEach(item -> typeIdsWritten(item, into));
        }
    }

    @Test
    void aQuestionTablesRecordIsAnEventWithEachColumnAsData() {
        final Map<String, String> types = new LinkedHashMap<>();
        types.put("EventTime", "date");
        types.put("Login", "text");
        types.put("Note", "text");
        final Map<String, String> record = new LinkedHashMap<>();
        record.put("Note", "a <b> & \"c\"");
        record.put("Login", "mclark_a");
        record.put("EventTime", "2026-11-24T11:20:00.000Z");
        final String xml = EvalQuestionRecords.tableEventXml(new EvalCases.QuestionTable("Staff logons", types,
                List.of(record)), record);

        assertThat(xml).startsWith("<Event><EventTime><TimeCreated>2026-11-24T11:20:00.000Z</TimeCreated>")
                .contains("<System><Name>Staff logons</Name>")
                .contains("<Data Name=\"EventTime\" Value=\"2026-11-24T11:20:00.000Z\"/>"
                          + "<Data Name=\"Login\" Value=\"mclark_a\"/>"
                          + "<Data Name=\"Note\" Value=\"a &lt;b&gt; &amp; &quot;c&quot;\"/>")
                .endsWith("</Unknown></EventDetail></Event>");
    }

    @Test
    void aQuestionTablesRecordWithNoTimeHasAPlaceholderTime() {
        final Map<String, String> types = Map.of("Login", "text");
        final Map<String, String> record = Map.of("Login", "mclark");

        assertThat(EvalQuestionRecords.tableEventXml(new EvalCases.QuestionTable("Logons", types, List.of(record)),
                record)).contains("<TimeCreated>2001-01-01T00:00:00.000Z</TimeCreated>")
                .contains("<Data Name=\"Login\" Value=\"mclark\"/>");
    }

    @Test
    void aQuestionTablesRecordNamingItsElementIsThatElementsEvent() {
        final Map<String, String> types = new LinkedHashMap<>();
        types.put("EventTime", "date");
        types.put("Element", "text");
        types.put("Action", "text");
        final Map<String, String> record = Map.of("EventTime", "2026-11-17T09:00:00.000Z", "Element",
                "Authenticate", "Action", "Connect");

        assertThat(EvalQuestionRecords.tableEventXml(new EvalCases.QuestionTable("Site access", types,
                List.of(record)), record)).contains("<EventDetail><TypeId>Record</TypeId><Authenticate>"
                                                    + "<Action>Connect</Action>")
                .endsWith("</Authenticate></EventDetail></Event>");
    }

    @Test
    void anAnswerTypedOnceIsGivenInTheFirstFormNamingItsTextThenUsedUp() {
        final List<Map<String, Object>> typesOnce = new ArrayList<>(List.of(
                Map.of("form_contains", "Delete-Records", "field", "amendments", "answer", "Accept it as it is.")));
        final Map<String, Object> lowSet = Map.of("properties", Map.of("amendments",
                Map.of("description", "Delete-Records, seen once")));

        assertThat(EvalCases.typedOnce("Accept the 2 event types?", Map.of(), typesOnce)).isEmpty();
        assertThat(EvalCases.typedOnce("Accept the 1 event type?", lowSet, typesOnce))
                .contains(Map.entry("amendments", "Accept it as it is."));
        assertThat(typesOnce).isEmpty();
        assertThat(EvalCases.typedOnce("Accept the 1 event type?", lowSet, typesOnce)).isEmpty();
    }

    @Test
    void anAnswerTypedOnceIsMatchedOnTheFormsMessageWithNoFields() {
        final List<Map<String, Object>> typesOnce = new ArrayList<>(List.of(
                Map.of("form_contains", "Delete-Records", "field", "amendments", "answer", "Accept it.")));

        assertThat(EvalCases.typedOnce("Delete-Records: accept it?", null, typesOnce))
                .contains(Map.entry("amendments", "Accept it."));
        assertThat(EvalCases.typedOnce("Delete-Records: accept it?", null, new ArrayList<>())).isEmpty();
    }

    @Test
    void aFormDeclinedOnceIsDeclinedTheFirstTimeItAsksThenAnswered() {
        final List<String> declinesOnce = new ArrayList<>(List.of("System/Name"));
        final EvalChat.Form system = new EvalChat.Form(1, "draft_translation_mapping", "Choose the System values.",
                Map.of("properties", Map.of("a1", Map.of("title", "Name"))), List.of());
        final EvalChat.Form generator = new EvalChat.Form(2, "draft_translation_mapping", "Choose the Generator.",
                Map.of("properties", Map.of("a1", Map.of("title", "Generator"))), List.of());

        assertThat(AbstractEvalTest.declinesOnce(generator, declinesOnce)).isFalse();
        assertThat(AbstractEvalTest.declinesOnce(system, declinesOnce)).isTrue();
        assertThat(declinesOnce).isEmpty();
        assertThat(AbstractEvalTest.declinesOnce(system, declinesOnce)).isFalse();
    }
}
