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

package stroom.ai.impl.tools;

import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/// The name of every tool Stroom offers an agent, built-in and build tools alike: the one list of them. Each tool
/// passes its own to its base class ([AbstractBuiltInTool]), and its definition takes it from there
/// ([ToolDefinition#builder(ToolName)]), so a tool's name is written once. Code naming another tool names its entry
/// here, so a tool renamed or taken away fails to compile wherever it is named, rather than leaving a name no tool has.
/// TestToolNames (stroom-mcp-impl) checks that every entry is one bound tool's, and every bound tool has one.
public enum ToolName {

    ACTIVITY_TIMELINE("activity_timeline"),
    ASK_USER("ask_user"),
    BUILD_DATA_SPLITTER("build_data_splitter"),
    BUILD_REFERENCE_XSLT("build_reference_xslt"),
    BUILD_STATUS("build_status"),
    BUILD_TRANSLATION_XSLT("build_translation_xslt"),
    CATALOGUE_EVENT_TYPES("catalogue_event_types"),
    CHECK_EVENTS("check_events"),
    CHECK_INDEX_TEMPLATE("check_index_template"),
    CHECK_INSTRUCTIONS("check_instructions"),
    CHECK_SKILL("check_skill"),
    CHECK_XSLT("check_xslt"),
    COMPARE_ACTIVITY("compare_activity"),
    COMPARE_FEEDS("compare_feeds"),
    COMPARE_OUTPUTS("compare_outputs"),
    CONFIG_PROPERTIES("config_properties"),
    COPY_PIPELINE("copy_pipeline"),
    CREATE_FEED("create_feed"),
    CREATE_INDEX_DOC("create_index_doc"),
    CREATE_INDEXING_PIPELINE("create_indexing_pipeline"),
    CREATE_PIPELINE("create_pipeline"),
    CREATE_PROCESSOR_FILTER("create_processor_filter"),
    CURRENT_RESULTS("current_results"),
    DELETE_FILE("delete_file"),
    DESCRIBE_DATA_SOURCE("describe_data_source"),
    DESCRIBE_FEED("describe_feed"),
    DESCRIBE_TEMPLATE("describe_template"),
    DOCUMENT_DOCUMENTATION("document_documentation"),
    DOCUMENT_INFO("document_info"),
    DOCUMENT_LINKS("document_links"),
    DRAFT_CEF_MAPPING("draft_cef_mapping"),
    DRAFT_INDEX_MAPPING("draft_index_mapping"),
    DRAFT_TRANSLATION_MAPPING("draft_translation_mapping"),
    ELASTIC_INDEX_TEMPLATES("elastic_index_templates"),
    ESQL_QUERY("esql_query"),
    EVALUATE_PIPELINE("evaluate_pipeline"),
    EXPLAIN_PROCESSING("explain_processing"),
    EXPLAIN_RETENTION("explain_retention"),
    FETCH_EVENTS("fetch_events"),
    FIND_ELASTIC_CLUSTERS("find_elastic_clusters"),
    FIND_IN_CONTENT("find_in_content"),
    FIND_PIPELINE_TEMPLATES("find_pipeline_templates"),
    FIND_REFERENCE_DATA("find_reference_data"),
    FIND_SKILLS("find_skills"),
    FOLDER_CONTENTS("folder_contents"),
    GANTT_CHART("gantt_chart"),
    GET_CURRENT_DATE("get_current_date"),
    GET_CURRENT_DATETIME("get_current_datetime"),
    GET_CURRENT_TIME("get_current_time"),
    GET_FIELD_CONVENTIONS("get_field_conventions"),
    GET_INSTRUCTIONS("get_instructions"),
    GET_UTC_TIME_OFFSET("get_utc_time_offset"),
    GREP("grep"),
    INSTRUCTION_EVIDENCE("instruction_evidence"),
    JQ("jq"),
    LIST_DATA_SOURCES("list_data_sources"),
    LIST_VISUALISATIONS("list_visualisations"),
    LOCATE_EVENT("locate_event"),
    LS("ls"),
    MEASURE_RECORDS("measure_records"),
    MEMORY("memory"),
    OFFER_DOWNLOADS("offer_downloads"),
    PIPELINE("pipeline"),
    PREVIEW_EXTRACTION("preview_extraction"),
    PROCESSING_STATUS("processing_status"),
    PROCESSOR_TASKS("processor_tasks"),
    PROFILE_SAMPLE("profile_sample"),
    PROMOTE_BUILD("promote_build"),
    PROPOSE_ANNOTATION("propose_annotation"),
    PROPOSE_CODE_CHANGE("propose_code_change"),
    PROPOSE_CONTEXT_LOOKUP("propose_context_lookup"),
    PROPOSE_DASHBOARD("propose_dashboard"),
    PROPOSE_DASHBOARD_CHANGE("propose_dashboard_change"),
    PROPOSE_DICTIONARY("propose_dictionary"),
    PROPOSE_DOCUMENTATION_CHANGE("propose_documentation_change"),
    PROPOSE_EXTRACTION_PIPELINE("propose_extraction_pipeline"),
    PROPOSE_INDEX_TEMPLATE("propose_index_template"),
    PROPOSE_INSTRUCTIONS("propose_instructions"),
    PROPOSE_QUERY("propose_query"),
    PROPOSE_QUERY_CHANGE("propose_query_change"),
    PROPOSE_SKILL("propose_skill"),
    PROPOSE_TIMELINE_DASHBOARD("propose_timeline_dashboard"),
    PROPOSE_VISUALISATION("propose_visualisation"),
    READ_ANNOTATION("read_annotation"),
    READ_DOCUMENT("read_document"),
    READ_FILE("read_file"),
    READ_TURN("read_turn"),
    REBUILD_MAPPING("rebuild_mapping"),
    RECORD_SOURCE_NOTES("record_source_notes"),
    RECORD_SOURCE_TYPES("record_source_types"),
    RENAME_INDEX("rename_index"),
    REPROCESS_STREAMS("reprocess_streams"),
    REVIEW_COVERAGE("review_coverage"),
    RUN_SKILL("run_skill"),
    RUN_STROOMQL("run_stroomql"),
    SAVE_DICTIONARY("save_dictionary"),
    SAVE_TEXT_CONVERTER("save_text_converter"),
    SAVE_XSLT("save_xslt"),
    SEARCH_EVENTS("search_events"),
    SEARCH_HISTORY("search_history"),
    SEQUENCE_QUERY("sequence_query"),
    SERVER_TASKS("server_tasks"),
    SET_PROCESSOR_FILTER_ENABLED("set_processor_filter_enabled"),
    SET_SHAPE_HANDLING("set_shape_handling"),
    START_BUILD("start_build"),
    START_ONBOARDING("start_onboarding"),
    STEP_PIPELINE("step_pipeline"),
    STEP_RECORDS("step_records"),
    STEP_SAMPLE("step_sample"),
    STR_REPLACE("str_replace"),
    STREAM_META("stream_meta"),
    SUMMARISE_COLUMN("summarise_column"),
    SUMMARISE_FIX("summarise_fix"),
    SUMMARISE_STREAMS("summarise_streams"),
    SURVEY_FEED("survey_feed"),
    TABLE("table"),
    TASK_LIST("task_list"),
    UPDATE_PIPELINE("update_pipeline"),
    UPLOAD_SAMPLE("upload_sample"),
    VALIDATE_STROOMQL("validate_stroomql"),
    VERIFY_INDEX("verify_index"),
    VOLUMES("volumes"),
    WAIT_FOR_PROCESSING("wait_for_processing"),
    WC("wc"),
    WRITE_DOCUMENTATION("write_documentation"),
    WRITE_FILE("write_file"),
    XPATH("xpath"),
    XSLT_LOOKUPS("xslt_lookups");

    private static final Map<String, ToolName> BY_ID = Arrays.stream(values())
            .collect(Collectors.toUnmodifiableMap(ToolName::id, Function.identity()));

    private final String id;

    ToolName(final String id) {
        this.id = id;
    }

    /// @return The name the agent calls the tool by, e.g. `build_translation_xslt`.
    public String id() {
        return id;
    }

    /// @param id A tool's name as the agent calls it, or null.
    /// @return The tool of that name; empty if no tool Stroom offers has it (e.g. an MCP server's tool, or a skill).
    public static Optional<ToolName> of(final String id) {
        return Optional.ofNullable(id == null
                ? null
                : BY_ID.get(id));
    }
}
