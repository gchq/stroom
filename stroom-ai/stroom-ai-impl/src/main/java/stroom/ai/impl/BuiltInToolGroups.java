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

package stroom.ai.impl;

import stroom.ai.impl.tools.skills.SkillInvocations;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The groups the built-in tools that only some questions need are offered in (see [ToolGroups]): the model is
/// given a tool to turn each group on, rather than every tool's definition with every request. E.g. 103
/// built-in tools' definitions took about 51k tokens of a 131k context window before the question, so a long
/// question had its steps shortened at every step.
///
/// A tool in no group (the core, search and file tools, and the small proposals a tab's guidance relies on) is
/// always offered. Every tool is put in a group or named in [#ALWAYS_OFFERED] here: TestBuiltInToolGroups fails for a
/// tool in neither, so a tool added later isn't always offered by default.
public final class BuiltInToolGroups {

    static final String BUILD = "build";
    static final String PROCESSING = "processing";
    static final String INDEXING = "indexing";
    static final String DASHBOARDS = "dashboards";
    static final String ADMINISTRATION = "administration";
    static final String SEQUENCES = "sequences";
    static final String SKILLS = "skills";
    static final String TIMELINES = "timelines";
    static final String ANNOTATIONS = "annotations";

    /// The tools in no group, offered with every request: the core, search, file and memory tools, and the small
    /// proposals a tab's guidance relies on.
    static final Set<String> ALWAYS_OFFERED = Set.of(
            "ask_user", "check_instructions", "current_results", "delete_file", "describe_data_source",
            "describe_feed", "document_documentation", "document_info", "document_links", "esql_query",
            "fetch_events", "find_in_content", "find_reference_data", "folder_contents", "get_current_date",
            "get_current_datetime", "get_current_time", "get_instructions", "get_utc_time_offset", "grep", "jq",
            "list_data_sources", "ls", "memory", "offer_downloads", "pipeline", "propose_code_change",
            "propose_dictionary", "propose_documentation_change", "propose_instructions", "propose_query",
            "propose_query_change", "read_document", "read_file", "read_turn", "run_stroomql", "search_events",
            "search_history", "str_replace", "stream_meta", "summarise_column", "table", "task_list",
            "validate_stroomql", "wc", "write_file", "xpath", "xslt_lookups");

    /// What each group is for, as the tool that turns it on says, in the order the groups are offered.
    static final Map<String, String> PURPOSES = purposes();

    private static final Map<String, String> GROUP_BY_TOOL = groupByTool(Map.of(
            BUILD, List.of(
                    "start_onboarding",
                    "start_build",
                    "build_status",
                    "find_pipeline_templates",
                    "describe_template",
                    "create_feed",
                    "upload_sample",
                    "profile_sample",
                    "survey_feed",
                    "summarise_streams",
                    "record_source_notes",
                    "draft_translation_mapping",
                    "draft_cef_mapping",
                    "build_translation_xslt",
                    "build_reference_xslt",
                    "propose_context_lookup",
                    "rebuild_mapping",
                    "save_xslt",
                    "check_xslt",
                    "check_events",
                    "build_data_splitter",
                    "measure_records",
                    "save_text_converter",
                    "save_dictionary",
                    "create_pipeline",
                    "update_pipeline",
                    "copy_pipeline",
                    "promote_build",
                    "review_coverage",
                    "write_documentation",
                    "set_shape_handling",
                    "record_source_types",
                    "instruction_evidence",
                    "catalogue_event_types",
                    "compare_feeds"),
            PROCESSING, List.of(
                    "step_sample",
                    "step_records",
                    "step_pipeline",
                    "locate_event",
                    "compare_outputs",
                    "summarise_fix",
                    "evaluate_pipeline",
                    "create_processor_filter",
                    "set_processor_filter_enabled",
                    "reprocess_streams",
                    "wait_for_processing",
                    "processing_status",
                    "processor_tasks",
                    "explain_processing",
                    "explain_retention"),
            INDEXING, List.of(
                    "draft_index_mapping",
                    "verify_index",
                    "propose_index_template",
                    "check_index_template",
                    "create_indexing_pipeline",
                    "create_index_doc",
                    "rename_index",
                    "get_field_conventions",
                    "find_elastic_clusters",
                    "elastic_index_templates"),
            DASHBOARDS, List.of(
                    "gantt_chart",
                    "propose_dashboard",
                    "propose_dashboard_change",
                    "propose_visualisation",
                    "list_visualisations",
                    "preview_extraction",
                    "propose_extraction_pipeline"),
            ADMINISTRATION, List.of(
                    "config_properties",
                    "server_tasks",
                    "volumes"),
            // Its definition is large and most chats never hunt sequences. Offered only to a user who can use a
            // data source (StroomTool#isUsable), so a group with none of its tools offered isn't either.
            SEQUENCES, List.of(
                    "sequence_query"),
            // Asked for when a user's (or entity's) activity over time is: its definition is large, and most chats
            // never build a timeline. Offered only to a user who can use an Elastic Index (StroomTool#isUsable).
            TIMELINES, List.of(
                    "activity_timeline",
                    "compare_activity",
                    "propose_timeline_dashboard"),
            // Cases: read, found, and evidence added under the user's approval. Offered only to a user who can use
            // annotations (StroomTool#isUsable).
            ANNOTATIONS, List.of(
                    "read_annotation",
                    "propose_annotation"),
            // Asked for by name, or turned on when a skill fits: the list of skills is in the prompt already.
            SKILLS, List.of(
                    "find_skills",
                    "check_skill",
                    "propose_skill",
                    "run_skill")));

    private BuiltInToolGroups() {
        // Static only.
    }

    /// @param toolName A built-in tool's name.
    /// @return The group it is offered in, or empty if it is always offered.
    public static Optional<String> groupOf(final String toolName) {
        return Optional.ofNullable(GROUP_BY_TOOL.get(toolName));
    }

    /// @return The names of the tools in a group, for a test to check that each is a tool.
    public static Set<String> groupedTools() {
        return GROUP_BY_TOOL.keySet();
    }

    /// @return The names of the tools offered with every request, in no group, for a test to check that every tool
    /// is grouped or named here.
    public static Set<String> alwaysOffered() {
        return ALWAYS_OFFERED;
    }

    /// @return The names of the groups, in the order they are offered.
    public static Set<String> groupNames() {
        return PURPOSES.keySet();
    }

    /// @param systemPrompt The system prompt a question is asked with, or null.
    /// @return The groups its guidance needs from the start: a dashboard tab's guidance is about the dashboard
    /// tools, so the model isn't made to turn them on before it can follow it.
    static Set<String> neededBy(final String systemPrompt) {
        return neededBy(systemPrompt, null);
    }

    /// @param systemPrompt The system prompt a question is asked with, or null.
    /// @param question     The question, as the model is given it, or null.
    /// @return The groups its guidance needs from the start, and those a skill run by name needs (its tools read
    /// the skill).
    static Set<String> neededBy(final String systemPrompt, final String question) {
        final Set<String> needed = new LinkedHashSet<>();
        if (systemPrompt != null && systemPrompt.contains(ContextAssembler.DASHBOARD_GUIDANCE)) {
            needed.add(DASHBOARDS);
        }
        if (question != null && question.startsWith(SkillInvocations.EXPANDED_PREFIX)) {
            needed.add(SKILLS);
        }
        return Set.copyOf(needed);
    }

    private static Map<String, String> purposes() {
        final Map<String, String> purposes = new LinkedHashMap<>();
        purposes.put(BUILD, "onboard a feed, or build or change a translation pipeline: samples, source notes, "
                            + "mappings, XSLT, text converters, dictionaries, pipelines, documentation, "
                            + "promoting a build, and suggesting standing instructions (AGENTS docs) from the "
                            + "user's chats");
        purposes.put(PROCESSING, "step pipelines and records, create or change processor filters, reprocess "
                                 + "streams, see processor tasks, find out why processing isn't happening, and "
                                 + "why data is, or will be, deleted");
        purposes.put(INDEXING, "plan, make and check search indexes (Lucene or Elasticsearch), their index "
                               + "templates and their indexing pipelines");
        purposes.put(DASHBOARDS, "draw a timeline in the chat, or make or change dashboards, their charts and "
                                 + "visualisations, and the search extractions their tables use");
        purposes.put(ADMINISTRATION, "read Stroom's configuration properties, the tasks running on its nodes, "
                                     + "and its data and index volumes");
        purposes.put(SEQUENCES, "hunt for ordered sequences of events in any data source (X, then Y, by the "
                                       + "same user or host, within N; on Elastic Indexes also N in a row, and X "
                                       + "and then not Y)");
        purposes.put(TIMELINES, "build a user's (or entity's) activity timeline from several sources: sessions "
                                + "of active use of each application, the actions in each, missing events "
                                + "flagged, and what they were working on; or compare a person's activity "
                                + "with their own baseline and peers");
        purposes.put(ANNOTATIONS, "read and find cases (Stroom annotations), and add evidence to one, new or "
                                  + "existing: a table's rows, their events linked, comments and changes, under "
                                  + "the user's approval");
        purposes.put(SKILLS, "find, check, save and run skills: saved, parameterised procedures (a hunt, a "
                             + "timeline) to read whole and follow, to run for each person in a list, or to write "
                             + "from a chat or a template");
        return Collections.unmodifiableMap(purposes);
    }

    private static Map<String, String> groupByTool(final Map<String, List<String>> toolsByGroup) {
        final Map<String, String> groupByTool = new LinkedHashMap<>();
        toolsByGroup.forEach((group, tools) -> tools.forEach(tool -> {
            if (groupByTool.put(tool, group) != null) {
                throw new IllegalStateException("Tool '" + tool + "' is in more than one group");
            }
        }));
        return Map.copyOf(groupByTool);
    }
}
