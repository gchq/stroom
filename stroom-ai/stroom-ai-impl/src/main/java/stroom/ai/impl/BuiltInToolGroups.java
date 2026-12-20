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

import stroom.ai.impl.tools.ToolName;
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
    static final Set<String> ALWAYS_OFFERED = Set.of(ToolName.ASK_USER.id(), ToolName.CHECK_INSTRUCTIONS.id(),
            ToolName.CURRENT_RESULTS.id(), ToolName.DELETE_FILE.id(), ToolName.DESCRIBE_DATA_SOURCE.id(),
            ToolName.DESCRIBE_FEED.id(), ToolName.DOCUMENT_DOCUMENTATION.id(), ToolName.DOCUMENT_INFO.id(),
            ToolName.DOCUMENT_LINKS.id(), ToolName.ESQL_QUERY.id(), ToolName.FETCH_EVENTS.id(),
            ToolName.FIND_IN_CONTENT.id(), ToolName.FIND_REFERENCE_DATA.id(), ToolName.FOLDER_CONTENTS.id(),
            ToolName.GET_CURRENT_DATE.id(), ToolName.GET_CURRENT_DATETIME.id(), ToolName.GET_CURRENT_TIME.id(),
            ToolName.GET_INSTRUCTIONS.id(), ToolName.GET_UTC_TIME_OFFSET.id(), ToolName.GREP.id(), ToolName.JQ.id(),
            ToolName.LIST_DATA_SOURCES.id(), ToolName.LS.id(), ToolName.MEMORY.id(), ToolName.OFFER_DOWNLOADS.id(),
            ToolName.PIPELINE.id(), ToolName.PROPOSE_CODE_CHANGE.id(), ToolName.PROPOSE_DICTIONARY.id(),
            ToolName.PROPOSE_DOCUMENTATION_CHANGE.id(), ToolName.PROPOSE_INSTRUCTIONS.id(), ToolName.PROPOSE_QUERY.id(),
            ToolName.PROPOSE_QUERY_CHANGE.id(), ToolName.READ_DOCUMENT.id(), ToolName.READ_FILE.id(),
            ToolName.READ_TURN.id(), ToolName.RUN_STROOMQL.id(), ToolName.SEARCH_EVENTS.id(),
            ToolName.SEARCH_HISTORY.id(), ToolName.STR_REPLACE.id(), ToolName.STREAM_META.id(),
            ToolName.SUMMARISE_COLUMN.id(), ToolName.TABLE.id(), ToolName.TASK_LIST.id(),
            ToolName.VALIDATE_STROOMQL.id(), ToolName.WC.id(), ToolName.WRITE_FILE.id(), ToolName.XPATH.id(),
            ToolName.XSLT_LOOKUPS.id());

    /// What each group is for, as the tool that turns it on says, in the order the groups are offered.
    static final Map<String, String> PURPOSES = purposes();

    private static final Map<String, String> GROUP_BY_TOOL = groupByTool(Map.of(
            BUILD, List.of(
                    ToolName.START_ONBOARDING.id(),
                    ToolName.START_BUILD.id(),
                    ToolName.BUILD_STATUS.id(),
                    ToolName.FIND_PIPELINE_TEMPLATES.id(),
                    ToolName.DESCRIBE_TEMPLATE.id(),
                    ToolName.CREATE_FEED.id(),
                    ToolName.UPLOAD_SAMPLE.id(),
                    ToolName.PROFILE_SAMPLE.id(),
                    ToolName.SURVEY_FEED.id(),
                    ToolName.SUMMARISE_STREAMS.id(),
                    ToolName.RECORD_SOURCE_NOTES.id(),
                    ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                    ToolName.DRAFT_CEF_MAPPING.id(),
                    ToolName.BUILD_TRANSLATION_XSLT.id(),
                    ToolName.BUILD_REFERENCE_XSLT.id(),
                    ToolName.PROPOSE_CONTEXT_LOOKUP.id(),
                    ToolName.REBUILD_MAPPING.id(),
                    ToolName.SAVE_XSLT.id(),
                    ToolName.CHECK_XSLT.id(),
                    ToolName.CHECK_EVENTS.id(),
                    ToolName.BUILD_DATA_SPLITTER.id(),
                    ToolName.MEASURE_RECORDS.id(),
                    ToolName.SAVE_TEXT_CONVERTER.id(),
                    ToolName.SAVE_DICTIONARY.id(),
                    ToolName.CREATE_PIPELINE.id(),
                    ToolName.UPDATE_PIPELINE.id(),
                    ToolName.COPY_PIPELINE.id(),
                    ToolName.PROMOTE_BUILD.id(),
                    ToolName.REVIEW_COVERAGE.id(),
                    ToolName.WRITE_DOCUMENTATION.id(),
                    ToolName.SET_SHAPE_HANDLING.id(),
                    ToolName.RECORD_SOURCE_TYPES.id(),
                    ToolName.INSTRUCTION_EVIDENCE.id(),
                    ToolName.CATALOGUE_EVENT_TYPES.id(),
                    ToolName.COMPARE_FEEDS.id()),
            PROCESSING, List.of(
                    ToolName.STEP_SAMPLE.id(),
                    ToolName.STEP_RECORDS.id(),
                    ToolName.STEP_PIPELINE.id(),
                    ToolName.LOCATE_EVENT.id(),
                    ToolName.COMPARE_OUTPUTS.id(),
                    ToolName.SUMMARISE_FIX.id(),
                    ToolName.EVALUATE_PIPELINE.id(),
                    ToolName.CREATE_PROCESSOR_FILTER.id(),
                    ToolName.SET_PROCESSOR_FILTER_ENABLED.id(),
                    ToolName.REPROCESS_STREAMS.id(),
                    ToolName.WAIT_FOR_PROCESSING.id(),
                    ToolName.PROCESSING_STATUS.id(),
                    ToolName.PROCESSOR_TASKS.id(),
                    ToolName.EXPLAIN_PROCESSING.id(),
                    ToolName.EXPLAIN_RETENTION.id()),
            INDEXING, List.of(
                    ToolName.DRAFT_INDEX_MAPPING.id(),
                    ToolName.VERIFY_INDEX.id(),
                    ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                    ToolName.CHECK_INDEX_TEMPLATE.id(),
                    ToolName.CREATE_INDEXING_PIPELINE.id(),
                    ToolName.CREATE_INDEX_DOC.id(),
                    ToolName.RENAME_INDEX.id(),
                    ToolName.GET_FIELD_CONVENTIONS.id(),
                    ToolName.FIND_ELASTIC_CLUSTERS.id(),
                    ToolName.ELASTIC_INDEX_TEMPLATES.id()),
            DASHBOARDS, List.of(
                    ToolName.GANTT_CHART.id(),
                    ToolName.PROPOSE_DASHBOARD.id(),
                    ToolName.PROPOSE_DASHBOARD_CHANGE.id(),
                    ToolName.PROPOSE_VISUALISATION.id(),
                    ToolName.LIST_VISUALISATIONS.id(),
                    ToolName.PREVIEW_EXTRACTION.id(),
                    ToolName.PROPOSE_EXTRACTION_PIPELINE.id()),
            ADMINISTRATION, List.of(
                    ToolName.CONFIG_PROPERTIES.id(),
                    ToolName.SERVER_TASKS.id(),
                    ToolName.VOLUMES.id()),
            // Its definition is large and most chats never hunt sequences. Offered only to a user who can use a
            // data source (StroomTool#isUsable), so a group with none of its tools offered isn't either.
            SEQUENCES, List.of(
                    ToolName.SEQUENCE_QUERY.id()),
            // Asked for when a user's (or entity's) activity over time is: its definition is large, and most chats
            // never build a timeline. Offered only to a user who can use an Elastic Index (StroomTool#isUsable).
            TIMELINES, List.of(
                    ToolName.ACTIVITY_TIMELINE.id(),
                    ToolName.COMPARE_ACTIVITY.id(),
                    ToolName.PROPOSE_TIMELINE_DASHBOARD.id()),
            // Cases: read, found, and evidence added under the user's approval. Offered only to a user who can use
            // annotations (StroomTool#isUsable).
            ANNOTATIONS, List.of(
                    ToolName.READ_ANNOTATION.id(),
                    ToolName.PROPOSE_ANNOTATION.id()),
            // Asked for by name, or turned on when a skill fits: the list of skills is in the prompt already.
            SKILLS, List.of(
                    ToolName.FIND_SKILLS.id(),
                    ToolName.CHECK_SKILL.id(),
                    ToolName.PROPOSE_SKILL.id(),
                    ToolName.RUN_SKILL.id())));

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
