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

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// What each built-in tool does, in a line, for an administrator choosing what a tool policy grants. A tool's own
/// description is written for the agent that calls it, so it is too long, and says too much about how to call it,
/// to show in the MCP Tool Policies screen. Every built-in tool needs one here.
public final class ToolSummaries {

    private static final Map<String, String> SUMMARIES = Map.ofEntries(
            Map.entry(ToolName.ASK_USER.id(),
                    "Asks the user questions, with options to pick from, and waits for the answers."),
            Map.entry(ToolName.BUILD_DATA_SPLITTER.id(),
                    "Onboarding: writes a Data Splitter text converter from the sample."),
            Map.entry(ToolName.BUILD_REFERENCE_XSLT.id(),
                    "Writes the XSLT of a reference data pipeline from a mapping."),
            Map.entry(ToolName.MEASURE_RECORDS.id(),
                    "Measures the longest record in raw streams, for a Data Splitter's buffer."),
            Map.entry(ToolName.BUILD_STATUS.id(), "Onboarding: shows where a build stands, step by step."),
            Map.entry(ToolName.BUILD_TRANSLATION_XSLT.id(),
                    "Onboarding: writes an event-logging translation XSLT from a field mapping."),
            Map.entry(ToolName.CATALOGUE_EVENT_TYPES.id(),
                    "Onboarding: catalogues a source's event types with the user."),
            Map.entry(ToolName.CHECK_INSTRUCTIONS.id(),
                    "Checks AGENTS docs and gives what the tools can't apply as written, with fixes."),
            Map.entry(ToolName.CHECK_SKILL.id(), "Checks a skill and gives its problems and suggestions, with fixes."),
            Map.entry(ToolName.CHECK_EVENTS.id(), "Onboarding: validates event XML against the event-logging schema."),
            Map.entry(ToolName.CHECK_INDEX_TEMPLATE.id(), "Onboarding: checks an Elasticsearch index template."),
            Map.entry(ToolName.CHECK_XSLT.id(), "Checks an XSLT for errors before it is saved or stepped."),
            Map.entry(ToolName.COMPARE_FEEDS.id(),
                    "Onboarding: shows how a build's feeds differ, for the user to confirm."),
            Map.entry(ToolName.COMPARE_OUTPUTS.id(),
                    "Steps records through a pipeline and a changed version of it, and compares the output."),
            Map.entry(ToolName.CONFIG_PROPERTIES.id(), "Reads Stroom's system properties."),
            Map.entry(ToolName.COPY_PIPELINE.id(), "Copies an existing pipeline into the build."),
            Map.entry(ToolName.CREATE_FEED.id(), "Onboarding: creates a feed in the build folder."),
            Map.entry(ToolName.CREATE_INDEX_DOC.id(), "Onboarding: creates a Lucene or Elastic index document."),
            Map.entry(ToolName.CREATE_INDEXING_PIPELINE.id(),
                    "Onboarding: creates an indexing pipeline from a template."),
            Map.entry(ToolName.CREATE_PIPELINE.id(), "Onboarding: creates a pipeline from a template."),
            Map.entry(ToolName.CREATE_PROCESSOR_FILTER.id(),
                    "Onboarding: creates a processor filter to process streams through the pipeline."),
            Map.entry(ToolName.CURRENT_RESULTS.id(),
                    "Takes a snapshot of a table of results shown in a query or dashboard."),
            Map.entry(ToolName.DELETE_FILE.id(), "Deletes a file in the chat's workspace."),
            Map.entry(ToolName.DESCRIBE_DATA_SOURCE.id(),
                    "Lists a data source's fields and the conditions each supports."),
            Map.entry(ToolName.DESCRIBE_FEED.id(), "Describes what a feed holds and what its fields mean."),
            Map.entry(ToolName.DESCRIBE_TEMPLATE.id(), "Onboarding: describes how a pipeline template is used."),
            Map.entry(ToolName.DOCUMENT_DOCUMENTATION.id(), "Reads a document's documentation."),
            Map.entry(ToolName.DOCUMENT_INFO.id(), "Describes a document: its type, path, tags and history."),
            Map.entry(ToolName.DOCUMENT_LINKS.id(), "Follows the dependencies between documents."),
            Map.entry(ToolName.DRAFT_CEF_MAPPING.id(),
                    "Drafts a mapping of events to CEF (ArcSight Common Event Format)."),
            Map.entry(ToolName.DRAFT_INDEX_MAPPING.id(), "Onboarding: drafts the fields of an index."),
            Map.entry(ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                    "Onboarding: drafts a translation mapping from the sample."),
            Map.entry(ToolName.ELASTIC_INDEX_TEMPLATES.id(),
                    "Reads the Elasticsearch templates of an Elastic Index's index."),
            Map.entry(ToolName.SEQUENCE_QUERY.id(),
                    "Finds ordered sequences of events, with EQL or a StroomQL windowed join."),
            Map.entry(ToolName.ACTIVITY_TIMELINE.id(),
                    "Builds a user's activity timeline from several sources, and what they "
                                           + "were working on."),
            Map.entry(ToolName.COMPARE_ACTIVITY.id(),
                    "Compares a person's activity with their own baseline and peers."),
            Map.entry(ToolName.PROPOSE_TIMELINE_DASHBOARD.id(),
                    "Offers to put a timeline on a dashboard, as a CSV Data "
                                                    + "Connection with a timeline chart."),
            Map.entry(ToolName.ESQL_QUERY.id(),
                    "Runs an ES|QL query on an Elasticsearch index: totals, top N and groups."),
            Map.entry(ToolName.EVALUATE_PIPELINE.id(),
                    "Gathers the facts for an evaluation of an existing event pipeline."),
            Map.entry(ToolName.EXPLAIN_PROCESSING.id(),
                    "Explains why processing is stuck or slow, and how filters are prioritised and scheduled."),
            Map.entry(ToolName.EXPLAIN_RETENTION.id(),
                    "Explains how long data is kept, and when and why it is deleted."),
            Map.entry(ToolName.FETCH_EVENTS.id(), "Fetches the source events behind the rows of a table of results."),
            Map.entry(ToolName.FIND_ELASTIC_CLUSTERS.id(),
                    "Lists the Elastic Cluster documents and the indexes that use them."),
            Map.entry(ToolName.FIND_IN_CONTENT.id(), "Finds text in the content of documents."),
            Map.entry(ToolName.FIND_SKILLS.id(), "Finds the skills the user can read, or reads one to follow."),
            Map.entry(ToolName.FIND_PIPELINE_TEMPLATES.id(), "Onboarding: lists the pipeline templates."),
            Map.entry(ToolName.FIND_REFERENCE_DATA.id(), "Lists the reference data maps that can be looked up."),
            Map.entry(ToolName.FOLDER_CONTENTS.id(), "Lists what is in an Explorer folder."),
            Map.entry(ToolName.GANTT_CHART.id(), "Draws a table of times as a timeline chart in the chat."),
            Map.entry(ToolName.GET_CURRENT_DATE.id(), "Gives today's date (UTC)."),
            Map.entry(ToolName.GET_CURRENT_DATETIME.id(), "Gives the current date and time (UTC)."),
            Map.entry(ToolName.GET_CURRENT_TIME.id(), "Gives the current time of day (UTC)."),
            Map.entry(ToolName.GET_FIELD_CONVENTIONS.id(),
                    "Onboarding: gives the field naming conventions for indexes."),
            Map.entry(ToolName.GET_INSTRUCTIONS.id(),
                    "Reads the standing instructions (AGENTS documents) for folders, feeds or documents."),
            Map.entry(ToolName.GET_UTC_TIME_OFFSET.id(), "Gives a time zone's current offset from UTC."),
            Map.entry(ToolName.GREP.id(), "Finds the lines of workspace files that contain some text."),
            Map.entry(ToolName.JQ.id(), "Runs a jq query on a JSON file."),
            Map.entry(ToolName.LIST_DATA_SOURCES.id(), "Lists the data sources the user can query."),
            Map.entry(ToolName.LIST_VISUALISATIONS.id(),
                    "Lists the charting libraries, chart kinds and Visualisations."),
            Map.entry(ToolName.LOCATE_EVENT.id(), "Traces a stream or event back to its raw data, pipeline and XSLTs."),
            Map.entry(ToolName.LS.id(), "Lists the files in the chat's workspace."),
            Map.entry(ToolName.MEMORY.id(), "Lists, reads and changes the agent's memory of the user and of the chat."),
            Map.entry(ToolName.OFFER_DOWNLOADS.id(),
                    "Offers files from the chat's workspace for the user to download."),
            Map.entry(ToolName.PIPELINE.id(), "Runs data tool steps one after another on workspace files."),
            Map.entry(ToolName.PREVIEW_EXTRACTION.id(),
                    "Tries a search extraction for a dashboard table on some of its events, changing nothing."),
            Map.entry(ToolName.PROCESSING_STATUS.id(), "Shows a pipeline's processor filters and their progress."),
            Map.entry(ToolName.PROCESSOR_TASKS.id(),
                    "Shows processing failures, backlogs and tasks across the cluster."),
            Map.entry(ToolName.PROFILE_SAMPLE.id(), "Profiles raw sample data: its format, fields and timestamps."),
            Map.entry(ToolName.PROMOTE_BUILD.id(), "Onboarding: promotes a build out of the workspace, once approved."),
            Map.entry(ToolName.PROPOSE_CODE_CHANGE.id(),
                    "Proposes a change to the code being stepped, for the user to accept."),
            Map.entry(ToolName.PROPOSE_CONTEXT_LOOKUP.id(),
                    "Onboarding: proposes how records are enriched from their context "
                                                + "data."),
            Map.entry(ToolName.PROPOSE_DASHBOARD.id(), "Offers the user a button to create a dashboard from a query."),
            Map.entry(ToolName.PROPOSE_DASHBOARD_CHANGE.id(),
                    "Proposes a change to a dashboard table, for the user to accept."),
            Map.entry(ToolName.INSTRUCTION_EVIDENCE.id(),
                    "Gathers what the user's own chats say about how they want things done."),
            Map.entry(ToolName.PROPOSE_INSTRUCTIONS.id(),
                    "Proposes standing instructions (an AGENTS doc) for a folder."),
            Map.entry(ToolName.PROPOSE_SKILL.id(),
                    "Drafts, trial-runs and proposes skills (saved procedures) for a SKILLS doc."),
            Map.entry(ToolName.PROPOSE_DOCUMENTATION_CHANGE.id(),
                    "Proposes a change to a document's documentation, for the user to accept."),
            Map.entry(ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                    "Onboarding: builds the final Elasticsearch index template."),
            Map.entry(ToolName.PROPOSE_EXTRACTION_PIPELINE.id(),
                    "Offers a button to make a dashboard table's search extraction, once the user confirms it."),
            Map.entry(ToolName.PROPOSE_ANNOTATION.id(),
                    "Adds evidence, comments and changes to a case, as the user approves."),
            Map.entry(ToolName.PROPOSE_QUERY.id(), "Offers the user a button to create a query."),
            Map.entry(ToolName.PROPOSE_QUERY_CHANGE.id(), "Proposes a change to a query, for the user to accept."),
            Map.entry(ToolName.PROPOSE_DICTIONARY.id(),
                    "Offers the user a button to create or replace a dictionary's words."),
            Map.entry(ToolName.PROPOSE_VISUALISATION.id(),
                    "Plans a chart of a table and offers a button to create it on the dashboard."),
            Map.entry(ToolName.READ_ANNOTATION.id(),
                    "Reads a case (an annotation), or finds cases by words or assignee."),
            Map.entry(ToolName.READ_DOCUMENT.id(), "Reads the content of a document."),
            Map.entry(ToolName.READ_FILE.id(), "Reads the lines of a workspace file."),
            Map.entry(ToolName.READ_TURN.id(), "Reads an earlier turn of the chat again."),
            Map.entry(ToolName.REBUILD_MAPPING.id(), "Rebuilds a translation's mapping from its XSLT."),
            Map.entry(ToolName.RECORD_SOURCE_NOTES.id(),
                    "Keeps vendor reference documentation, and notes made from it, in the build."),
            Map.entry(ToolName.RECORD_SOURCE_TYPES.id(),
                    "Profiles an aggregated feed's source types and records the build's "
                                             + "scope in its registry."),
            Map.entry(ToolName.RENAME_INDEX.id(), "Onboarding: changes the Elasticsearch index name the build uses."),
            Map.entry(ToolName.REPROCESS_STREAMS.id(), "Processes streams again through a pipeline under development."),
            Map.entry(ToolName.REVIEW_COVERAGE.id(), "Finds the kinds of event in a feed that its sample missed."),
            Map.entry(ToolName.RUN_SKILL.id(),
                    "Runs a saved skill for each person in a list or a table, and gathers their "
                                   + "findings."),
            Map.entry(ToolName.RUN_STROOMQL.id(), "Runs a StroomQL query."),
            Map.entry(ToolName.SAVE_DICTIONARY.id(), "Saves a Dictionary document."),
            Map.entry(ToolName.SAVE_TEXT_CONVERTER.id(), "Onboarding: saves a text converter."),
            Map.entry(ToolName.SAVE_XSLT.id(), "Onboarding: saves an XSLT."),
            Map.entry(ToolName.SEARCH_EVENTS.id(), "Searches each event in a file, giving a table of the results."),
            Map.entry(ToolName.SEARCH_HISTORY.id(), "Searches the chat's history for some text."),
            Map.entry(ToolName.SERVER_TASKS.id(), "Shows the tasks running on every node."),
            Map.entry(ToolName.SET_PROCESSOR_FILTER_ENABLED.id(), "Disables a processor filter the build created."),
            Map.entry(ToolName.SET_SHAPE_HANDLING.id(),
                    "Records that some kinds of event are left untranslated on purpose."),
            Map.entry(ToolName.START_BUILD.id(), "Onboarding: creates, or finds, the build's workspace folder."),
            Map.entry(ToolName.START_ONBOARDING.id(), "Onboarding: starts onboarding a source from sample files."),
            Map.entry(ToolName.STEP_PIPELINE.id(),
                    "Onboarding: steps one record through a pipeline, element by element."),
            Map.entry(ToolName.STEP_RECORDS.id(), "Steps chosen records of existing streams through a pipeline."),
            Map.entry(ToolName.STEP_SAMPLE.id(), "Onboarding: steps every record of the sample streams."),
            Map.entry(ToolName.STR_REPLACE.id(), "Replaces some text in a workspace file."),
            Map.entry(ToolName.STREAM_META.id(), "Finds streams and lists their meta data."),
            Map.entry(ToolName.SUMMARISE_COLUMN.id(),
                    "Summarises a free-text column of a table as patterns with counts."),
            Map.entry(ToolName.SUMMARISE_FIX.id(),
                    "Proves a fix by stepping streams with it, and sums it up for the user."),
            Map.entry(ToolName.SUMMARISE_STREAMS.id(), "Summarises the errors or events of streams."),
            Map.entry(ToolName.SURVEY_FEED.id(),
                    "Samples a feed's streams over its lifetime, grouping events by kind."),
            Map.entry(ToolName.TABLE.id(), "Filters, groups and aggregates a table."),
            Map.entry(ToolName.TASK_LIST.id(), "Keeps a task list that the user sees while the agent works."),
            Map.entry(ToolName.UPDATE_PIPELINE.id(), "Changes a pipeline the build created."),
            Map.entry(ToolName.UPLOAD_SAMPLE.id(), "Onboarding: sends sample data to a feed."),
            Map.entry(ToolName.VALIDATE_STROOMQL.id(), "Checks a StroomQL query without running it."),
            Map.entry(ToolName.VERIFY_INDEX.id(), "Onboarding: verifies indexed events through Stroom."),
            Map.entry(ToolName.VOLUMES.id(),
                    "Shows the data and index volumes, how full they are, and what happens when full."),
            Map.entry(ToolName.WAIT_FOR_PROCESSING.id(),
                    "Onboarding: waits for processing to finish and reports the output."),
            Map.entry(ToolName.WC.id(), "Counts the lines and bytes of a workspace file."),
            Map.entry(ToolName.WRITE_DOCUMENTATION.id(),
                    "Onboarding: writes the documentation of a pipeline or index."),
            Map.entry(ToolName.WRITE_FILE.id(), "Writes a workspace file."),
            Map.entry(ToolName.XPATH.id(), "Runs an XPath expression on an XML file."),
            Map.entry(ToolName.XSLT_LOOKUPS.id(), "Lists the reference data lookups an XSLT makes."));

    private ToolSummaries() {
        // Static only.
    }

    /// @param toolName A built-in tool's name, or null.
    /// @return What it does, in a line, or empty if it has no summary here.
    public static Optional<String> of(final String toolName) {
        return toolName == null
                ? Optional.empty()
                : Optional.ofNullable(SUMMARIES.get(toolName));
    }

    /// @return The names of the tools with a summary.
    public static Set<String> toolNames() {
        return SUMMARIES.keySet();
    }
}
