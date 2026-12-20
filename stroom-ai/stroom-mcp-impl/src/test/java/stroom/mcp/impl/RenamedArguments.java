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

/// The tool argument names normalised to snake_case (#5848, decided by the user 2026-12-14), and the names left as
/// they are, in one place for [TestToolArgumentNames]. Nothing is in production, so an old name is not read
/// anywhere: `ToolCallGuard` reads a near-miss (`streamId` as `stream_id`) with a note, but nothing else.
final class RenamedArguments {

    /// Each old argument name renamed, to its new name. An old name may have been taken by several tools; a name
    /// another tool still takes, with another meaning (`from` on propose_skill, `until` on sequence_query), is
    /// checked only where it can't mean that tool's argument ([TestToolArgumentNames]).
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
            Map.entry("mcpServer", "mcp_server"),
            // The propose_ tools (their edits' oldText and newText are above, as str_replace's and memory's).
            Map.entry("addTags", "add_tags"),
            Map.entry("removeTags", "remove_tags"),
            Map.entry("editComments", "edit_comments"),
            Map.entry("allowErrors", "allow_errors"),
            Map.entry("addNew", "add_new"),
            Map.entry("componentName", "component_name"),
            Map.entry("newTable", "new_table"),
            Map.entry("tableChanges", "table_changes"),
            // Activity analysis and skills: activity_timeline, compare_activity, sequence_query, gantt_chart and
            // run_skill. Their time ranges are time_from and time_to (above), compare_activity's periods window_ and
            // baseline_from and _to. activity_timeline's eventsXml, a choice of when to read each event's XML, is
            // read_events_xml (as check_events' events_xml is the XML itself); a condition's caseInsensitive is
            // ignore_case, in the same sense.
            Map.entry("windowFrom", "window_from"),
            Map.entry("windowTo", "window_to"),
            Map.entry("baselineFrom", "baseline_from"),
            Map.entry("baselineTo", "baseline_to"),
            Map.entry("eventsXml", "read_events_xml"),
            Map.entry("caseInsensitive", "ignore_case"),
            Map.entry("accountLinks", "account_links"),
            Map.entry("idleCap", "idle_cap"),
            Map.entry("includeTargets", "include_targets"),
            Map.entry("keepFields", "keep_fields"),
            Map.entry("logonForms", "logon_forms"),
            Map.entry("logonIds", "logon_ids"),
            Map.entry("personField", "person_field"),
            Map.entry("runAnyway", "run_anyway"),
            Map.entry("targetPersonField", "target_person_field"),
            Map.entry("targetUserField", "target_user_field"),
            Map.entry("userField", "user_field"),
            Map.entry("actionField", "action_field"),
            Map.entry("elementField", "element_field"),
            Map.entry("eventTypeField", "event_type_field"),
            Map.entry("spanBy", "span_by"),
            Map.entry("typeRoles", "type_roles"),
            Map.entry("accessField", "access_field"),
            Map.entry("breadthFields", "breadth_fields"),
            Map.entry("categoryCorrections", "category_corrections"),
            Map.entry("categoryField", "category_field"),
            Map.entry("categoryList", "category_list"),
            Map.entry("countryField", "country_field"),
            Map.entry("leaveOutAccounts", "leave_out_accounts"),
            Map.entry("peerElement", "peer_element"),
            Map.entry("peerField", "peer_field"),
            Map.entry("screenAccounts", "screen_accounts"),
            Map.entry("sumFields", "sum_fields"),
            Map.entry("keysOnly", "keys_only"),
            Map.entry("startEvent", "start_event"),
            Map.entry("endEvent", "end_event"),
            Map.entry("minSeconds", "min_seconds"),
            Map.entry("mergeSeconds", "merge_seconds"),
            Map.entry("personParameter", "person_parameter"),
            // survey_feed's and set_shape_handling's shapes, now kinds (the tool-argument audit of 2026-12-20 found
            // these renames weren't listed).
            Map.entry("examples_per_shape", "examples_per_kind"),
            Map.entry("known_signatures", "known_kinds"),
            Map.entry("shapes", "kinds"));

    /// propose_visualisation's `style` keys and `columns` roles are the visualisation's own setting ids and role
    /// names, read by the vis scripts and saved in dashboards, so they stay as they are (decided by the user
    /// 2026-12-14). By the path of the name within the tool's arguments.
    static final Set<String> VIS_ID_PATHS = Set.of(
            "propose_visualisation:style.*",
            "propose_visualisation:columns.sourceGroup",
            "propose_visualisation:columns.targetGroup");

    private RenamedArguments() {
        // Constants only.
    }
}
