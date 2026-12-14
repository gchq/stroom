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

import java.util.Map;
import java.util.Set;

/// The tool argument names normalised to snake_case (#5848, decided by the user 2026-12-14), and those not yet
/// renamed, in one place for [TestToolArgumentNames]. Nothing is in production, so an old name is not read
/// anywhere: `ToolCallGuard` reads a near-miss (`streamId` as `stream_id`) with a note, but nothing else.
final class RenamedArguments {

    /// Each old argument name renamed so far, to its new name. An old name may have been taken by several tools; a
    /// name another tool still takes, with another meaning (`from` on propose_skill, `until` on sequence_query) or
    /// in a family not yet renamed ([#NOT_YET_RENAMED]), is checked only where it can't mean that tool's argument
    /// ([TestToolArgumentNames]).
    static final Map<String, String> OLD_TO_NEW = Map.ofEntries(
            // Event tools: fetch_events, search_events, stream_meta and esql_query.
            Map.entry("childType", "child_type"),
            Map.entry("firstRecord", "first_record"),
            Map.entry("maxChars", "max_chars"),
            Map.entry("recordCount", "record_count"),
            Map.entry("streamId", "stream_id"),
            Map.entry("allStreams", "all_streams"),
            Map.entry("ignoreCase", "ignore_case"),
            Map.entry("parentId", "parent_id"),
            Map.entry("groupBy", "group_by"),
            // A time range is time_from and time_to on every tool (decided by the user, 2026-12-14): search_events'
            // and esql_query's timeFrom/timeTo, stream_meta's and survey_feed's from/to, processor_tasks'
            // since/until.
            Map.entry("timeFrom", "time_from"),
            Map.entry("timeTo", "time_to"),
            Map.entry("from", "time_from"),
            Map.entry("to", "time_to"),
            Map.entry("since", "time_from"),
            Map.entry("until", "time_to"),
            // A time zone is time_zone on every tool: the chat tools' timeZone and draft_translation_mapping's
            // timezone.
            Map.entry("timeZone", "time_zone"),
            Map.entry("timezone", "time_zone"),
            // Workspace and content, and the other chat tools. A count cap is limit on every tool (grep's and
            // search_history's maxResults); a case flag is ignore_case (find_in_content's matchCase, the opposite
            // sense, with its default flipped so a call leaving it out behaves as before).
            Map.entry("lineCount", "line_count"),
            Map.entry("startLine", "start_line"),
            Map.entry("maxResults", "limit"),
            Map.entry("matchCase", "ignore_case"),
            Map.entry("oldText", "old_text"),
            Map.entry("newText", "new_text"),
            Map.entry("orderBy", "order_by"),
            Map.entry("rightOn", "right_on"),
            Map.entry("rightStart", "right_start"),
            Map.entry("rightEnd", "right_end"),
            Map.entry("rightColumn", "right_column"),
            Map.entry("asXml", "as_xml"),
            Map.entry("includeIgnored", "include_ignored"),
            Map.entry("contextLines", "context_lines"),
            Map.entry("turnId", "turn_id"),
            Map.entry("withEventIds", "with_event_ids"),
            Map.entry("allowCustom", "allow_custom"),
            // list_resources and get_resource, the chat's tools for an MCP server's resources (McpToolset).
            Map.entry("mcpServer", "mcp_server"));

    /// propose_visualisation's `style` keys and `columns` roles are the visualisation's own setting ids and role
    /// names, read by the vis scripts and saved in dashboards, so they stay as they are (decided by the user
    /// 2026-12-14). By the path of the name within the tool's arguments.
    static final Set<String> VIS_ID_PATHS = Set.of(
            "propose_visualisation:style.*",
            "propose_visualisation:columns.sourceGroup",
            "propose_visualisation:columns.targetGroup");

    /// TEMPORARY: the non-snake_case argument names of the tool families not yet renamed, by tool. Each later lane
    /// of the rename removes its family's names, until this is empty.
    static final Map<String, Set<String>> NOT_YET_RENAMED = Map.ofEntries(
            // propose_*.
            Map.entry("propose_annotation", Set.of("addTags", "editComments", "removeTags")),
            Map.entry("propose_code_change", Set.of("allowErrors", "newText", "oldText")),
            Map.entry("propose_documentation_change", Set.of("newText", "oldText")),
            Map.entry("propose_instructions", Set.of("newText", "oldText")),
            Map.entry("propose_visualisation", Set.of("addNew", "componentName", "newTable", "tableChanges")),
            // Activity analysis and skills.
            Map.entry("activity_timeline", Set.of("accountLinks", "eventsXml", "idleCap", "includeTargets",
                    "keepFields", "logonForms", "logonIds", "personField", "runAnyway", "targetPersonField",
                    "targetUserField", "timeFrom", "timeTo", "userField", "actionField", "elementField",
                    "eventTypeField", "spanBy", "typeRoles", "caseInsensitive")),
            Map.entry("compare_activity", Set.of("accessField", "baselineFrom", "baselineTo", "breadthFields",
                    "categoryCorrections", "categoryField", "categoryList", "countryField", "includeTargets",
                    "leaveOutAccounts", "logonForms", "logonIds", "peerElement", "peerField", "personField",
                    "runAnyway", "screenAccounts", "sumFields", "targetPersonField", "targetUserField", "typeRoles",
                    "userField", "windowFrom", "windowTo")),
            Map.entry("sequence_query", Set.of("logonForms", "logonIds", "personField", "runAnyway", "timeFrom",
                    "timeTo", "userField", "keysOnly", "caseInsensitive")),
            Map.entry("gantt_chart", Set.of("endEvent", "mergeSeconds", "minSeconds", "startEvent")),
            Map.entry("run_skill", Set.of("personParameter", "runAnyway")));

    private RenamedArguments() {
        // Constants only.
    }
}
