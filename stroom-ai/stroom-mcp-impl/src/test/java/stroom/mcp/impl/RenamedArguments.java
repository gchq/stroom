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
            Map.entry("timezone", "time_zone"));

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
            // Workspace and content, and the other chat tools.
            Map.entry("read_file", Set.of("lineCount", "startLine")),
            Map.entry("grep", Set.of("ignoreCase", "maxResults")),
            Map.entry("str_replace", Set.of("newText", "oldText")),
            Map.entry("table", Set.of("groupBy", "orderBy", "rightOn", "rightEnd", "rightStart", "rightColumn")),
            Map.entry("xpath", Set.of("asXml")),
            Map.entry("find_in_content", Set.of("includeIgnored", "matchCase")),
            Map.entry("folder_contents", Set.of("includeIgnored")),
            Map.entry("list_data_sources", Set.of("includeIgnored")),
            Map.entry("read_document", Set.of("contextLines")),
            Map.entry("memory", Set.of("newText", "oldText")),
            Map.entry("read_turn", Set.of("turnId")),
            Map.entry("search_history", Set.of("maxResults")),
            Map.entry("current_results", Set.of("withEventIds")),
            Map.entry("ask_user", Set.of("allowCustom")),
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
