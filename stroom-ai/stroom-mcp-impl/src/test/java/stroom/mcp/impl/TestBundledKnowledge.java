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

package stroom.mcp.impl;

import stroom.ai.impl.McpToolset;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/// The guides, the server instructions and every tool's description name only tools that exist: knowledge lives in
/// several places, and this keeps it from drifting apart from the tools, such as hints sending the agent to
/// find_documents, find_streams and describe_document, which Stroom doesn't have.
class TestBundledKnowledge {

    // A word that looks like a tool's name: snake_case, a known verb first.
    private static final Pattern TOOL_LIKE = Pattern.compile("\\b([a-z]+_[a-z_]+)\\b");
    // The first words of tool names Stroom no longer has, or never had, that hints might still use: with the first
    // word of every tool's name (toolNames), the words a tool-like word starts with.
    private static final Set<String> OTHER_VERBS = Set.of("find", "get", "list", "describe", "create", "update", "copy",
            "set", "build", "check", "validate", "step", "compare", "profile", "upload", "record", "start", "write",
            "promote", "reprocess", "wait", "summarise", "survey", "locate", "read", "run", "propose", "draft", "test",
            "processing", "onboard", "index", "evaluate", "fix", "generate", "classify");
    // Words that look like tool names (snake_case, a known verb first) but are not tools: arguments, result fields,
    // settings and the like.
    private static final Set<String> NOT_TOOLS = Set.of("data_splitter", "record_start", "record_end",
            "xml_fragments", "json_layout", "xpath_default_namespace", "time_format", "any_of", "in_dictionary",
            "data_name", "xml_namespace", "key_xpath", "pair_separator", "body_field", "strip_domain",
            "event_logging_path", "type_id", "event_detail", "stream_type", "stream_ids", "loader_pipeline",
            "replace_parser", "output_type", "source_pipeline_uuid", "draft_code", "pipeline_uuid", "index_uuid",
            "index_itself", "records_per_stream", "skip_stream_ids", "known_signatures", "expect_events", "filter_id",
            "events_stream_ids",
            // Data Splitter spec options: lines tied into records by a key, single-quoted values.
            "record_key", "key_field", "line_name", "lead_field", "single_quotes",
            // A reply's status.
            "index_exists",
            // An Elasticsearch privilege.
            "create_index",
            "source_confirmation_id", "confirmation_id", "approval_id", "field_mapping", "pipeline_link",
            "extra_fields", "index_name", "timestamp_field", "source_docs", "sample_size", "input_fields",
            "working_copy", "set_properties", "dev_tools", "set_properties_note", "xslt_input", "text_converter",
            "parser_properties", "variable_min_reads", "inline_map_max_keys", "snake_case", "manual_steps",
            "expected_paths", "raw_stream", "path_population", "sample_check", "fields_seen", "converter_type",
            "reference_data", "index_patterns", "event_types", "max_chars_per_stream", "max_parts_per_stream",
            "max_records", "ignore_warnings", "index_plan", "drop_when", "for_each", "mark_rules",
            "reuse_existing_docs", "accept_parser_mismatch", "build_status", "index_dropped",
            // Named in Stroom's own tools' descriptions: an argument, a state and kinds of dashboard change.
            "test_feed", "index_template", "set_expression", "set_setting", "set_vis_settings",
            // Columns of a table gantt_chart reads.
            "start_detail", "end_detail", "start_ref", "end_ref",
            // Chat tools' arguments: read_file's; the activity tools' (gantt_chart's start_event, activity_timeline's
            // read_events_xml, run_anyway on several).
            "start_line", "start_event", "read_events_xml", "run_anyway",
            // Words that start as a tool does (save_, review_, stream_, document_, search_, server_): arguments,
            // result keys, an id, an Elasticsearch field type and a naming example.
            "save_as", "review_id", "stream_id", "stream_coverage", "document_missing_fields", "search_as_you_type",
            "server_node");
    // Tool names Stroom doesn't have, though hints once named them: Stroom's built-in tools do their work.
    private static final List<String> MERGED = List.of("find_documents", "describe_document", "find_streams",
            "describe_stream", "read_stream", "find_events", "describe_pipeline", "survey_index");

    private final List<StroomTool> tools = new EveryTool().tools();

    @Test
    void theGuidesAndInstructionsNameToolsThatExist() {
        final Set<String> names = toolNames();
        final Map<String, String> texts = new TreeMap<>();
        final BundledKnowledge knowledge = new BundledKnowledge();
        for (final String guide : BundledKnowledge.GUIDES) {
            texts.put("guide " + guide, knowledge.guide(guide).orElseThrow());
        }
        texts.put("the server instructions", StroomMcpServer.INSTRUCTIONS);

        assertThat(unknownTools(texts, names)).isEmpty();
    }

    @Test
    void everyToolsDescriptionNamesToolsThatExist() {
        final Set<String> names = toolNames();
        final Map<String, String> texts = new TreeMap<>();
        for (final StroomTool tool : tools) {
            final ToolDefinition definition = tool.definition();
            texts.put(definition.name(), definition.description());
            if (definition.parameters() != null) {
                addSchema(texts, definition.name() + " parameters", definition.parameters());
            }
        }

        assertThat(unknownTools(texts, names)).isEmpty();
    }

    @Test
    void theBuildInstructionsKeepTheAgentWorkingWithoutAskingFirst() {
        // The design's "The plan lives in the tools": every write's result carries next, and done false until
        // promotion, and the instructions tell the agent to keep going; the user is asked in the server's forms, or
        // for what only they can give, not in the chat first. The chat is given the same text as an MCP client, so
        // the rules hold whichever runs the model.
        final String text = String.join(" ", BundledKnowledge.serverInstructions().split("\\s+"));
        assertThat(text)
                .contains("One tool call is never the whole job: every write tool's result carries `next`, the "
                          + "plan's next step, and `done: false` until promotion")
                .contains("Keep going until `next` says promote.")
                .contains("end your turn only for the user (a form, a paste, `user_actions`, promotion)")
                .contains("propose it by calling the tool, not by asking in the chat first")
                .contains("Ask only what you can't decide from the result, the standing instructions or what the "
                          + "user has said, and not what a form from this server will ask; then carry on with "
                          + "their answers.");
        assertThat(new BundledKnowledge().buildInstructions()).contains(BundledKnowledge.serverInstructions());
    }

    @Test
    void joinsAndOrderedQuestionsArePointedToTheJoinsGuide() {
        // A small model may answer "a USB device connected, then a file copied to it within 10 minutes" by joining
        // esql_query results by hand, and wrongly, or join two queries' rows by reading them. The instructions point
        // to the guide in one line, and the guide holds the facts (facts, not steps, and no bloat).
        final String text = String.join(" ", BundledKnowledge.serverInstructions().split("\\s+"));

        assertThat(text).contains("Combining data from two places, \"X, then Y, within N\", or a user's activity "
                                  + "over time: stroom://guide/joins (StroomQL joins, sequence_query, "
                                  + "activity_timeline); let Stroom match over all the rows, never by reading them.")
                .doesNotContain("a StroomQL join in run_stroomql");
        assertThat(new BundledKnowledge().guide("joins").orElseThrow())
                .startsWith("# Joins")
                .contains("Let Stroom match and count over all the rows; pairing rows by reading them only sees "
                          + "the rows you were given.")
                .contains("semi join", "anti join", "where exists", "within 5m after", "sequence_query",
                        "1,000,000 rows", "1,000 keys");
    }

    @Test
    void theJoinsGuideSaysActivityTimelineAsksForItsOwnSourcesAndFindsItsPeriod() {
        // Otherwise the agent calls list_data_sources and asks the user for sources and a guessed period ("Last 7
        // days / Last 30 days") before activity_timeline, whose own form asks for the sources.
        final String guide = String.join(" ", new BundledKnowledge().guide("joins").orElseThrow().split("\\s+"));

        assertThat(guide).contains("activity_timeline asks for its sources itself (in a chat's form, the attached "
                                   + "table or dashboard first) and finds the period from the data (none given: "
                                   + "the last 7 days, else the 7 days to the person's latest events), so there is "
                                   + "no need to list data sources or ask for sources or a period first.");
    }

    @Test
    void theJoinsGuideSaysAPeriodRoleMayNameTheFieldsItIsPairedBy() {
        // Otherwise a model gives on-site periods no site key, as nothing it reads says a period role takes one.
        // The fact is in the guide, not activity_timeline's description.
        final String guide = String.join(" ", new BundledKnowledge().guide("joins").orElseThrow().split("\\s+"));

        assertThat(guide).contains("A period role (`period_start <kind>`, `period_end <kind>`, in `type_roles` or a "
                                   + "skill's Event chains) may end `by <field>, <field>`: its starts and ends are "
                                   + "paired by those fields' values")
                .contains("`\"period_start on_site by Site, Zone\"`");
    }

    @Test
    void theEventLoggingGuideSaysACloudServicesEventNamesTheServiceAsItsDevice() {
        // Cloud-only records have no device, yet the schema requires EventSource/Device, and the collector's host is
        // not the event's device. One fact line, no steps.
        final String guide = String.join(" ", new BundledKnowledge().guide("event-logging").orElseThrow()
                .split("\\s+"));

        assertThat(guide).contains("`EventSource/Device` is required by the schema")
                .contains("cloud service")
                .contains("never the host of the collector");
    }

    @Test
    void theEventLoggingGuideTellsImportAndExportApartFromCopy() {
        // An upload or a download moves a file into or out of the system: Import or Export, not Copy, which
        // duplicates within it. One fact line, no steps.
        final String guide = String.join(" ", new BundledKnowledge().guide("event-logging").orElseThrow()
                .split("\\s+"));

        assertThat(guide).contains("`Import` and `Export` are a file moved into or out of the system (an upload, a "
                                   + "download)")
                .contains("`Copy` is duplicating something within it");
    }

    @Test
    void theInstructionsSayAManualInStroomGoesInByItsUuid() {
        // Over /mcp an agent read a long manual itself and kept condensed notes, or asked the user to attach it,
        // so Stroom never held it whole and its sections were never read.
        final String sent = String.join(" ", new BundledKnowledge().buildInstructions().orElseThrow()
                .split("\\s+"));

        assertThat(sent).contains("Vendor documentation already in Stroom (a Documentation doc), however long: "
                                  + "record_source_notes documents=[{uuid}].")
                .contains("never read or condense it yourself, nor ask the user to attach or paste it.")
                .contains("Only short text the user has to hand goes as text, in numbered parts if long.");
    }

    @Test
    void theInstructionsFitWhatStroomAiGivesAServer() {
        // Instructions past the 20,000 characters Stroom AI gives one server's instructions are cut without a
        // word, and its agent never sees the last rules. Stroom's own must fit whole; trim or move detail to a guide
        // rather than raising the cap.
        final String sent = new BundledKnowledge().buildInstructions().orElseThrow();

        assertThat(sent.strip().length())
                .as("the server instructions' length (Stroom AI cuts them at %s characters)",
                        McpToolset.MAX_SERVER_INSTRUCTIONS_CHARS)
                .isLessThanOrEqualTo(McpToolset.MAX_SERVER_INSTRUCTIONS_CHARS);
    }

    @Test
    void noMergedToolIsATool() {
        // Each is now a built-in tool's part: find_documents is folder_contents name= (find_in_content for
        // content), describe_document is read_document (with document_links and document_documentation),
        // find_streams and describe_stream are stream_meta, read_stream is fetch_events streamId=, and find_events
        // is search_events index=.
        assertThat(toolNames()).doesNotContainAnyElementsOf(MERGED)
                .contains("folder_contents", "find_in_content", "read_document", "stream_meta", "fetch_events",
                        "search_events", "get_instructions", "write_documentation", "start_build");
    }

    @Test
    void noToolTakesOrMentionsAnIdThatApprovesACall() {
        // The model must never be handed an id it could pass back to approve its own call: the user agrees in a
        // form, and a client without forms is refused.
        final Set<String> idArguments = Set.of("confirmation_id", "approval_id", "source_confirmation_id",
                "template_confirmation_id");
        for (final StroomTool tool : tools) {
            final ToolDefinition definition = tool.definition();
            if (definition.parameters() != null) {
                assertThat(definition.parameters().properties().keySet()).as(definition.name())
                        .doesNotContainAnyElementsOf(idArguments);
            }
            assertThat(definition.description()).as(definition.name())
                    .doesNotContain("confirmation_id", "approval_id", "approve_call");
        }
        assertThat(toolNames()).doesNotContain("approve_call");
        assertThat(StroomMcpServer.INSTRUCTIONS).doesNotContain("approve_call", "needs_confirmation",
                "needs_approval", "pass the id back");
    }

    private Set<String> toolNames() {
        return tools.stream()
                .map(tool -> tool.definition().name())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    // Each text's tool-like words that are no tool's name, by where the text is.
    private static Map<String, Set<String>> unknownTools(final Map<String, String> texts, final Set<String> names) {
        final Set<String> verbs = new TreeSet<>(OTHER_VERBS);
        names.stream()
                .filter(name -> name.contains("_"))
                .forEach(name -> verbs.add(name.substring(0, name.indexOf('_'))));
        final Map<String, Set<String>> unknown = new TreeMap<>();
        texts.forEach((where, text) -> {
            final Set<String> words = toolLike(text, verbs);
            words.removeAll(names);
            if (!words.isEmpty()) {
                unknown.put(where, words);
            }
        });
        return unknown;
    }

    private static Set<String> toolLike(final String text, final Set<String> verbs) {
        final Set<String> words = new TreeSet<>();
        final Matcher matcher = TOOL_LIKE.matcher(text == null
                ? ""
                : text);
        while (matcher.find()) {
            final String word = matcher.group(1);
            if (verbs.contains(word.substring(0, word.indexOf('_'))) && !NOT_TOOLS.contains(word)) {
                words.add(word);
            }
        }
        return words;
    }

    // Every description in a parameter schema, by where it is.
    private static void addSchema(final Map<String, String> texts, final String where, final ToolSchema schema) {
        if (schema.description() != null) {
            texts.put(where, schema.description());
        }
        if (schema instanceof final ObjectSchema object) {
            object.properties().forEach((name, property) -> addSchema(texts, where + "." + name, property));
        } else if (schema instanceof final ArraySchema array && array.items() != null) {
            addSchema(texts, where + "[]", array.items());
        }
    }
}
