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

import stroom.util.json.JsonUtil;
import stroom.util.yaml.YamlUtil;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/// The evaluation set (the `eval` resources, a YAML file a case): each case's sample, request, reference solution
/// and what its Events must hold.
///
/// One value may read differently from one YAML reader to another: case 48's drop rule `{..., reason: damaged lines
/// (not JSON), shown to the user}`, whose reason holds a comma. Only the reason's text can differ, which no check
/// reads.
@SuppressWarnings("unchecked")
final class EvalCases {

    /// The cases, by id (the file's name without `.yaml`), in order.
    static final List<String> IDS = List.of("01_csv_vpn", "02_json_alert", "03_json_nested_process",
            "04_json_embedded", "05_xml_ns_files", "06_syslog5424_ssh", "07_syslog3164_sudo", "08_kv_firewall",
            "09_csv_noheader_copy", "10_xml_attrs_lock", "11_jsonl_message_text", "12_xml_fragments_events",
            "13_json_embedded_message", "14_csv_two_files_variants", "15_csv_lookup_reference_data",
            "16_json_batches_items", "17_csv_firewall_mixed", "18_json_event_string_freetext",
            "19_jsonl_message_layouts", "20_csv_coded_with_docs", "21_csv_connections_odd_fields",
            "22_syslog_cef_gateway", "23_pipe_quoted_helpdesk", "24_csv_noheader_quoted_print",
            "25_syslog_kv_nil_proxy", "26_xml_fragments_windows_ns", "27_endash_auth_messages",
            "28_xml_records_badges", "29_csv_large_files_proxy", "30_jsonl_two_shapes_idp",
            "31_kv_awkward_times_fortigate", "32_xml_fragments_windows_many", "33_csv_cp1252_hr",
            "34_jsonl_schema_traps_nac", "35_xml_fragments_secretserver_messages",
            "36_xml_fragments_secretserver_whole_export", "37_cef_gateway_whole_day",
            "38_json_array_one_line_alerts", "39_w3c_bluecoat_proxy", "40_json_cloudtrail_records",
            "41_java_multiline_app", "42_csv_quoted_newlines_tickets", "43_syslog_csv_palo_alto_traffic",
            "44_custom_tilde_delimited", "45_jsonl_gelf", "46_jsonl_ecs_input", "47_kv_fortios_native",
            "48_jsonl_damaged_lines", "49_jsonl_soap_payload", "50_kv_mail_repeated_keys", "51_kv_unicode_ansi",
            "52_postgres_multiline_sql", "53_cri_container_partial_lines", "54_jsonl_session_times",
            "55_kv_two_event_times", "56_jsonl_azure_audit_aggregated", "57_jsonl_collector_paths",
            "58_jsonl_pega_wrapper", "59_jsonl_windows_meta_roles", "60_jsonl_azure_audit_new_group",
            "61_jsonl_azure_audit_join_group", "62_esql_top_uploaders_by_domain", "63_esql_daily_uploads_by_domain",
            "64_esql_unsanctioned_uploads_mb", "65_jsonl_held_loggers_many", "66_jsonl_pega_loggers_event_types",
            "67_jsonl_flat_and_nested_keys", "68_csv_documented_codes_many", "69_json_array_membership_alerts",
            "70_jsonl_uncatalogued_records_proposals", "71_stroomql_join_exports_by_department",
            "72_stroomql_leavers_still_logging_on", "73_sequence_logon_then_export_lucene",
            "74_sequence_logon_then_export_elastic", "75_stroomql_join_exports_past_the_row_limit",
            "76_jsonl_entra_audit_changes", "77_timeline_user_week_activity", "78_timeline_proxy_only_user",
            "79_insider_leaver_week_timeline", "80_insider_working_on_a_day", "81_insider_vpn_session_at_night",
            "82_insider_archive_then_personal_cloud_upload", "83_compare_leaver_before_leaving",
            "84_compare_viewer_against_team", "85_compare_compromised_in_april", "86_compare_decoys_not_flagged",
            "87_compare_done_to_leaver_before_leaving", "88_skill_save_from_investigation",
            "89_skill_run_among_distractors", "90_skill_broken_reported_before_running",
            "91_skill_timeline_from_template", "92_skill_add_vpn_source", "93_skill_default_fourteen_days",
            "94_skill_timeline_learns_pair_editor", "95_skill_timeline_learns_pair_viewer",
            "96_skill_undo_last_change", "97_json_hand_written_add_source_ip", "98_agents_fields_from_description",
            "99_agents_fields_under_wrong_heading", "100_agents_change_user_field",
            "101_agents_fields_disagree_with_plan", "102_json_three_feeds_one_shape", "103_json_two_feeds_differ",
            "104_json_dormant_feed", "105_json_feeds_in_two_folders", "106_json_describe_in_place_pre_process",
            "107_json_describe_in_place_shared_two_feeds", "108_json_describe_in_place_users_text_kept",
            "109_json_describe_in_place_timeline_roles", "110_cef_forwarder_two_stages",
            "111_compare_screen_population", "112_jsonl_aggregated_app_loggers_onboarding",
            "113_timeline_badges_logons_vpn_periods", "114_timeline_thematic_span_property_sites",
            "115_timeline_message_and_command_runs", "116_timeline_noise_left_out",
            "117_timeline_empty_sources_left_out", "118_timeline_index_plan_property_sites",
            "119_timeline_index_plan_periods", "120_timeline_steered_message_labels",
            "121_timeline_steered_command_labels", "122_skill_site_presence", "123_skill_data_movement",
            "124_accounts_admin_account_by_rule", "125_accounts_identity_source_from_agents",
            "126_annotation_add_timeline_evidence", "127_timeline_lanes_by_account",
            "128_compare_explain_flagged",
            "129_skill_how_to_find_and_run",
            "130_skill_removable_media_new_device",
            "131_skill_external_email_personal_domain",
            "132_skill_print_volume_out_of_hours",
            "133_jsonl_law_security_events_group",
            "134_jsonl_law_entra_audit_group",
            "135_jsonl_law_windows_event_logs_group",
            "136_jsonl_law_network_cef_syslog_group",
            "137_xml_wef_security_and_sysmon",
            "138_xml_fragments_log4j_xmllayout",
            "139_xml_soap_json_element_mixed_content",
            "140_syslog_kv_bodies_many_devices",
            "141_jsonl_m365_action_words",
            "142_syslog_netscaler_survey_growth",
            "143_jsonl_m365_import_through_common_module", "144_syslog_netscaler_search_and_view",
            "145_mixed_lines_rare_loggers_latest_day", "146_jsonl_app_log_everything_but_audit",
            "147_mixed_envelopes_sap_audit_group", "148_mixed_envelopes_app_json_group",
            "149_csv_coded_docs_kept_sampled_only", "150_csv_error_streams_fixed_from_kept_docs",
            "151_csv_coded_no_docs", "152_csv_error_streams_fixed_from_docs_given",
            "153_jsonl_mft_elastic_example_template", "154_jsonl_event_source_from_meta_headers",
            "155_chat_catalogue_confirmed_in_its_forms", "156_chat_event_source_forms_from_part_headers",
            "157_jsonl_event_source_values_standardised", "158_mixed_formats_told_apart_by_header",
            "159_chat_event_source_names_declined_then_given", "160_chat_long_values_changed_in_the_catalogue",
            "161_chat_disabled_filter_explained", "162_jsonl_mft_elastic_own_committed_template",
            "163_xml_windows_documented_log_cleared_unseen", "164_csv_feed_taken_by_a_legacy_filter",
            "166_mixed_vendor_documented_vault_audit",
            "167_jsonl_fleetdesk_manual_100_pages", "168_kv_gatehouse_manual_300_pages",
            "169_orbis_message_catalogue_manual_564_types",
            "170_jsonl_corvane_activity_reference_two_documents", "171_jsonl_mail_relay_flat_template_objects");

    // The types of a question's columns ([#table]).
    private static final List<String> QUESTION_TYPES = List.of("text", "long", "date");
    // What a case whose data is in the feed already shows of it: the first stream's first parts, each part's first
    // lines.
    private static final int SHOWN_PARTS = 3;
    private static final int SHOWN_PART_LINES = 3;
    // The receipt header naming a part's feed: the generator's, not shown (the stored stream's is the case's own).
    private static final String FEED_HEADER = "Feed";
    /// The points of a build at which a case's later streams may arrive ([#laterStreams]), the default first.
    static final List<String> LATER_POINTS = List.of("translation", "documentation");
    /// A follow-up said when the agent first says it is done ([#followUps]).
    static final String DONE = "done";
    /// The points of a build after which a follow-up may be said ([#followUps]).
    static final List<String> FOLLOW_UP_POINTS = List.of("survey", "translation", "later_streams", "index", DONE);
    /// A known tool limit ([#toolLimits]): the tools refuse the case's reference mapping
    /// (`TranslationMapping` throws on it).
    static final String MAPPING_REFUSED = "reference_mapping_refused";
    /// A known tool limit ([#toolLimits]): the event type catalogue's check refuses the case's reference catalogue
    /// over the case's own records.
    static final String CATALOGUE_REFUSED = "reference_catalogue_refused";
    /// A case's answers its user types once each in a form ([#typedOnce]), in its reference's run and its agent's.
    static final String USER_TYPES_ONCE = "user_types_once";
    /// A case's forms its user declines the first time each asks (by a field's name or title, e.g. System/Name), in its
    /// reference's run and its agent's.
    static final String USER_DECLINES_ONCE = "user_declines_once";
    /// The known tool limits a case may list.
    static final List<String> TOOL_LIMITS = List.of(MAPPING_REFUSED, CATALOGUE_REFUSED);
    // The receipt header a stream's planned create time is in, and how long before now the newest stream falls.
    private static final String RECEIVED_TIME = "ReceivedTime";
    private static final long NEWEST_BEFORE_NOW_MS = 1_000L;
    // The Secret Server export is made of case 35's records.
    private static final String SECRET_SERVER_KINDS = "35_xml_fragments_secretserver_messages";

    private EvalCases() {
        // Static only.
    }

    /// @param id The case's id, e.g. `01_csv_vpn`.
    /// @return The case, as its YAML reads (a long manual's case filled from its generator, [EvalManuals#fill]).
    static Map<String, Object> load(final String id) {
        try (final InputStream in = EvalCases.class.getResourceAsStream("eval/" + id + ".yaml")) {
            if (in == null) {
                throw new IllegalStateException("No evaluation case " + id);
            }
            final Map<String, Object> evalCase = new LinkedHashMap<>(YamlUtil.getVanillaMapper()
                    .readValue(in, Map.class));
            evalCase.put("id", id);
            // A long vendor manual's case: its manual, records and reference made by the manual's generator.
            EvalManuals.fill(evalCase);
            return evalCase;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Whether a case is a question about data already in Stroom (`kind: question`): answered, not built, with its
    /// data put in Stroom before the user asks (`elastic_index`, `lucene_index`, `data_connections`: [#table]), and
    /// scored on the tools used and the answer ([EvalScore#scoreQuestion]).
    ///
    /// @param evalCase The case.
    /// @return True for a question.
    static boolean isQuestion(final Map<String, Object> evalCase) {
        return "question".equals(evalCase.get("kind"));
    }

    /// Whether a case is a flow (`reference.flow`): a build carried through a longer chat, the user's follow-ups and
    /// streams arriving during it, as [AbstractEvalTest#runFlowReference] runs it.
    ///
    /// @param evalCase The case.
    /// @return True for a flow case.
    static boolean isFlow(final Map<String, Object> evalCase) {
        return map(evalCase.get("reference")).get("flow") != null;
    }

    /// Whether a case is a chat about skills (`kind: skill`, or standing instructions, `kind: instructions`): run in
    /// Stroom's own chat ([stroom.ai.impl.EvalChat]), where `propose_skill` (or `propose_instructions`) offers its
    /// 'Review and apply' button, after its setup ([AbstractEvalTest#setUpSkill]): a question's data, the skills docs
    /// (or AGENTS docs and index plans), the user who chats and the chat's earlier turns. Scored on the calls made,
    /// the proposals and what the agent told the user ([EvalScore#scoreSkill]).
    ///
    /// @param evalCase The case.
    /// @return True for a skill case.
    static boolean isSkill(final Map<String, Object> evalCase) {
        return "skill".equals(evalCase.get("kind")) || isInstructions(evalCase) || isChat(evalCase);
    }

    /// Whether a case is a chat about a tool that asks the user in its own forms or asks the chat's model in side
    /// calls (`kind: chat`, e.g. a timeline whose noise the user leaves out in a form): run as a skill case is
    /// ([#isSkill], so it counts as one), with no skills docs, scored on its calls, forms and what its tools wrote
    /// ([EvalScore#scoreSkill]).
    ///
    /// @param evalCase The case.
    /// @return True if it is.
    static boolean isChat(final Map<String, Object> evalCase) {
        return "chat".equals(evalCase.get("kind"));
    }

    /// Whether a case is a chat about standing instructions (`kind: instructions`): run as a skill case is
    /// ([#isSkill], so it counts as one), its proposals the AGENTS docs `propose_instructions` offers, scored by
    /// what the tools would read of them and what `check_instructions` finds ([EvalScore#scoreSkill]).
    ///
    /// @param evalCase The case.
    /// @return True if it is.
    static boolean isInstructions(final Map<String, Object> evalCase) {
        return "instructions".equals(evalCase.get("kind"));
    }

    /// Whether a case's reference drafts a translation from its sample: every case but a question, a skill case, a
    /// hand-written one (which reads the translation back from the pipeline written by hand) and a CEF forwarder
    /// (which starts from Events).
    ///
    /// @param evalCase The case.
    /// @return True for a case whose reference drafts its translation.
    static boolean isDrafted(final Map<String, Object> evalCase) {
        return !isQuestion(evalCase) && !isSkill(evalCase) && handWritten(evalCase) == null
               && forwarding(evalCase) == null;
    }

    /// A CEF forwarder case's setup (`setup: {forwarding: ...}`): an Events feed and a
    /// forwarding template of two stages whose shared XSLT writes the Kafka records
    /// ([AbstractEvalTest#setUpForwarding]), for a build that sends the feed's Events as CEF through it.
    ///
    /// @param evalCase The case.
    /// @return The setup's spec, or null for a case that has none.
    static Map<String, Object> forwarding(final Map<String, Object> evalCase) {
        return map(evalCase.get("setup")).get("forwarding") instanceof final Map<?, ?> spec
                ? (Map<String, Object>) spec
                : null;
    }

    /// A hand-written case's setup (`setup: {hand_written: ...}`): a feed whose translation was written by hand in
    /// Stroom and never by the tools ([AbstractEvalTest#setUpHandWritten]), for a build that starts from it.
    ///
    /// @param evalCase The case.
    /// @return The setup's spec, or null for a case that has none.
    static Map<String, Object> handWritten(final Map<String, Object> evalCase) {
        return map(evalCase.get("setup")).get("hand_written") instanceof final Map<?, ?> spec
                ? (Map<String, Object>) spec
                : null;
    }

    /// A case's processor filter outside its build (`setup: {legacy_filter: ...}`): a pipeline made by hand in Stroom
    /// with a filter selecting the case's feed by name and a stream type, with no Pipeline term, made before the build
    /// ([AbstractEvalTest#setUpLegacyFilter]).
    ///
    /// @param evalCase The case.
    /// @return The setup's spec, or null for a case that has none.
    static Map<String, Object> legacyFilter(final Map<String, Object> evalCase) {
        return map(evalCase.get("setup")).get("legacy_filter") instanceof final Map<?, ?> spec
                ? (Map<String, Object>) spec
                : null;
    }

    /// How a build case indexes into Elasticsearch (`reference.elastic_index`: `naming_choice`, the user's answer in
    /// the naming form; `convention`; `custom_namespaces`), for its reference ([AbstractEvalTest#elasticIndex]).
    ///
    /// @param evalCase The case.
    /// @return The spec, empty for a case indexing into Lucene.
    static Map<String, Object> elasticIndex(final Map<String, Object> evalCase) {
        return map(map(evalCase.get("reference")).get("elastic_index"));
    }

    /// The example index template the case's user pastes when asked for one (`example_index_template`), as they
    /// paste it: a sibling source's, from Kibana's Dev Tools.
    ///
    /// @param evalCase The case.
    /// @return The example, or null for a case whose user has none.
    static String exampleIndexTemplate(final Map<String, Object> evalCase) {
        return evalCase.get("example_index_template") instanceof final String example && !example.isBlank()
                ? example
                : null;
    }

    /// The user's own index template for the case's index (`own_index_template`), as their cluster admin committed it
    /// before the build: a Dev Tools request whose `<INDEX>` is the index's name.
    ///
    /// @param evalCase  The case.
    /// @param indexName The index the build writes to.
    /// @return The request, or null for a case whose user has none.
    static String ownIndexTemplate(final Map<String, Object> evalCase, final String indexName) {
        return evalCase.get("own_index_template") instanceof final String own && !own.isBlank()
                ? own.replace("<INDEX>", indexName)
                : null;
    }

    /// The Lucene indexes of a question's or skill case's data (`lucene_index`: one, or a list of them).
    ///
    /// @param evalCase The case.
    /// @return Each index's spec, none if it has none.
    static List<Map<String, Object>> luceneIndexes(final Map<String, Object> evalCase) {
        final Object given = evalCase.get("lucene_index");
        return given instanceof final Map<?, ?> one
                ? List.of((Map<String, Object>) one)
                : maps(given);
    }

    /// The names of a question's Elastic Indexes holding documents: its `elastic_index` (one with records, or
    /// the proxy uploads where it gives none) and each of its `more_elastic_indexes` with records (one with only
    /// `fields` holds none), as [AbstractEvalTest#questionData] makes them.
    ///
    /// @param evalCase The case.
    /// @return Their names, in the case's order; none where it has no Elastic Index.
    static List<String> elasticIndexesHoldingDocuments(final Map<String, Object> evalCase) {
        final List<String> names = new ArrayList<>();
        if (evalCase.get("elastic_index") instanceof final Map<?, ?> spec) {
            final QuestionTable table = table((Map<String, Object>) spec);
            if (table == null || !table.records().isEmpty()) {
                names.add(String.valueOf(spec.get("name")));
            }
        }
        for (final Map<String, Object> spec : maps(evalCase.get("more_elastic_indexes"))) {
            final QuestionTable table = table(spec);
            if (table != null && !table.records().isEmpty()) {
                names.add(String.valueOf(spec.get("name")));
            }
        }
        return names;
    }

    /// @param value A list of strings in a case, or null.
    /// @return Its items as text, none for null.
    static List<String> strings(final Object value) {
        return value instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
    }

    /// The answer the user types in a form, once: the first of the answers still to type whose `form_contains` text
    /// the form's message or fields have (e.g. a set's event type), its `field` and the `answer` typed for it; that
    /// answer is then used up. A case's `user_types_once` gives them, e.g. an acceptance the user types in a set's
    /// form in place of choosing it.
    ///
    /// @param message   The form's message.
    /// @param schema    Its fields, as a JSON schema, or null.
    /// @param typesOnce The answers still to type, each a map of `form_contains`, `field` and `answer`; the one
    ///                  given is removed.
    /// @return The field and the answer typed in it, or empty if none is for this form.
    static Optional<Map.Entry<String, String>> typedOnce(final String message,
                                                         final Map<String, Object> schema,
                                                         final List<Map<String, Object>> typesOnce) {
        final String shown = message + "\n" + (schema == null
                ? ""
                : JsonUtil.writeValueAsString(schema, false));
        synchronized (typesOnce) {
            for (final Map<String, Object> typed : typesOnce) {
                if (shown.contains(String.valueOf(typed.get("form_contains")))) {
                    typesOnce.remove(typed);
                    return Optional.of(Map.entry(String.valueOf(typed.get("field")),
                            String.valueOf(typed.get("answer"))));
                }
            }
        }
        return Optional.empty();
    }

    /// @param value A list of maps in a case, or null.
    /// @return Its maps, none for null.
    static List<Map<String, Object>> maps(final Object value) {
        return value instanceof final List<?> list
                ? list.stream().filter(Map.class::isInstance).map(item -> (Map<String, Object>) item).toList()
                : List.of();
    }

    /// @param value A map in a case, or null.
    /// @return It, empty for null.
    static Map<String, Object> map(final Object value) {
        return value instanceof final Map<?, ?> given
                ? (Map<String, Object>) given
                : Map.of();
    }

    /// The case a case starts from (`setup: {from_case: 56}`): built with its reference solution and promoted before
    /// the case's own build starts, so the case finds that build's feed, data and documents in place.
    ///
    /// @param evalCase The case.
    /// @return The case it starts from, or null for a case that starts from an empty Stroom.
    static Map<String, Object> setup(final Map<String, Object> evalCase) {
        if (!(evalCase.get("setup") instanceof final Map<?, ?> setup) || setup.get("from_case") == null) {
            return null;
        }
        final String number = String.format("%02d", ((Number) setup.get("from_case")).intValue());
        return load(IDS.stream()
                .filter(id -> id.startsWith(number + "_"))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No evaluation case " + number + " to start "
                                                             + evalCase.get("id") + " from")));
    }

    /// A case's known tool limits (`tool_limits: {<limit>: <why>}`, each of [#TOOL_LIMITS]): a tool defect the case
    /// exposes that keeps the eval's own checks of its reference ([TestEvalCatalogues]) from running as they would,
    /// each with its root cause. Those checks record the case's refusal as known and go on to the next case; a limit
    /// listed that no longer shows fails, so the list is kept to what the tools still refuse.
    ///
    /// @param evalCase The case.
    /// @return Its limits, each with why; none if it lists none.
    /// @throws IllegalStateException For a limit not one of [#TOOL_LIMITS], or one with no reason.
    static Map<String, String> toolLimits(final Map<String, Object> evalCase) {
        final Map<String, String> limits = new LinkedHashMap<>();
        map(evalCase.get("tool_limits")).forEach((limit, why) -> {
            if (!TOOL_LIMITS.contains(limit)) {
                throw new IllegalStateException(evalCase.get("id") + ": tool limit '" + limit + "' is not one of "
                                                + TOOL_LIMITS);
            }
            if (!(why instanceof final String reason) || reason.isBlank()) {
                throw new IllegalStateException(evalCase.get("id") + ": tool limit '" + limit + "' says no reason");
            }
            limits.put(limit, reason.strip());
        });
        return limits;
    }

    /// A case's later data (`later_sample`): records that reach the feed after the case it starts from was built
    /// and promoted ([#setup]), stored in the feed as a stream received then, and processed by the case's own build
    /// alone, e.g. records of a shape the promoted build doesn't recognise.
    ///
    /// @param evalCase The case.
    /// @return Its later sample texts, none if it has none.
    static List<String> later(final Map<String, Object> evalCase) {
        return evalCase.get("later_sample") instanceof final String later && !later.isEmpty()
                ? List.of(later)
                : List.of();
    }

    /// The case's sample texts (`samples`, else its one `sample`), or for a case whose samples are files on the user's
    /// disk, what the user shows of each: its first lines; or for a case whose data is in the feed already
    /// (`streams`), its first stream's first parts: each part's receipt headers (but its Feed: the generator's
    /// name, which the stored stream doesn't keep, each case's feed being its own) and first lines; or for a case
    /// with none of these that starts from another ([#setup]), that case's.
    ///
    /// @param evalCase The case.
    /// @return Its samples.
    static List<String> samples(final Map<String, Object> evalCase) {
        if (evalCase.get("samples") instanceof final List<?> samples && !samples.isEmpty()) {
            return (List<String>) samples;
        }
        if (evalCase.get("sample") instanceof final String sample && !sample.isEmpty()) {
            return List.of(sample);
        }
        final List<String> shown = new ArrayList<>();
        for (final SampleFile file : files(evalCase)) {
            shown.add(String.join("\n", new String(file.data(), file.charset()).lines().limit(6).toList()) + "\n");
        }
        final List<List<StreamPart>> streams = streams(evalCase);
        if (shown.isEmpty() && !streams.isEmpty()) {
            final StringBuilder sb = new StringBuilder();
            for (final StreamPart part : streams.getFirst().subList(0, Math.min(SHOWN_PARTS,
                    streams.getFirst().size()))) {
                final Map<String, String> headers = new LinkedHashMap<>(part.meta());
                headers.remove(FEED_HEADER);
                sb.append("Part headers: ").append(headers).append('\n');
                part.text().lines().limit(SHOWN_PART_LINES).forEach(line -> sb.append(line).append('\n'));
            }
            shown.add(sb.toString());
        }
        final Map<String, Object> setup = setup(evalCase);
        if (shown.isEmpty() && setup != null) {
            return samples(setup);
        }
        return shown;
    }

    /// A case's sample files on the user's disk, as bytes: each `text` in its `encoding` (UTF-8 unless given), made
    /// by its generator ([EvalSamples]), or a slice of a test resource next to the e2e tests (`resource`, from line
    /// `from`, 0 unless given, `lines` lines, all unless given), e.g. one of the aggregated feeds' samples.
    ///
    /// @param evalCase The case.
    /// @return Its files, none if its samples are texts.
    static List<SampleFile> files(final Map<String, Object> evalCase) {
        final List<SampleFile> files = new ArrayList<>();
        for (final Map<String, Object> file : (List<Map<String, Object>>) evalCase.getOrDefault("files",
                List.of())) {
            final String name = (String) file.get("name");
            if (file.get("resource") instanceof final String resource) {
                final String text = slice(resource, ((Number) file.getOrDefault("from", 0)).intValue(),
                        file.get("lines") instanceof final Number lines
                                ? lines.intValue()
                                : Integer.MAX_VALUE);
                files.add(new SampleFile(name, text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
            } else if (file.get("generate") instanceof final Map<?, ?> spec) {
                final String text = EvalSamples.generate((Map<String, Object>) spec,
                        (String) load(SECRET_SERVER_KINDS).get("sample"));
                files.add(new SampleFile(name, text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
            } else {
                final Charset charset = file.get("encoding") instanceof final String encoding
                        ? Charset.forName(encoding)
                        : StandardCharsets.UTF_8;
                files.add(new SampleFile(name, ((String) file.get("text")).getBytes(charset), charset));
            }
        }
        return files;
    }

    /// A case's data already in the feed when the user asks (`streams`: a test resource next to the e2e tests, as
    /// `aggregated/windows-meta/windows-meta.json` lays it out: `streams`, each a list of parts, each part its
    /// receipt headers, `meta`, and its records, `lines`), as a proxy aggregates them: streams of several parts, each
    /// part with the headers it was received with. The cases' tests store them in the case's feed before the build
    /// starts, each part's `Feed` header set to the feed's name.
    ///
    /// @param evalCase The case.
    /// @return Its streams, each a list of parts; none if it has no `streams`.
    static List<List<StreamPart>> streams(final Map<String, Object> evalCase) {
        if (!(evalCase.get("streams") instanceof final Map<?, ?> spec)) {
            return List.of();
        }
        return streamsIn((String) spec.get("resource"));
    }

    /// A case's later streams (`later_streams: {resource: ..., after: ...}`): streams laid out as `streams` are, that
    /// reach the case's feed while its build is under way, not before it starts. The reference run stores them once
    /// its build reaches the point `after` names ([#LATER_POINTS]: `translation`, once the translation XSLT is saved
    /// and its Events checked, the default; `documentation`, once the translation is documented), each stream with its
    /// create time ([#createTimes]), and processes them as the case's own reference says (a flow case,
    /// [AbstractEvalTest]); otherwise they are only stored. An agent harness stores them when the agent first
    /// reaches that point (its first `build_translation_xslt` that saves, or `write_documentation`), so the agent
    /// finds them by reading on, as a user's new data arrives.
    ///
    /// @param evalCase The case.
    /// @return Its later streams, each a list of parts; none if it has none.
    static List<List<StreamPart>> laterStreams(final Map<String, Object> evalCase) {
        if (!(evalCase.get("later_streams") instanceof final Map<?, ?> spec)) {
            return List.of();
        }
        return streamsIn((String) spec.get("resource"));
    }

    /// @param evalCase The case.
    /// @return The point of its build at which its later streams arrive ([#laterStreams]): `translation` unless it
    /// says otherwise.
    static String laterStreamsAfter(final Map<String, Object> evalCase) {
        final Object after = map(evalCase.get("later_streams")).get("after");
        return after == null
                ? LATER_POINTS.getFirst()
                : String.valueOf(after);
    }

    /// The records a case's feed holds beyond the build's sample (`beyond_sample`): a stream of their own, stored in
    /// the feed once the sample is, never shown to the agent nor surveyed, catalogued or processed as the sample is;
    /// found only by searching the whole feed (catalogue_event_types' documented search).
    ///
    /// @param evalCase The case.
    /// @return Their text, or null for a case with none.
    static String beyondSample(final Map<String, Object> evalCase) {
        return evalCase.get("beyond_sample") instanceof final String text && !text.isBlank()
                ? text
                : null;
    }

    /// When each of a case's streams is created ([#streams], then [#laterStreams], in that order): from its first
    /// part's `ReceivedTime` receipt header, the time its generator planned for it, all moved by the same amount so
    /// that the newest stream, of either, falls just before `nowMs` (a second before), so their order and the
    /// spacing between them (which a survey's spread pick depends on) hold. A stream whose first part has no
    /// `ReceivedTime` (an older case's) gets null: created when stored, as before.
    ///
    /// @param streams The streams in the feed when the build starts.
    /// @param later   The streams that arrive during the build.
    /// @param nowMs   Now, in epoch milliseconds.
    /// @return Each stream's create time in epoch milliseconds, or null, the streams' first, then the later ones'.
    static List<Long> createTimes(final List<List<StreamPart>> streams,
                                  final List<List<StreamPart>> later,
                                  final long nowMs) {
        final List<List<StreamPart>> all = new ArrayList<>(streams);
        all.addAll(later);
        final List<Long> received = all.stream().map(EvalCases::receivedMs).toList();
        final long newest = received.stream().filter(Objects::nonNull).mapToLong(Long::longValue).max()
                .orElse(nowMs);
        final long shift = nowMs - NEWEST_BEFORE_NOW_MS - newest;
        final List<Long> times = new ArrayList<>();
        for (final Long ms : received) {
            times.add(ms == null
                    ? null
                    : ms + shift);
        }
        return times;
    }

    /// A case's follow-ups: what the user says later in the chat, once, each when the agent reaches its point
    /// (`follow_ups`: a list, each a message or `{after: <point>, say: <message>}`, the point one of
    /// [#FOLLOW_UP_POINTS]; or, as before, one `follow_up` message, said when the agent first says it is done). The
    /// reference run doesn't chat: it makes the calls its reference gives for them. An agent harness says each one
    /// as the user's next message the first time the agent reaches its point: `survey`, after its first survey_feed;
    /// `translation`, after its first translation XSLT saved; `later_streams`, once the case's later streams have
    /// arrived ([#laterStreams]); `index`, after its first indexing pipeline; `done`, when it first says it is done.
    ///
    /// @param evalCase The case.
    /// @return Its follow-ups, in order; none if it has none.
    /// @throws IllegalStateException For a follow-up with no message or an unknown point.
    static List<FollowUp> followUps(final Map<String, Object> evalCase) {
        final List<FollowUp> followUps = new ArrayList<>();
        if (evalCase.get("follow_up") instanceof final String said && !said.isBlank()) {
            followUps.add(new FollowUp(DONE, said.strip()));
        }
        if (evalCase.get("follow_ups") != null && !(evalCase.get("follow_ups") instanceof List<?>)) {
            throw new IllegalStateException(evalCase.get("id") + ": follow_ups is not a list");
        }
        for (final Object item : evalCase.get("follow_ups") instanceof final List<?> items
                ? items
                : List.of()) {
            final String after;
            final Object say;
            if (item instanceof final Map<?, ?> given) {
                after = given.get("after") == null
                        ? DONE
                        : String.valueOf(given.get("after"));
                say = given.get("say");
            } else {
                after = DONE;
                say = item;
            }
            if (!(say instanceof final String message) || message.isBlank()) {
                throw new IllegalStateException(evalCase.get("id") + ": a follow-up with no message: " + item);
            }
            if (!FOLLOW_UP_POINTS.contains(after)) {
                throw new IllegalStateException(evalCase.get("id") + ": a follow-up after '" + after
                                                + "', not one of " + FOLLOW_UP_POINTS);
            }
            followUps.add(new FollowUp(after, message.strip()));
        }
        return followUps;
    }

    // The streams laid out in a test resource next to the e2e tests: `streams`, each a list of parts, each part its
    // receipt headers, `meta`, and its records, `lines`.
    private static List<List<StreamPart>> streamsIn(final String resource) {
        final Map<String, Object> laidOut = JsonUtil.readValue(slice(resource, 0, Integer.MAX_VALUE), Map.class);
        final List<List<StreamPart>> streams = new ArrayList<>();
        for (final List<Map<String, Object>> parts : (List<List<Map<String, Object>>>) laidOut.get("streams")) {
            final List<StreamPart> stream = new ArrayList<>();
            for (final Map<String, Object> part : parts) {
                final Map<String, String> meta = new LinkedHashMap<>();
                ((Map<String, Object>) part.get("meta")).forEach((key, value) -> meta.put(key,
                        String.valueOf(value)));
                stream.add(new StreamPart(meta, String.join("\n", (List<String>) part.get("lines")) + "\n"));
            }
            streams.add(stream);
        }
        return streams;
    }

    /// The records of a question's data (`events` of its `lucene_index` or `elastic_index`, `csv` of a
    /// `data_connections` entry): a CSV test resource next to the e2e tests, its first line the column names, with
    /// no quoted values.
    ///
    /// @param resource The resource, e.g. `questions/staff-activity.csv`.
    /// @return Each record's values, by column, in the order of the columns.
    static List<Map<String, String>> records(final String resource) {
        final List<String> lines = slice(resource, 0, Integer.MAX_VALUE).lines()
                .filter(line -> !line.isBlank())
                .toList();
        final List<String> columns = List.of(lines.getFirst().split(",", -1));
        final List<Map<String, String>> records = new ArrayList<>();
        for (final String line : lines.subList(1, lines.size())) {
            final String[] values = line.split(",", -1);
            if (values.length != columns.size()) {
                throw new IllegalStateException(resource + ": " + values.length + " values where there are "
                                                + columns.size() + " columns: " + line);
            }
            final Map<String, String> record = new LinkedHashMap<>();
            for (int i = 0; i < values.length; i++) {
                record.put(columns.get(i), values[i]);
            }
            records.add(record);
        }
        return records;
    }

    /// The question's data that isn't the proxy uploads ([EvalProxyUploads]): a table of records the case gives
    /// (`events` of its `lucene_index` or `elastic_index`, `csv` of a `data_connections` entry), with each column's
    /// type (`fields`, or a data connection's `columns`): `text`, `long` or `date` (ISO 8601). Records too many to
    /// keep in a resource are made by a generator instead (`generate`, [EvalQuestionRecords#generate]). With `recent:
    /// true` the records are moved by whole days so that the latest falls on the day before today (UTC), their times
    /// of day kept, for a case whose questions run back from now (a skill's "the last 7 days").
    ///
    /// @param spec The `lucene_index`, `elastic_index` or `data_connections` entry.
    /// @return Its records, or null for an `elastic_index` of the proxy uploads, which has no `events`.
    static QuestionTable table(final Map<String, Object> spec) {
        final Object resource = spec.containsKey("events")
                ? spec.get("events")
                : spec.get("csv");
        final Object generate = spec.get("generate");
        if (resource == null && generate == null) {
            return null;
        }
        final Map<String, String> types = new LinkedHashMap<>();
        ((Map<String, Object>) spec.getOrDefault("fields", spec.getOrDefault("columns", Map.of())))
                .forEach((column, type) -> types.put(column, String.valueOf(type)));
        final List<Map<String, String>> read = resource != null
                ? records(String.valueOf(resource))
                : EvalQuestionRecords.generate((Map<String, Object>) generate);
        final List<Map<String, String>> records = Boolean.TRUE.equals(spec.get("recent"))
                ? recent(read, types, LocalDate.now(ZoneOffset.UTC).minusDays(1))
                : read;
        for (final String column : records.isEmpty()
                ? List.<String>of()
                : records.getFirst().keySet()) {
            final String type = types.get(column);
            if (type == null || !QUESTION_TYPES.contains(type)) {
                throw new IllegalStateException(Objects.requireNonNullElse(resource, generate) + ": column " + column
                                                + " has type " + type + ", not one of " + QUESTION_TYPES);
            }
        }
        return new QuestionTable(String.valueOf(spec.get("name")), types, records);
    }

    /// Records moved by whole days so that the latest of their dates (the `date` columns') falls on a day, each
    /// value's time of day kept.
    ///
    /// @param records The records.
    /// @param types   Each column's type.
    /// @param day     The day the latest is to fall on.
    /// @return The records, moved.
    static List<Map<String, String>> recent(final List<Map<String, String>> records,
                                            final Map<String, String> types,
                                            final LocalDate day) {
        final List<String> dates = types.entrySet().stream()
                .filter(entry -> "date".equals(entry.getValue()))
                .map(Map.Entry::getKey)
                .toList();
        final LocalDate latest = records.stream()
                .flatMap(record -> dates.stream().map(record::get))
                .filter(value -> value != null && !value.isEmpty())
                .map(value -> Instant.parse(value).atOffset(ZoneOffset.UTC).toLocalDate())
                .max(LocalDate::compareTo)
                .orElse(day);
        final long days = ChronoUnit.DAYS.between(latest, day);
        final List<Map<String, String>> moved = new ArrayList<>();
        for (final Map<String, String> record : records) {
            final Map<String, String> copy = new LinkedHashMap<>(record);
            for (final String column : dates) {
                final String value = copy.get(column);
                if (value != null && !value.isEmpty()) {
                    copy.put(column, DateTimeFormatter.ISO_INSTANT.format(Instant.parse(value)
                            .plus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.MILLIS)).replaceFirst(
                            "(T\\d{2}:\\d{2}:\\d{2})Z$", "$1.000Z"));
                }
            }
            moved.add(copy);
        }
        return moved;
    }

    // A stream's first part's ReceivedTime header in epoch milliseconds, or null where it has none.
    private static Long receivedMs(final List<StreamPart> stream) {
        if (stream.isEmpty() || stream.getFirst().meta().get(RECEIVED_TIME) == null) {
            return null;
        }
        return Instant.parse(stream.getFirst().meta().get(RECEIVED_TIME)).toEpochMilli();
    }

    // So many lines of a test resource next to the e2e tests, from a line, each ending in a new line.
    private static String slice(final String resource, final int from, final int lines) {
        try (final InputStream in = EvalCases.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("No test resource " + resource);
            }
            final String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return String.join("\n", text.lines().skip(from).limit(lines).toList()) + "\n";
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// A sample file on the user's disk.
    ///
    /// @param name    Its name.
    /// @param data    Its bytes.
    /// @param charset Its encoding.
    record SampleFile(String name, byte[] data, Charset charset) {

    }

    /// A question's table of records ([#table]).
    ///
    /// @param name    The data source's name: its index's or data connection's.
    /// @param types   Each column's type: `text`, `long` or `date`.
    /// @param records Each record's values, by column.
    record QuestionTable(String name, Map<String, String> types, List<Map<String, String>> records) {

        /// @return The first `date` column, the data source's time field; null if there is none.
        String timeField() {
            return types.entrySet().stream()
                    .filter(entry -> "date".equals(entry.getValue()))
                    .map(Map.Entry::getKey)
                    .findFirst()
                    .orElse(null);
        }
    }

    /// A case's follow-up ([#followUps]).
    ///
    /// @param after The point of the build after which the user says it.
    /// @param say   What the user says.
    record FollowUp(String after, String say) {

    }

    /// A part of a stream in the feed.
    ///
    /// @param meta The receipt headers it came with.
    /// @param text Its records.
    record StreamPart(Map<String, String> meta, String text) {

    }
}
