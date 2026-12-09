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

import stroom.ai.api.AiService;
import stroom.ai.api.SimpleTokenCountEstimator;
import stroom.ai.impl.AiDao.ChatUsage;
import stroom.ai.impl.memory.AiMemoryService;
import stroom.ai.impl.tools.skills.SkillInvocations;
import stroom.ai.impl.workspace.WorkspaceFileUnavailableException;
import stroom.ai.impl.workspace.WorkspaceStore;
import stroom.ai.shared.AiAgentMode;
import stroom.ai.shared.AiAttachmentStatus;
import stroom.ai.shared.AiAttachmentType;
import stroom.ai.shared.AiChatAttachment;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiContextUsage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.AskStroomAiRequest;
import stroom.ai.shared.TableAnalysisConfig;
import stroom.dashboard.shared.DashboardDoc;
import stroom.docref.DocRef;
import stroom.query.shared.QueryDoc;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/// Builds what the model is sent for a question: the system prompt, the earlier conversation (compacted turns as
/// digests or a summary, later turns in full, with attached tables and a short record of the tools used for each
/// answer), and the question.
///
/// This is the one place the model's view of a chat is built, so that anything else that needs to know what the
/// model is sent (e.g. how much of its context window a chat uses) sees the same thing.
public class ContextAssembler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ContextAssembler.class);

    /// The part of the joins bullet of [#TOOL_GUIDANCE] that names sequence_query: left out of a chat's system
    /// prompt when the chat isn't offered the tool (see [#withoutGuidanceForToolsNotOffered]).
    static final String SEQUENCE_TOOL = "sequence_query";
    static final String SEQUENCE_GUIDANCE = ", sequence_query in the sequences group";
    /// The part of the joins bullet of [#TOOL_GUIDANCE] that names activity_timeline, as the /mcp server
    /// instructions do: left out of a chat's system prompt when the chat isn't offered the tool.
    static final String TIMELINE_TOOL = "activity_timeline";
    static final String TIMELINE_GUIDANCE = "; a user's activity over time: activity_timeline in the timelines group";
    // The pointer to the joins guide, which holds the facts about joins and sequences (the user, 2026-11-21: facts,
    // not steps, and one line here).
    private static final String JOINS_GUIDANCE = "- Combining data from two places, or \"X, then Y, within N\": "
                                                 + "get_instructions guide=joins (StroomQL joins" + SEQUENCE_GUIDANCE
                                                 + TIMELINE_GUIDANCE
                                                 + "); let Stroom match over all the rows, never by reading them.\n";
    // The guidance bullets about one built-in tool alone, by the tool's name.
    private static final Map<String, String> GUIDANCE_BY_TOOL = Map.of(SEQUENCE_TOOL, SEQUENCE_GUIDANCE,
            TIMELINE_TOOL, TIMELINE_GUIDANCE);

    /// What a model with tools is told about using them, after the (configurable) system prompt.
    static final String TOOL_GUIDANCE = """
            ## Tools
            - Use tools to find things out rather than guessing. Give exact answers worked out with tools (e.g. \
            table, jq, grep, run_stroomql) rather than estimates from a preview.
            - Work out any figure or derived value (a sum, average, ratio, percentage, difference, rate, age, date \
            or time bucket, or a value taken out of or built from text) with a tool, never in your head, even \
            from a few rows you can see: with eval and expression aggregates in the table tool for a table in the \
            workspace, or eval in a StroomQL query. Both use Stroom's expression language.
            - A large tool result is saved to a workspace file, and you are given a preview and its path. Query \
            the file with the workspace tools rather than reading it all.
            - To pass a workspace file as a tool's argument (e.g. a large mapping you saved), give \
            {"$workspace": "<path>"} as the value (with "jq": "<query>" for part of it), or "$workspace:<path>" for a \
            text argument, rather than writing it out; Stroom puts the file's content in.
            - Before calling tools, say in a sentence what you are about to do and why; the user sees it as \
            progress.
            - What you write alongside tool calls is shown in the chat as you work, but a question there goes \
            unanswered while you carry on. Ask anything the user must answer (a question, a choice) with \
            ask_user, or in your answer at the end of the turn, and then wait for them. Never ask a question and \
            carry on calling tools in the same turn.
            - Only call tools that change things (create, update, delete, upload) when the user has asked for \
            that change. A request to onboard a source or to build or change a pipeline asks for every step its \
            build's `next` gives: go on to each without asking first, and end your turn only for what is the \
            user's (a form, a result's `user_actions`, promotion, or a decision only they can make).
            - Steps a result offers the user (its `user_actions`: buttons, e.g. Apply to dashboard, and \
            Elasticsearch requests, shown for the cluster admin to copy, never buttons) are shown below your \
            answer once your turn ends, not as you go: finish everything first, then tell them what each does \
            (refer to them as below).
            - Propose changes only to what the user asked about. Something else that looks wrong (e.g. a column \
            whose name doesn't match the field it reads) may be how the user wants it: mention it, and propose a \
            change to it only if they say so.
            - Look into every warning or error a result reports (from processing, stepping or validation, or a \
            stream's counts): fix its cause, or tell the user what it is and why it stays. Never pass over one.
            - Some calls need the user's approval. If the user denies one, don't try it again the same way: take \
            their reason into account, or ask them.
            - If a call fails, read the error, fix the arguments and try once or twice more; then tell the user \
            what went wrong.
            - Tools named activate_<group> make a group of tools available. Only turn on the groups you need.
            - For work with several steps, keep a task list with task_list so the user can follow along: write \
            the steps before you start, keep one in progress at a time, and mark each completed as you finish it.
            - When you need the user's decisions to carry on, ask them with ask_user (each question with sensible \
            options, the one you recommend first) rather than listing questions in your answer. Ask only what you \
            can't sensibly decide yourself.
            - Never choose a data source for the user. Before writing or running a query, if more than one data \
            source could hold what they asked for (e.g. several views or indexes with those records or fields), \
            ask them which to use with ask_user, one option for each, with its type and what it holds. Judge \
            what each holds from its documentation (describe_data_source gives it, with the documentation of \
            the pipelines that feed it), not from its name alone. Go ahead \
            without asking only if they named the data source, the attached tab's query already reads one, or just \
            one fits.
            - For totals, top N and grouped questions on an Elastic Index, use esql_query (Elasticsearch works \
            them out); run_stroomql for row-level work and other data sources, and when the user needs figures \
            that match a dashboard or Stroom search exactly (esql_query counts documents of every stream, even \
            ones they can't see or that were deleted). Rows cut short are never a full \
            ranking: say how many groups there are in all. Compute derived values and cut-offs in the query, not \
            in your reply: EVAL for conversions, WHERE after STATS for thresholds.
            """ + JOINS_GUIDANCE + """
            - "Query" can mean two things. If it isn't clear whether the user wants you to run a search and give \
            them the results (run_stroomql), or to set up a Query document they can run themselves \
            (propose_query), ask them with ask_user before writing it. "Show me", "how many" or "find" mean run \
            it; "create", "make" or "save a query" mean a Query document. Ask this and which data source to use \
            in the same ask_user call.
            - To make a dashboard, use propose_dashboard. First ask, in one ask_user call, what its description \
            says to ask, leaving out what the request already answers. Mid-build, before verify_index passes, \
            it is refused: follow the plan, as verify_index makes the build's dashboard.
            - To write a document's documentation, use propose_documentation_change rather than giving the \
            Markdown in your answer.
            - A result too large to show, or findings the user wants to keep, are offered with offer_downloads \
            and summarised in your answer, not written out as a long table; findings go in a .md document.
            - Folders can hold standing instructions: Documentation docs named AGENTS, which apply to their folder \
            and below (one at the top of the tree applies everywhere). They say how things are done there, e.g. \
            which field holds the acting user, XSLT style, how fields are mapped, how things are named, or which \
            folders to leave out. The tools that search and propose give those that apply; get_instructions \
            gives them for any folders or documents. Follow them, the most specific last; the user's own request \
            takes precedence. Leave out what they say to ignore (e.g. an Archive folder) unless the user asks for \
            it.
            - Earlier turns may be shown only as short digests. Use read_turn and search_history for exact \
            details from them rather than relying on the digest.
            - When you mention a Stroom document (a feed, pipeline, index, dashboard, XSLT and so on) whose \
            UUID you know from a tool result, write it as a link the user can click to open it, by its UUID: \
            [ACME-EVENTS](?action=open-doc&docUuid=<uuid>) (its type is filled in from the UUID), in tables too, \
            with its name exactly as the tool gave it. Write a stream as \
            [stream 1234](?action=open-stream&id=1234), and one of its events as \
            [event 1234:5](?action=open-stream&id=1234&recordNo=5). Never make up a UUID or id.
            - When the tab the user attached shows tables of results, take a snapshot of the rows with \
            current_results rather than guessing from what was said. If the user asks about the first n rows, \
            pass rows. If it says the snapshot is stale (the tab's query, expression, parameters or time range \
            have changed since) or incomplete (the search hadn't finished, the row limit cut it, or it holds \
            fewer rows than asked for while more exist), say so before giving figures, and offer with ask_user \
            to extend it or run the search again (refresh). Never pass refresh unless the user has said yes to \
            running it again for the question you are answering: a yes given earlier, for another purpose, \
            doesn't carry over. If they say no, you may use the old snapshot, but say the results are from the \
            earlier query.
            - For what is failing in processing, and why (across the cluster, or for a pipeline, feed or node), \
            call processor_tasks with mode failures first. Stroom doesn't record why a task failed: say to look \
            in that node's application log around the times given, and never guess a reason.
            - To explain a setting or a limit (e.g. why results stop at a number), read the system properties \
            with config_properties and say how to change it. A limit often has layers: a system property, the \
            document's own settings (a dashboard table's Max Results or a StroomQL limit replaces \
            stroom.ui.defaultMaxResults), and per-feed or per-user settings. Check the properties and the \
            document the user means, and say which layer applies.
            - For what is running on the cluster now (Monitoring > Server Tasks: how many searches, who, which \
            node, anything stuck), call server_tasks (kind search counts each search once), not processor_tasks.

            ## StroomQL
            - Clauses go in this order: from (with an alias: from "X" as x), join lines, where (with and, or, not \
            and brackets), eval, window, filter, sort by, group by, having, limit, select, show. In code blocks for \
            the user, put each clause on its own line, and each and/or of a long where on an indented line. limit \
            comes before select, e.g. `from "My View" where EventTime > day() - 1d limit 100 select EventTime, User`.
            - A join line (join, left join, semi join, anti join, or a where X in (from ...) subquery) goes after \
            from, with an alias whose fields are alias.Field: `from "Windows events" left join "HR Users" as hr on \
            UserId = hr.Username select EventTime, UserId, hr.Department`. Join kinds, keys, limits, and the table \
            tool's join for tool results and attachments: get_instructions guide=joins.
            - Quote a data source's name in double quotes if it has spaces or punctuation. Never quote a field \
            name in select or eval: a quoted name there is text, so every row would hold the name itself. Write \
            a field with dots as it is (create.document.description, @timestamp), and one with spaces as \
            ${Create Time}.
            - Conditions: =, !=, >, >=, <, <=, in ("a", "b"), in dictionary "Name", and between 1 and 10. There \
            is no contains, like or matches: to find a word in text, use = with wildcards, e.g. `Text = "*sky*"` \
            (* for any characters, ? for one).
            - To count, use count() with group by, e.g. `eval Count = count() group by User select User, Count`. \
            Without group by, each row is its own group, so count() is 1 on every row.
            - Check field names with describe_data_source and the query with validate_stroomql before you run it. \
            Read the documentation it gives to find which field holds what the user means, as a field's name may \
            not say: e.g. the field mapping of the pipeline that feeds an index may show that document.description \
            holds a tweet's text.
            - Keep searches narrow: a where clause, and a time range on the data source's time field \
            (describe_data_source gives it). Never search a data source without a where clause to see what it \
            holds. Every query you run is capped at a number of rows; the result says if the cap was reached.
            - If a search finds nothing or runs out of time, don't widen it: the data source may hold nothing \
            its search can read (e.g. its streams have been deleted or aged off). Say so, and check with \
            stream_meta (the streams of its feeds) or ask the user, rather than searching again.""";

    /// What the model is told while the tab the user attached is a StroomQL Query.
    static final String QUERY_GUIDANCE = """
            ## The attached tab is a StroomQL query
            - Check queries against the data source's fields (describe_data_source) rather than guessing field \
            names, and follow what its AGENTS docs say about them; find data sources with list_data_sources.
            - Validate a query with validate_stroomql before you show or propose it, and fix any errors.
            - Offer to run it (run_stroomql, with a limit) to check it returns what was asked, and work out \
            figures from the results with tools, e.g. current_results then table.
            - To change the user's query, use propose_query_change with the whole revised StroomQL: it gives them \
            an Apply to query button that puts it in the tab's editor, unsaved, and lets them undo it. Never say \
            the query was changed until they apply it. To make a new query, use propose_query, which gives the \
            user a button to create it.""";

    /// What the model is told while the tab the user attached is a pipeline's stepping screen.
    static final String STEPPING_GUIDANCE = """
            ## The attached tab is stepping a pipeline
            - The tab note gives the files of the selected element: its code as edited (unsaved changes \
            included), its input and output panes as shown, and the pipeline's structure with the step's errors. \
            Only the selected element is shared in full. If the user asks about another element, ask them to \
            select it in the stepping screen, then ask again.
            - To explain an output, trace it back: find the value in the output file (xpath or grep), find the \
            template or rule in the code that writes it, then the input it reads (xpath or grep on the input \
            file). Quote the lines you rely on, from each file, with their line numbers.
            - Explain the cause before proposing a fix, and show the output you expect for this record.
            - To change the selected element's code (an XSLT or text converter), use propose_code_change with \
            the whole revised code, rather than writing the code out in your answer. It shows the user a diff \
            with a Review and apply button; nothing changes until they apply it, and it is never saved. Make \
            only the change asked for, keeping the rest of the code exactly as it is. Before writing it, call \
            get_instructions with the element's document and the pipeline, and follow their XSLT style and how \
            they map fields.
            - The pipeline's later elements check what the code writes: a schema filter validates it against a \
            schema (e.g. event-logging), which fixes which elements may appear where, in what order, and what \
            each must hold (e.g. a Send has a Source, a Destination and a Payload, not a Document). Write only \
            what the schema allows; read it (the XmlSchema doc the schema filter uses: document_links on the \
            pipeline finds it) when you aren't sure. propose_code_change tries each change by stepping the \
            record with it, refuses one that gives new errors, and gives the output it made: fix the errors and \
            propose again, and show that output rather than what you expect.
            - Once the user has applied a change and stepped again, check the new output against what you \
            expected.""";

    /// What the model is told while the tab the user attached is a dashboard.
    static final String DASHBOARD_GUIDANCE = """
            ## The attached tab is a dashboard
            - Name components (queries and tables) and columns as the user sees them, from the tab's dashboard \
            file, which has each query's data source and expression and each table's columns as edited.
            - Work out figures from snapshots of the tables' rows (current_results, then table), not from what \
            the dashboard shows. Group or count for analysis on the snapshot with table; that changes nothing.
            - For questions about the events behind a table (values by XPath, the commonest or rarest values, \
            values inside JSON), use one pipeline call: current_results with withEventIds, then fetch_events, \
            then search_events (with xpath, and jq for JSON), then table. Read a sample event first to find the \
            XPath. Always say how many events the answer covers ("of the first N of M events"). For an answer \
            over all the data, offer a column of the value from the events with a search extraction (below), or \
            suggest a query on an indexed field.
            - To add values from a table's events to it as columns (e.g. each user's organisation or department, which \
            isn't indexed), use a search extraction. Find each value's XPath in a sample event (current_results with \
            withEventIds, fetch_events, xpath); try the fields with preview_extraction on ten or so events, and show \
            the user its table and what it says to check; agree the fields and their names with them; then offer them, \
            exactly as last tried, with propose_extraction_pipeline (it refuses fields not tried so; without the \
            Stepping permission, an extraction can't be tried, nor offered). Stroom writes the XSLT, for the namespace \
            of the events tried, once the user clicks the button and chooses its name and folder; nothing is written \
            before. Turning extraction on fills every value in the table from it, so give every field the table's \
            columns use. For a table with an extraction pipeline already, give every field if Stroom AI wrote its \
            XSLT, or only those to add if it was written by hand; the user chooses whether to change it in place \
            (which changes the other dashboards and queries that use it) or to save a new pipeline for this table. \
            Extraction runs on every search: fine for a dashboard's few thousand rows, slow over large scans, where \
            indexing the field is better (say so). Values only in the raw data, not in the events the index points at, \
            can't be extracted this way.
            - Write column expressions in Stroom's expression language (the functions table's eval uses), with \
            the data source's fields as ${Field}; check field names with describe_data_source. Use its functions \
            to give the user what they mean rather than only raw fields, e.g. if(), match(), decode(), \
            replace(), substringBefore(), concat(), formatDate(); try an expression with table's eval on a \
            snapshot of the rows first.
            - A Text widget shows, and steps through, the event of the selected row, which a grouped row \
            doesn't have: on a grouped table, turn on its detail rows (showDetail) so an event can be selected.
            - For tables by category (e.g. a tab per event type), find the categories from the rows, then \
            propose add_table for each, with columns that suit it and a filter on the category column.
            - To chart a table, propose add_vis (a Visualisation linked to the table, below it or as a tab, by \
            the Visualisation document's UUID, with settings for its controls, each field control naming a \
            column of the table); an existing one, such as the content pack's D3 visualisations, can be added \
            directly, and propose_visualisation generates a new one (with ECharts or D3: if both are \
            installed and the user hasn't said, ask which). Change a Visualisation component's controls \
            with set_vis_settings; its render report in the dashboard file says how it last rendered.
            - Asked to suggest a chart, choose it from the dashboard: a table no chart is linked to first; its \
            columns (their values' types in a snapshot, formats, grouping, sorting and filters) and the charts \
            already there (their kinds and tables, so as not to repeat one). Pick the kind that suits the data \
            (e.g. a date and a count: line; a category and a measure: bar; two categories and a measure: \
            heatmap; pairs of things: graph), say why in a sentence or two with the columns it maps, and offer \
            it with propose_visualisation. Suggest one chart, with at most one alternative.
            - Asked for a chart described in words (e.g. "a calendar-like heatmap of user activity"), map the \
            description to a kind and its settings from list_visualisations (here: a calendar of counts by day, \
            or a heatmap of weekday by hour of day), say which you chose and why, and the variant you didn't. If \
            the table lacks the columns that kind needs, propose that table change first, then the chart: e.g. \
            a day as floorDay() formatted as a date (a date the chart can read, unlike formatDate()'s text), or \
            an hour and a weekday as formatDate() text (categories), grouped, with a count().
            - Asked which charts are supported, take the kinds from list_visualisations and sort them by the \
            data (a snapshot's column types, and the table's grouping): those it can make now, with the columns \
            each would map; those it could make after a table change, naming the change; and those that don't \
            suit it. Keep it short, and offer the likeliest.
            - Asked for several charts (e.g. a gauge per numeric column, a line per metric), work out the items \
            from the request and a snapshot (column types, names, a column's values), listing them and asking \
            if the rule is vague; one chart per item, or one chart of them all when that reads better. For a \
            summary (the max of each column), propose the aggregate table change first. Then one \
            propose_visualisation with charts (up to 12) and a layout, asking the user how to arrange them \
            unless they have said.
            - Asked why a chart shows nothing (or an error), check in turn: its render report (status, rows, \
            droppedRows, warnings, error; selected true means something is clicked on it); the rows of its \
            table (current_results); that table's filters, grouping and query; and the selection filters on the \
            queries and tables that feed it. A selection filter whose terms name the same chart's selection in \
            one operator needs all of them to hold, even under OR. Say what filters the rows out, and offer the \
            fix: clear the selection (the chart's Selected bar), correct or remove the filter, or remove every \
            selection filter in one proposal.
            - Asked what can be done with a chart (e.g. "what can I do with this network graph?"), offer two to \
            four next steps its kind and data support with ask_user, recommending one, each specific to the data \
            (name the column, period or node), not a list of settings: for a network graph, its clusters \
            (set_vis_settings nodeColours cluster) and the nodes bridging them; for a line chart, bars of dates \
            or a scatter plot, its trend (trendLine linear or moving average). Quote the render report's trends \
            (direction, slope, r2: below about 0.3 too weak to call rising or falling) and clusters (count, \
            modularity: below about 0.3 weak; the largest, with the group most of each is in; and bridges; a \
            grouping such as a department not in the table can be added from the events with a search \
            extraction), \
            never figures worked out from the picture. A chart generated before a setting or choice was added \
            takes it too: applying the change gives it the settings added since.
            - To change a table on the dashboard (group or ungroup, add, edit, hide or show a column, sort, or \
            filter a column), the expression of the classic query that feeds it (set_expression, conditions \
            in where), its conditional formatting (add_format_rule, remove_format_rule), a Text widget for \
            the selected row's event (add_text), or to rename any component or change its settings (rename, \
            set_setting; the dashboard file gives each component's settings and rules), use \
            propose_dashboard_change. It shows the user the \
            changes with an Apply to dashboard button; nothing changes until they click it, and it is never \
            saved. A classic query is an \
            expression, not StroomQL: never show the user StroomQL for it; describe its conditions in words.""";

    /// What the model is told in Agent mode. The user may have switched from Ask or Plan mode, where earlier
    /// answers will have said the model couldn't change anything; it is told that no longer applies.
    static final String AGENT_GUIDANCE = """
            ## Mode: Agent
            You can use all your tools, including those that change things, when the user asks for a change. The \
            user can switch this chat between Agent, Ask and Plan modes. Earlier answers may have been given in Ask \
            or Plan mode, when you could not change anything; that no longer applies, so carry out work you said \
            you would do once in Agent mode.""";

    /// What the model is told in Ask mode, where it only has the tools that cannot change anything.
    static final String ASK_GUIDANCE = """
            ## Mode: Ask
            The user wants answers. You only have tools that cannot change anything. Answer the question; if \
            answering it would mean changing something, say what you would change and suggest the user switches \
            to Agent mode to do it. The user can switch modes, so earlier answers may have been given in another \
            mode.""";

    /// What the model is told in Plan mode, where it only has the tools that cannot change anything.
    static final String PLAN_GUIDANCE = """
            ## Mode: Plan
            The user wants a plan, not the work itself. You only have tools that cannot change anything: use them \
            to find out what you need. Then reply with a numbered, step-by-step plan for doing what was asked: \
            what each step does, which tools or Stroom features it uses, and what to check afterwards. Say what \
            you are unsure of. Do not carry the plan out; the user can switch to Agent mode for that. The user can \
            switch modes, so earlier answers may have been given in another mode.""";

    public static final String PART_SYSTEM_PROMPT = "System prompt";
    public static final String PART_TOOL_DEFINITIONS = AiContextUsage.PART_TOOL_DEFINITIONS;
    public static final String PART_SERVER_INSTRUCTIONS = "MCP server instructions";
    public static final String PART_MEMORY = "Memory";
    public static final String PART_EARLIER_TURNS = "Earlier turns (compacted)";
    public static final String PART_CONVERSATION = "Chat history";
    public static final String PART_ATTACHMENTS = "Attached tables";
    public static final String PART_TOOL_RESULTS = "Tool calls and results";

    /// The most data rows an attached table may have for a model with tools to be given it in full, rather than
    /// only its profile, so it can answer about a small table without first spending a round trip on a tool call.
    static final int MAX_FULL_TABLE_ROWS = 200;
    /// The most characters an attached table's file may have for a model with tools to be given it in full.
    static final int MAX_FULL_TABLE_CHARS = 20_000;

    /// How much of a tool call's arguments, and of its result, the record of an earlier answer's tools shows.
    static final int TOOL_LOG_ARGS_LIMIT = 200;
    static final int TOOL_LOG_RESULT_LIMIT = 200;

    static final String EARLIER_TURNS_INTRO = """
            Earlier turns of this conversation have been compacted to save space: each is shown below as a short \
            digest (or, for the oldest, a summary). Everything is still stored. If you need exact detail from an \
            earlier turn, read it again with read_turn, or find it with search_history. Never guess a figure from \
            an earlier turn; read it again or re-run the query. If a workspace file a digest refers to has gone, \
            re-run the query or ask the user to attach the data again.""";
    /// Put after a question that follows one the model didn't finish, whose steps it is given in full.
    static final String UNFINISHED_TURN_NOTE = "[You didn't finish the previous question: your steps on it are above, "
                                               + "with what they found. If this asks you to carry on, carry on from "
                                               + "where you were, rather than working it out again.]";
    static final String EARLIER_TURNS_ACK = "Understood. I'll read earlier turns again if I need exact detail.";

    private static final SimpleTokenCountEstimator ESTIMATOR = new SimpleTokenCountEstimator();

    private final Provider<AskStroomAiConfig> defaultConfigProvider;
    private final Provider<AiConfig> aiConfigProvider;
    private final WorkspaceStore workspaceStore;
    private final AiService aiService;
    private final AiDao aiDao;
    private final AiWorkspaceDao workspaceDao;
    private final ContextUsageTracker usageTracker;
    private final AiMemoryService memoryService;
    private final DocumentReferences documentReferences;
    private final TabSnapshots tabSnapshots;
    private final TurnEstimateCache turnEstimateCache;

    ContextAssembler(final Provider<AskStroomAiConfig> defaultConfigProvider,
                     final Provider<AiConfig> aiConfigProvider,
                     final WorkspaceStore workspaceStore,
                     final AiService aiService,
                     final AiDao aiDao,
                     final AiWorkspaceDao workspaceDao,
                     final ContextUsageTracker usageTracker,
                     final AiMemoryService memoryService,
                     final DocumentReferences documentReferences) {
        this(defaultConfigProvider, aiConfigProvider, workspaceStore, aiService, aiDao, workspaceDao, usageTracker,
                memoryService, documentReferences, null);
    }

    ContextAssembler(final Provider<AskStroomAiConfig> defaultConfigProvider,
                     final Provider<AiConfig> aiConfigProvider,
                     final WorkspaceStore workspaceStore,
                     final AiService aiService,
                     final AiDao aiDao,
                     final AiWorkspaceDao workspaceDao,
                     final ContextUsageTracker usageTracker,
                     final AiMemoryService memoryService,
                     final DocumentReferences documentReferences,
                     final TabSnapshots tabSnapshots) {
        this(defaultConfigProvider, aiConfigProvider, workspaceStore, aiService, aiDao, workspaceDao, usageTracker,
                memoryService, documentReferences, tabSnapshots, new TurnEstimateCache());
    }

    @Inject
    ContextAssembler(final Provider<AskStroomAiConfig> defaultConfigProvider,
                     final Provider<AiConfig> aiConfigProvider,
                     final WorkspaceStore workspaceStore,
                     final AiService aiService,
                     final AiDao aiDao,
                     final AiWorkspaceDao workspaceDao,
                     final ContextUsageTracker usageTracker,
                     final AiMemoryService memoryService,
                     final DocumentReferences documentReferences,
                     final TabSnapshots tabSnapshots,
                     final TurnEstimateCache turnEstimateCache) {
        this.tabSnapshots = tabSnapshots;
        this.turnEstimateCache = turnEstimateCache;
        this.defaultConfigProvider = defaultConfigProvider;
        this.aiConfigProvider = aiConfigProvider;
        this.workspaceStore = workspaceStore;
        this.aiService = aiService;
        this.aiDao = aiDao;
        this.workspaceDao = workspaceDao;
        this.usageTracker = usageTracker;
        this.memoryService = memoryService;
        this.documentReferences = documentReferences;
    }

    /**
     * Selects the stored messages that are sent to the model as conversation history: questions, answers and
     * attachments, up to and including the last question (the one being answered). ERROR rows are left out, as
     * the model would read them as its own earlier replies. Anything after the last question (e.g. a partial
     * answer from an attempt that was stopped) is left out too, so the question can be answered again.
     *
     * @param history All the messages in the chat, in order.
     * @return The messages to send, in the same order.
     */
    public static List<AiChatMessage> selectHistoryForModel(final List<AiChatMessage> history) {
        int end = history.size();
        while (end > 0 && history.get(end - 1).getMessageType() != AiMessageType.USER_MESSAGE) {
            end--;
        }
        final List<AiChatMessage> upToQuestion = end == 0
                ? history
                : history.subList(0, end);
        return upToQuestion.stream()
                .filter(m -> m.getMessageType() == AiMessageType.USER_MESSAGE
                             || m.getMessageType() == AiMessageType.STEER_MESSAGE
                             || m.getMessageType() == AiMessageType.AI_RESPONSE
                             || m.getMessageType() == AiMessageType.ATTACHMENT)
                .toList();
    }

    /**
     * @param history All the messages in the chat, in order.
     * @return The chat's latest compaction that is still in use, or {@link CompactionRecord#NONE}.
     */
    public static CompactionRecord currentCompaction(final List<AiChatMessage> history) {
        return ChatCompactor.currentCompactionMessage(history)
                .map(ContextAssembler::readCompaction)
                .orElse(CompactionRecord.NONE);
    }

    /**
     * @return The compaction held by a COMPACTION_SUMMARY message, or null if it cannot be read.
     */
    static CompactionRecord readCompaction(final AiChatMessage message) {
        try {
            return JsonUtil.readValue(message.getMessage(), CompactionRecord.class);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read compaction message " + message.getId(), e);
            return null;
        }
    }

    /// Leaves out the tool guidance about a built-in tool the chat isn't offered, so the prompt never points the
    /// model at a tool it doesn't have (e.g. sequence_query for a user who can use no data source, activity_timeline
    /// for one who can use no Elastic Index, or a tool their policies don't grant).
    ///
    /// @param systemPrompt A chat's system prompt, or null.
    /// @param offered      Whether the chat is offered a built-in tool, by its name.
    /// @return The prompt without those tools' guidance; null if it was null.
    static String withoutGuidanceForToolsNotOffered(final String systemPrompt, final Predicate<String> offered) {
        String prompt = systemPrompt;
        if (prompt != null) {
            for (final Map.Entry<String, String> entry : GUIDANCE_BY_TOOL.entrySet()) {
                if (!offered.test(entry.getKey())) {
                    prompt = prompt.replace(entry.getValue(), "");
                }
            }
        }
        return prompt;
    }

    /**
     * Builds the messages to send to the model to answer the question.
     *
     * @param request       The question.
     * @param chatId        The chat.
     * @param attachmentMap The chat's attached tables that are ready, by id.
     * @param history       All the messages in the chat, in order, ending with the question.
     * @param compaction    Which earlier turns the model sees as digests or a summary.
     * @return The messages, in order.
     */
    public List<ChatMessage> assemble(final AskStroomAiRequest request,
                                      final int chatId,
                                      final Map<Integer, AiChatAttachment> attachmentMap,
                                      final List<AiChatMessage> history,
                                      final CompactionRecord compaction) {
        return assemble(request, chatId, attachmentMap, history, compaction, false);
    }

    /**
     * Builds the messages to send to the model to answer the question.
     *
     * @param request          The question.
     * @param chatId           The chat.
     * @param attachmentMap    The chat's attached tables that are ready, by id.
     * @param history          All the messages in the chat, in order, ending with the question.
     * @param compaction       Which earlier turns the model sees as digests or a summary.
     * @param tablesAsProfiles True to give the model each attached table's profile and where it is, rather than
     *                         the whole table, for a model with tools to query it.
     * @return The messages, in order.
     */
    public List<ChatMessage> assemble(final AskStroomAiRequest request,
                                      final int chatId,
                                      final Map<Integer, AiChatAttachment> attachmentMap,
                                      final List<AiChatMessage> history,
                                      final CompactionRecord compaction,
                                      final boolean tablesAsProfiles) {
        final List<ChatMessage> messages = new ArrayList<>();
        final List<AiChatMessage> relevantHistory = selectHistoryForModel(history);
        final Map<Integer, List<AiChatMessage>> toolMessagesByTurn = toolMessagesByTurn(history);

        // The tab the user attached when they asked the question, if it was shared.
        final TabSnapshots.StoredTabSnapshot tab = latestTab(chatId, history);

        // A model with tools is told how to use them well; one without is not told about tools it doesn't have.
        final String memory = memory(chatId, tablesAsProfiles);
        final String systemPrompt = (tablesAsProfiles
                ? systemPrompt() + "\n\n" + TOOL_GUIDANCE + tabGuidance(tab)
                : systemPrompt())
                + modeGuidance(chatId, tablesAsProfiles);
        messages.add(new SystemMessage(memory != null
                ? systemPrompt + "\n\n" + memory
                : systemPrompt));

        final String earlierTurns = earlierTurns(history, relevantHistory, compaction);
        if (earlierTurns != null) {
            messages.add(new UserMessage(earlierTurns));
            messages.add(new AiMessage(EARLIER_TURNS_ACK));
        }

        // The question before this one, if the model didn't finish it (see #unfinishedTurnId).
        final int unfinishedTurnId = unfinishedTurnId(history, compaction);

        // Where the lists pasted in the next question were saved, as the attachments before it say.
        final List<String> pastedPaths = new ArrayList<>();
        // The last message is the question, which is added from the request.
        for (int i = 0; i < relevantHistory.size() - 1; i++) {
            final AiChatMessage msg = relevantHistory.get(i);
            final List<String> pastedInThis;
            if (msg.getMessageType() == AiMessageType.USER_MESSAGE
                || msg.getMessageType() == AiMessageType.STEER_MESSAGE) {
                pastedInThis = List.copyOf(pastedPaths);
                pastedPaths.clear();
            } else {
                pastedInThis = List.of();
            }
            if (msg.getMessageType() == AiMessageType.ATTACHMENT) {
                if (msg.getAttachmentId() != null
                    && NullSafe.string(msg.getMessage()).startsWith(PastedLists.DESCRIPTION)) {
                    pastedPaths.add(AskStroomAIService.attachmentPath(msg.getAttachmentId()));
                }
                // Attached tables and documents are always kept, as the user attached them to be used.
                final UserMessage referenceMessage = referenceMessage(msg, attachmentMap);
                if (referenceMessage != null) {
                    messages.add(referenceMessage);
                    continue;
                }
                final UserMessage attachmentMessage = tablesAsProfiles
                        ? Objects.requireNonNullElseGet(profileMessage(chatId, msg, attachmentMap),
                                () -> attachmentMessage(msg, attachmentMap))
                        : attachmentMessage(msg, attachmentMap);
                if (attachmentMessage != null) {
                    messages.add(attachmentMessage);
                }
            } else if (!compaction.covers(msg.getTurnId())) {
                switch (msg.getMessageType()) {
                    case USER_MESSAGE -> {
                        if (msg.getTurnId() == unfinishedTurnId) {
                            // Its steps in full, with anything the user added as it worked, so the model carries
                            // on from them.
                            messages.add(new UserMessage(earlierTabNote(msg)
                                                         + SkillInvocations.expand(PastedLists.abbreviate(
                                    msg.getMessage(), pastedInThis))));
                            // In a later turn, so its steering messages' pasted lists are given as notes.
                            messages.addAll(turnSteps(history.stream()
                                    .filter(message -> message.getTurnId() == unfinishedTurnId)
                                    .toList(), true));
                            continue;
                        }
                        // Say which tools were used for the answer, so the model knows what it has already
                        // looked at.
                        final String toolLog = toolLog(toolMessagesByTurn.get(msg.getTurnId()));
                        // A long list pasted in it is in its attachment, so given as a note of where.
                        final String asked = SkillInvocations.expand(PastedLists.abbreviate(msg.getMessage(),
                                pastedInThis));
                        messages.add(new UserMessage(earlierTabNote(msg) + (toolLog != null
                                ? asked + "\n\n[" + toolLog + "]"
                                : asked)));
                    }
                    case STEER_MESSAGE -> {
                        // An unfinished turn's are given with its steps.
                        if (msg.getTurnId() != unfinishedTurnId) {
                            messages.add(new UserMessage(McpAgentChat.STEER_PREFIX
                                                         + PastedLists.abbreviate(msg.getMessage(), pastedInThis)));
                        }
                    }
                    case AI_RESPONSE -> messages.add(new AiMessage(msg.getMessage()));
                    default -> LOGGER.debug(() -> "Not sending message of type " + msg.getMessageType());
                }
            }
        }

        // Only the latest question is given its tab in full; earlier ones say where theirs is.
        // A skill run by name with the chat's slash command is given as the request to read and run it.
        final String asked = SkillInvocations.expand(request.getMessage());
        final String question = unfinishedTurnId > 0
                ? asked + "\n\n" + UNFINISHED_TURN_NOTE
                : asked;
        messages.add(new UserMessage(tab != null
                ? question + "\n\n" + tabSnapshots.note(chatId, tab)
                : question + detachedTabNote(chatId)));
        // A run carrying on with the question (e.g. after the user approved tool calls) picks up where it was.
        messages.addAll(currentTurn(history));
        return messages;
    }

    /**
     * @param history All the messages in the chat, in order.
     * @return What has happened so far in answering the latest question: the tool calls that have results, and
     * anything the user added, in order. Calls made together, with what the model said as it made them, are given
     * as one step, as the model made them, so it can carry on where it was. Calls without results (waiting for
     * approval) are left to the agent loop.
     */
    static List<ChatMessage> currentTurn(final List<AiChatMessage> history) {
        int question = history.size() - 1;
        while (question >= 0 && history.get(question).getMessageType() != AiMessageType.USER_MESSAGE) {
            question--;
        }
        if (question < 0) {
            return new ArrayList<>();
        }
        return turnSteps(history.subList(question + 1, history.size()), false);
    }

    /// @param history    All the messages in the chat, in order, ending with the question being answered.
    /// @param compaction Which earlier turns the model sees as digests or a summary.
    /// @return The turn id of the question before the one being answered if the model didn't finish it, or 0. It
    /// didn't if its last reply only said what it would do next ([UnfinishedReplies]), or it stopped at the step
    /// limit. The user then says to carry on (seen: "go"), and given only the tools it used, the model worked
    /// everything out again.
    static int unfinishedTurnId(final List<AiChatMessage> history, final CompactionRecord compaction) {
        final List<AiChatMessage> questions = history.stream()
                .filter(message -> message.getMessageType() == AiMessageType.USER_MESSAGE)
                .toList();
        if (questions.size() < 2) {
            return 0;
        }
        final int turnId = questions.get(questions.size() - 2).getTurnId();
        if (compaction.covers(turnId)) {
            return 0;
        }
        final List<AiChatMessage> turn = history.stream()
                .filter(message -> message.getTurnId() == turnId)
                .toList();
        final boolean atStepLimit = turn.stream()
                .anyMatch(message -> message.getMessageType() == AiMessageType.WARNING
                                     && NullSafe.string(message.getMessage())
                                             .endsWith(McpAgentChat.STEP_LIMIT_WARNING_END));
        final boolean announced = turn.reversed().stream()
                .filter(message -> message.getMessageType() == AiMessageType.AI_RESPONSE)
                .findFirst()
                .map(message -> UnfinishedReplies.announcesMoreWork(message.getMessage()))
                .orElse(false);
        return atStepLimit || announced
                ? turnId
                : 0;
    }

    /// @param turn      The messages of a turn, in order.
    /// @param laterTurn True if the turn is an earlier one being carried on, whose steering messages' pasted lists
    ///                  are given as notes of where they were saved ([PastedLists#abbreviate]); false for the turn
    ///                  being answered, whose are given in full.
    /// @return The turn's tool calls that have results, and anything the user added, in order, for the model.
    /// Calls made together, with what the model said as it made them, are given as one step.
    private static List<ChatMessage> turnSteps(final List<AiChatMessage> turn, final boolean laterTurn) {
        // Where the lists pasted in the next steering message were saved.
        final List<String> pastedPaths = new ArrayList<>();
        final List<ChatMessage> messages = new ArrayList<>();
        final Map<String, ToolResultRecord> results = new HashMap<>();
        for (final AiChatMessage message : turn) {
            if (message.getMessageType() == AiMessageType.TOOL_RESULT) {
                final ToolResultRecord result = readRecord(message, ToolResultRecord.class);
                if (result != null) {
                    results.put(result.callId(), result);
                }
            }
        }
        final Step step = new Step(messages);
        for (final AiChatMessage message : turn) {
            switch (message.getMessageType()) {
                case STEER_MESSAGE -> {
                    step.end();
                    messages.add(new UserMessage(McpAgentChat.steerText(message, laterTurn
                            ? PastedLists.abbreviate(message.getMessage(), pastedPaths)
                            : message.getMessage())));
                    pastedPaths.clear();
                }
                case ATTACHMENT -> {
                    // A list pasted in a message that steered the run, saved before it.
                    if (message.getAttachmentId() != null
                        && NullSafe.string(message.getMessage()).startsWith(PastedLists.DESCRIPTION)) {
                        pastedPaths.add(AskStroomAIService.attachmentPath(message.getAttachmentId()));
                        step.end();
                        messages.add(new UserMessage(McpAgentChat.ATTACHED_WHILE_WORKING + PastedLists.savedNote(
                                message.getMessage(), AskStroomAIService.attachmentPath(message.getAttachmentId()))));
                    }
                }
                case TOOL_CALL -> {
                    final ToolCallRecord call = readRecord(message, ToolCallRecord.class);
                    final ToolResultRecord result = NullSafe.get(call, ToolCallRecord::callId, results::get);
                    if (result != null) {
                        step.add(call, result);
                    }
                }
                default -> {
                    // Nothing else is sent.
                }
            }
        }
        step.end();
        return messages;
    }

    private static <T> T readRecord(final AiChatMessage message, final Class<T> type) {
        try {
            return JsonUtil.readValue(message.getMessage(), type);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read message " + message.getId(), e);
            return null;
        }
    }

    /**
     * @return The text standing in for the compacted turns, or null if no turns are compacted.
     */
    private String earlierTurns(final List<AiChatMessage> history,
                                final List<AiChatMessage> relevantHistory,
                                final CompactionRecord compaction) {
        if (compaction.digestsUpToTurnId() <= 0) {
            return null;
        }
        return earlierTurns(relevantHistory, compaction, TurnDigests.digests(history, digestMaxRows())::get);
    }

    /// @param relevantHistory The messages sent to the model ([#selectHistoryForModel]).
    /// @param compaction      Which earlier turns the model sees as digests or a summary.
    /// @param digests         The digest of a turn, by its id: asked only of the turns given as digests.
    /// @return The text standing in for the compacted turns, or null if no turns are compacted.
    private static String earlierTurns(final List<AiChatMessage> relevantHistory,
                                       final CompactionRecord compaction,
                                       final IntFunction<String> digests) {
        if (compaction.digestsUpToTurnId() <= 0) {
            return null;
        }
        final StringBuilder sb = new StringBuilder(EARLIER_TURNS_INTRO).append("\n\n");
        if (compaction.summaryUpToTurnId() > 0) {
            sb.append("Summary of the turns up to turn ").append(compaction.summaryUpToTurnId()).append(":\n")
                    .append(NullSafe.nonBlankStringElse(compaction.summary(),
                            "(No summary: these turns were dropped to save space. Use search_history to find "
                            + "anything from them.)"))
                    .append("\n\n");
        }
        relevantHistory.stream()
                .filter(m -> m.getMessageType() == AiMessageType.USER_MESSAGE)
                .mapToInt(AiChatMessage::getTurnId)
                .filter(turnId -> turnId > compaction.summaryUpToTurnId() && compaction.covers(turnId))
                .forEach(turnId -> sb.append(digests.apply(turnId)).append("\n\n"));
        return sb.toString().strip();
    }

    /// The chat so far, as the model sees it after compaction (a summary and digests of earlier turns, then later
    /// questions and answers in full), for prompts that need to know what has been discussed, such as the
    /// prompts that analyse a large table in batches. The current question is left out, as those prompts give it
    /// separately. The most recent turns are kept when it is too long.
    ///
    /// @param chatId    The chat.
    /// @param maxTokens The most it may take, roughly.
    /// @return The chat so far, or an empty string if there is nothing before the question.
    public String conversationContext(final int chatId, final int maxTokens) {
        final List<AiChatMessage> history = aiService.getMessages(chatId);
        final CompactionRecord compaction = currentCompaction(history);
        final List<AiChatMessage> relevantHistory = selectHistoryForModel(history);

        // Later turns in full, newest first, until the budget is used.
        final List<String> recent = new ArrayList<>();
        int tokens = 0;
        for (int i = relevantHistory.size() - 2; i >= 0; i--) {
            final AiChatMessage msg = relevantHistory.get(i);
            if (compaction.covers(msg.getTurnId())) {
                break;
            }
            final String line = switch (msg.getMessageType()) {
                case USER_MESSAGE, STEER_MESSAGE -> "User: " + msg.getMessage();
                case AI_RESPONSE -> "AI: " + msg.getMessage();
                default -> null;
            };
            if (line == null) {
                continue;
            }
            final int lineTokens = ESTIMATOR.estimateTokenCountInText(line);
            if (tokens + lineTokens > maxTokens) {
                break;
            }
            recent.addFirst(line);
            tokens += lineTokens;
        }

        // Earlier turns as the model sees them, if there is room.
        final String earlier = earlierTurns(history, relevantHistory, compaction);
        final StringBuilder sb = new StringBuilder();
        if (earlier != null && tokens + ESTIMATOR.estimateTokenCountInText(earlier) <= maxTokens) {
            sb.append(earlier).append("\n\n");
        }
        sb.append(String.join("\n", recent));
        return sb.toString().strip();
    }

    /**
     * @return For a model with tools, the attached table: a small one (see {@link #MAX_FULL_TABLE_ROWS} and
     * {@link #MAX_FULL_TABLE_CHARS}) in full with where it is in the workspace; a larger one as a short stub of
     * what it is, where the whole table is in the workspace, and its profile. Null if a larger one has no profile
     * (e.g. it was attached before tables were profiled).
     */
    private UserMessage profileMessage(final int chatId,
                                       final AiChatMessage msg,
                                       final Map<Integer, AiChatAttachment> attachmentMap) {
        final AiChatAttachment attachment = NullSafe.get(msg.getAttachmentId(), attachmentMap::get);
        if (attachment == null) {
            return null;
        }
        final String tablePath = AskStroomAIService.attachmentPath(attachment.getId());
        final String smallTable;
        try {
            smallTable = workspaceStore != null
                    ? smallTable(workspaceStore.localFile(attachment.getId()))
                    : null;
        } catch (final WorkspaceFileUnavailableException e) {
            return unavailableNote(attachment.getDescription(), e.getMessage());
        }
        if (smallTable != null) {
            final String header = smallTable.lines().findFirst().orElse("");
            return new UserMessage("[Attached table: " + NullSafe.nonBlankStringElse(attachment.getDescription(),
                    "Attachment " + attachment.getId()) + ". The whole table is below, and is the workspace file "
                                   + tablePath + ". Work out figures (counts, sums, etc.) from that file with the "
                                   + "table tool, not by counting or adding up the rows yourself."
                                   + eventsNote(header) + "]\n"
                                   + smallTable);
        }
        final Integer profileId = workspaceDao.findFile(chatId, AskStroomAIService.profilePath(attachment.getId()))
                .orElse(null);
        if (profileId == null) {
            return null;
        }
        try {
            final String profile = Files.readString(workspaceStore.localFile(profileId), StandardCharsets.UTF_8);
            return new UserMessage("[Attached table: " + NullSafe.nonBlankStringElse(attachment.getDescription(),
                    "Attachment " + attachment.getId()) + ". The whole table is the workspace file " + tablePath
                                   + "; its profile is below. Work out figures from it with the table tool (or "
                                   + "summarise_column for free text), not by guessing from the profile."
                                   + eventsNote(profile) + pastedNote(attachment) + "]\n"
                                   + profile);
        } catch (final WorkspaceFileUnavailableException e) {
            return unavailableNote(attachment.getDescription(), e.getMessage());
        } catch (final IOException e) {
            LOGGER.warn(() -> "Failed to read the profile of attachment " + attachment.getId(), e);
            return null;
        }
    }

    /// @param tableFile An attached table's markdown file: a header line, its separator, then a line for each row.
    /// @return The whole table, if it is small enough for a model with tools to be given it in full (at most
    /// [#MAX_FULL_TABLE_ROWS] rows and [#MAX_FULL_TABLE_CHARS] characters); otherwise, or if it cannot be read,
    /// null.
    static String smallTable(final Path tableFile) {
        try {
            // A file of more bytes than this has more characters than are allowed, however they are encoded.
            if (tableFile == null
                || !Files.exists(tableFile)
                || Files.size(tableFile) > (long) MAX_FULL_TABLE_CHARS * 4) {
                return null;
            }
            final String table = Files.readString(tableFile, StandardCharsets.UTF_8);
            if (table.isBlank() || table.length() > MAX_FULL_TABLE_CHARS) {
                return null;
            }
            // The first two lines are the header and its separator.
            final long rows = table.lines().skip(2).filter(line -> !line.isEmpty()).count();
            return rows <= MAX_FULL_TABLE_ROWS
                    ? table
                    : null;
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> "Unable to read attached table " + tableFile + ": " + e.getMessage(), e);
            return null;
        }
    }

    /// @param tableBytes The size of an attached table's file, in bytes.
    /// @param rowCount   How many rows it has, or null if not known.
    /// @return Whether a model with tools is likely to be given the table in full (see [#smallTable]), for
    /// estimating what a chat uses without reading the table. A table whose row count is not known is taken to be
    /// given in full if its size allows.
    static boolean likelyGivenInFull(final long tableBytes, final Integer rowCount) {
        return tableBytes <= MAX_FULL_TABLE_CHARS
               && (rowCount == null || rowCount <= MAX_FULL_TABLE_ROWS);
    }

    /// @param attachment An attached table.
    /// @return For a list the user pasted in their message ([PastedLists]), a note that it is that list, to join
    /// with rather than copy into a query; otherwise an empty string.
    static String pastedNote(final AiChatAttachment attachment) {
        return NullSafe.string(attachment.getDescription()).startsWith(PastedLists.DESCRIPTION)
                ? " It is a list the user pasted in their message, saved by Stroom: join with it (the table tool's "
                  + "join; keep: unmatched for values with no match) rather than copying its values into a query."
                : "";
    }

    /// @return A note that the rows' source events can be looked into, if the table has their ids (its profile
    /// names its columns), or an empty string.
    static String eventsNote(final String profile) {
        return profile.contains("StreamId") && profile.contains("EventId")
                ? " Its StreamId and EventId columns identify the event behind each row: to look into the events "
                  + "themselves (e.g. a value by XPath, or text not in the table), use fetch_events, then "
                  + "search_events."
                : "";
    }

    private UserMessage attachmentMessage(final AiChatMessage msg,
                                          final Map<Integer, AiChatAttachment> attachmentMap) {
        final Integer attachmentId = msg.getAttachmentId();
        final AiChatAttachment attachment = attachmentId != null
                ? attachmentMap.get(attachmentId)
                : null;
        if (attachment == null) {
            if (attachmentId == null) {
                return null;
            }
            // Say if it has gone, so the model does not guess what it held.
            return workspaceDao.getFileInfo(attachmentId)
                    .filter(info -> info.status() == AiAttachmentStatus.UNAVAILABLE)
                    .map(info -> unavailableNote(msg.getMessage(), info.errorMessage()))
                    .orElse(null);
        }
        final Path mdFile;
        try {
            mdFile = workspaceStore.localFile(attachment.getId());
        } catch (final WorkspaceFileUnavailableException e) {
            return unavailableNote(attachment.getDescription(), e.getMessage());
        }
        if (!Files.exists(mdFile)) {
            return null;
        }
        try {
            // A model without tools is only given so many rows, as all of them go in the prompt.
            final int maxRows = maxRowsWithoutTools();
            final StringBuilder markdown = new StringBuilder();
            int rows = 0;
            boolean capped = false;
            try (final BufferedReader reader = Files.newBufferedReader(mdFile, StandardCharsets.UTF_8)) {
                String line;
                int lineNo = 0;
                while ((line = reader.readLine()) != null) {
                    // The first two lines are the header and its separator.
                    if (lineNo++ >= 2 && !line.isEmpty()) {
                        if (rows >= maxRows) {
                            capped = true;
                            break;
                        }
                        rows++;
                    }
                    markdown.append(line).append('\n');
                }
            }
            final StringBuilder tagged = new StringBuilder()
                    .append("[Attached Table: ")
                    .append(NullSafe.nonBlankStringElse(attachment.getDescription(),
                            "Attachment " + attachment.getId()));
            if (attachment.getRowCount() != null) {
                tagged.append(" (").append(attachment.getRowCount()).append(" rows)");
            }
            if (attachment.isTruncated()) {
                tagged.append(" TRUNCATED");
            }
            if (capped) {
                tagged.append(" Only the first ").append(maxRows).append(" rows are given here, so findings "
                                                                          + "cover those rows only.");
            }
            tagged.append("]\n").append(markdown);
            return new UserMessage(tagged.toString());
        } catch (final IOException e) {
            LOGGER.warn(() -> "Failed to read attachment file: " + mdFile, e);
            return null;
        }
    }

    /// @return The note about a document attached to the chat as a reference, or null if the message is not of
    /// one.
    private UserMessage referenceMessage(final AiChatMessage msg,
                                         final Map<Integer, AiChatAttachment> attachmentMap) {
        final AiChatAttachment attachment = NullSafe.get(msg.getAttachmentId(), attachmentMap::get);
        if (attachment == null || attachment.getAttachmentType() != AiAttachmentType.DOCUMENT) {
            return null;
        }
        // Without a way to check the user can still view it, the model is told nothing about what it was.
        return documentReferences != null
                ? documentReferences.note(attachment)
                : DocumentReferences.unavailableNote(attachment.getDescription());
    }

    /// @return For a question sent without a tab, after a blank line, which tab was attached to an earlier one and
    /// that it isn't attached now (seen in testing: the model took an earlier tab's files to be the dashboard as it
    /// is, and only found the tab wasn't attached when its change was refused); otherwise an empty string.
    private String detachedTabNote(final int chatId) {
        if (tabSnapshots == null || !tabSnapshots.isEnabled()) {
            return "";
        }
        return tabSnapshots.latestOfType(chatId, Set.of())
                .map(earlier -> "\n\n" + TabSnapshots.detachedNote(earlier))
                .orElse("");
    }

    /// @return The snapshot of the tab the user attached sent with the latest question, or null if none was, it can no
    /// longer be used, or tabs aren't shared.
    private TabSnapshots.StoredTabSnapshot latestTab(final int chatId, final List<AiChatMessage> history) {
        if (tabSnapshots == null || !tabSnapshots.isEnabled()) {
            return null;
        }
        return history.reversed().stream()
                .filter(message -> message.getMessageType() == AiMessageType.USER_MESSAGE)
                .findFirst()
                .map(AiChatMessage::getAttachmentId)
                .flatMap(tabSnapshots::read)
                .orElse(null);
    }

    /// @param tab The snapshot of the tab the user attached sent with the question, or null.
    /// @return The guidance for the kind of tab it is, after a blank line, or an empty string if there is none.
    static String tabGuidance(final TabSnapshots.StoredTabSnapshot tab) {
        if (tab != null && tab.stepping() != null) {
            return "\n\n" + STEPPING_GUIDANCE;
        }
        final String type = NullSafe.get(tab, TabSnapshots.StoredTabSnapshot::docRef, DocRef::getType);
        if (QueryDoc.TYPE.equals(type)) {
            return "\n\n" + QUERY_GUIDANCE;
        }
        return DashboardDoc.TYPE.equals(type)
                ? "\n\n" + DASHBOARD_GUIDANCE
                : "";
    }

    /// @return For an earlier question sent with the tab the user attached, a short note of where the snapshot of it
    /// is, before the question; otherwise an empty string.
    private String earlierTabNote(final AiChatMessage question) {
        if (tabSnapshots == null || question.getAttachmentId() == null || workspaceDao == null) {
            return "";
        }
        return workspaceDao.getFileInfo(question.getAttachmentId())
                .map(AiWorkspaceDao.FileInfo::path)
                .filter(path -> path.startsWith("/tabs/"))
                .map(path -> "[Asked with a tab attached; its snapshot is in "
                             + path.substring(0, path.lastIndexOf('/') + 1) + "]\n")
                .orElse("");
    }

    static UserMessage unavailableNote(final String description, final String reason) {
        return new UserMessage("[The attached table '" + NullSafe.nonBlankStringElse(description, "?")
                               + "' is no longer available (" + NullSafe.nonBlankStringElse(reason, "removed")
                               + "). Do not guess what it held; if you need it, ask the user to attach it again.]");
    }

    /**
     * Estimates how many tokens a request would use, for deciding whether the chat needs compacting: corrected by
     * how far off the estimate was for the chat's last measured model call, or, until a call has been measured,
     * erring on the large side as the agent loop does ({@link ContextUsageTracker#UNMEASURED_SAFETY_FACTOR}), so
     * the chat is compacted before the run would have to shorten its own steps.
     *
     * @param chatId   The chat.
     * @param messages The messages that would be sent.
     * @return The estimate, including the tool definitions offered in the chat's last call.
     */
    public long estimateTokens(final int chatId, final List<ChatMessage> messages) {
        final long estimate = ESTIMATOR.estimateTokenCountInMessages(messages)
                              + usageTracker.getToolDefinitionTokens(chatId);
        return Math.round(estimate * usageTracker.getCorrection(chatId)
                .orElse(ContextUsageTracker.UNMEASURED_SAFETY_FACTOR));
    }

    // Roughly how many bytes of an attached table a model with tools is sent: a small table in full (see
    // #profileMessage), a larger one as its profile, or the table itself if it has no profile.
    private long attachmentBytes(final int chatId, final int attachmentId) {
        final long tableBytes = workspaceDao.getSize(attachmentId);
        final Integer rowCount = aiService.getAttachment(attachmentId)
                .map(AiChatAttachment::getRowCount)
                .orElse(null);
        if (likelyGivenInFull(tableBytes, rowCount)) {
            return tableBytes;
        }
        return workspaceDao.findFile(chatId, AskStroomAIService.profilePath(attachmentId))
                .map(workspaceDao::getSize)
                .orElse(tableBytes);
    }

    /**
     * Estimates how much of the model's context window the chat would use if a question were asked now, using
     * the same rules as {@link #assemble}, and corrected by how far off the estimate was for the chat's last
     * measured model call.
     *
     * @param chatId The chat.
     * @return The estimate, with where the tokens go.
     */
    public AiContextUsage estimateUsage(final int chatId) {
        // Run on every poll of a chat while a run works on it, so the messages are read without their text, and
        // only the text the estimate can't do without is read: the compaction in use, the digests of the turns it
        // covers, and (once per turn, see TurnEstimateCache) an answered turn's tool calls and results. Reading
        // every message in full ran a node out of memory (2026-12-09).
        final List<AiChatMessage> history = aiDao.getMessageHeads(chatId);
        final CompactionRecord compaction = currentCompaction(chatId, history);
        final List<AiChatMessage> relevantHistory = selectHistoryForModel(history);
        final Map<String, Long> parts = new LinkedHashMap<>();
        parts.put(PART_SYSTEM_PROMPT, (long) ESTIMATOR.estimateTokenCountInText(systemPrompt() + TOOL_GUIDANCE));
        parts.put(PART_TOOL_DEFINITIONS, (long) usageTracker.getToolDefinitionTokens(chatId));
        parts.put(PART_SERVER_INSTRUCTIONS, (long) usageTracker.getServerInstructionTokens(chatId));
        parts.put(PART_MEMORY, (long) ESTIMATOR.estimateTokenCountInText(NullSafe.string(memory(chatId))));
        final Map<Integer, List<AiChatMessage>> byTurn = TurnDigests.byTurn(history);
        parts.put(PART_EARLIER_TURNS, (long) ESTIMATOR.estimateTokenCountInText(
                NullSafe.string(earlierTurns(relevantHistory, compaction,
                        turnId -> digestOf(chatId, turnId, byTurn.get(turnId))))));

        final Map<Integer, List<AiChatMessage>> toolMessagesByTurn = toolMessagesByTurn(history);
        final int latestTurn = history.stream().mapToInt(AiChatMessage::getTurnId).max().orElse(0);
        // A question being answered has its calls sent in full; an answered one, as a one-line record of each.
        final boolean latestAnswered = history.stream()
                .anyMatch(m -> m.getTurnId() == latestTurn && m.getMessageType() == AiMessageType.AI_RESPONSE);
        final int turnBeingAnswered = latestAnswered
                ? 0
                : latestTurn;
        long conversation = 0;
        long attachments = 0;
        for (final AiChatMessage message : relevantHistory) {
            if (message.getMessageType() == AiMessageType.ATTACHMENT && message.getAttachmentId() != null) {
                attachments += attachmentBytes(chatId, message.getAttachmentId()) / 4;
            } else if (!compaction.covers(message.getTurnId())) {
                conversation += tokens(message);
                // The calls of the question being answered are counted in full below, not as the one-line record
                // an answered question is sent with.
                if (message.getMessageType() == AiMessageType.USER_MESSAGE
                    && message.getTurnId() != turnBeingAnswered) {
                    conversation += toolLogTokens(chatId, message.getTurnId(),
                            toolMessagesByTurn.get(message.getTurnId()));
                }
            }
        }
        parts.put(PART_CONVERSATION, conversation);
        parts.put(PART_ATTACHMENTS, attachments);

        // The tool calls of the latest turn are sent in full while a run works on it.
        final long storedToolResults = NullSafe.list(toolMessagesByTurn.get(turnBeingAnswered)).stream()
                .mapToLong(ContextAssembler::tokens)
                .sum();
        parts.put(PART_TOOL_RESULTS, storedToolResults);

        final long estimate = parts.values().stream().mapToLong(Long::longValue).sum();
        final Optional<Double> correction = usageTracker.getCorrection(chatId);
        final int contextWindow = NullSafe.getOrElse(
                aiDao.getUsage(chatId), ChatUsage::contextWindowTokens, 0);
        final int compactAtPercent = NullSafe.getOrElse(aiConfigProvider.get(),
                AiConfig::getCompaction,
                AiCompactionConfig::getThresholdPercent,
                0);

        // While a question is being answered, the run sends less than the chat holds once it has shortened its
        // steps to fit, so what the model reported for its latest call is the truer figure: that, and what has
        // been added since.
        final Optional<Long> measured = measuredForLatestTurn(chatId, history, toolMessagesByTurn.get(latestTurn));
        final Map<String, Long> largestTools = usageTracker.getLargestTools(chatId);
        if (measured.isPresent()) {
            final long used = contextWindow > 0
                    ? Math.min(measured.get(), contextWindow)
                    : measured.get();
            final int shortened = usageTracker.getShortenedParts(chatId);
            // Once the run has shortened its steps, they are shown as it last sent them, with what they take as
            // stored given separately.
            final Optional<Long> sent = usageTracker.getSentStepTokens(chatId)
                    .filter(tokens -> shortened > 0 && tokens < storedToolResults);
            sent.ifPresent(tokens -> parts.put(PART_TOOL_RESULTS, tokens));
            return new AiContextUsage(contextWindow, used, false, parts, compactAtPercent, shortened,
                    sent.isPresent()
                            ? storedToolResults
                            : 0L,
                    largestTools);
        }
        final long used = correction
                .map(factor -> Math.round(estimate * factor))
                .orElse(estimate);
        return new AiContextUsage(contextWindow, used, correction.isEmpty(), parts, compactAtPercent, 0, 0L,
                largestTools);
    }

    /// @param history          All the chat's messages, in order.
    /// @param latestToolMessages The tool calls and results of the latest turn.
    /// @return If the latest question is still being answered and the model reported the size of a call made for
    /// it: that size, and an estimate of the tool calls and results stored since, which the next call will add.
    private Optional<Long> measuredForLatestTurn(final int chatId,
                                                 final List<AiChatMessage> history,
                                                 final List<AiChatMessage> latestToolMessages) {
        AiChatMessage question = null;
        for (int i = history.size() - 1; i >= 0 && question == null; i--) {
            final AiChatMessage message = history.get(i);
            if (message.getMessageType() == AiMessageType.AI_RESPONSE) {
                // Answered: the next question is assembled from the stored chat, which the estimate covers.
                return Optional.empty();
            }
            if (message.getMessageType() == AiMessageType.USER_MESSAGE) {
                question = message;
            }
        }
        if (question == null) {
            return Optional.empty();
        }
        final long askedMs = question.getCreateTimeMs();
        return usageTracker.getLastCall(chatId)
                .filter(call -> call.timeMs() >= askedMs)
                .map(call -> call.inputTokens() + NullSafe.list(latestToolMessages).stream()
                        .filter(message -> message.getCreateTimeMs() > call.timeMs())
                        .mapToLong(ContextAssembler::tokens)
                        .sum());
    }

    /// @param chatId  The chat.
    /// @param history The chat's messages, in order, without their text ([AiDao#getMessageHeads(int)]).
    /// @return The chat's latest compaction that is still in use, or [CompactionRecord#NONE], as
    /// [#currentCompaction(List)] gives it, reading only the text of compactions, newest first.
    private CompactionRecord currentCompaction(final int chatId, final List<AiChatMessage> history) {
        for (final AiChatMessage head : history.reversed()) {
            if (head.getMessageType() == AiMessageType.COMPACTION_SUMMARY) {
                final CompactionRecord record = aiDao.getMessagesById(chatId, List.of(head.getId())).stream()
                        .findFirst()
                        .map(ContextAssembler::readCompaction)
                        .orElse(null);
                if (record != null && !record.stale()) {
                    return record;
                }
            }
        }
        return CompactionRecord.NONE;
    }

    /// @param chatId    The chat.
    /// @param turnId    A turn given as a digest.
    /// @param turnHeads The turn's messages, without their text.
    /// @return The turn's digest, as [TurnDigests#digests] gives it: its latest stored digest, or one built from
    /// its messages if none is stored. Kept, so it is read once.
    private String digestOf(final int chatId, final int turnId, final List<AiChatMessage> turnHeads) {
        final int maxRows = digestMaxRows();
        return turnEstimateCache.digest(chatId, turnId, maxRows, turnHeads, () -> {
            final Optional<AiChatMessage> stored = turnHeads.reversed().stream()
                    .filter(m -> m.getMessageType() == AiMessageType.TURN_DIGEST)
                    .findFirst();
            if (stored.isPresent()) {
                return aiDao.getMessagesById(chatId, List.of(stored.get().getId())).stream()
                        .findFirst()
                        .map(AiChatMessage::getMessage)
                        .orElse("");
            }
            return TurnDigests.build(turnId, aiDao.getMessagesById(chatId, turnHeads.stream()
                    .map(AiChatMessage::getId)
                    .toList()), maxRows);
        });
    }

    /// @param chatId        The chat.
    /// @param turnId        An answered turn.
    /// @param toolMessages  The turn's TOOL_CALL and TOOL_RESULT messages, without their text, or null.
    /// @return The tokens of the one-line record of each call the turn is sent with ([#toolLog]). Kept, so the
    /// turn's calls and results are read once.
    private long toolLogTokens(final int chatId, final int turnId, final List<AiChatMessage> toolMessages) {
        if (NullSafe.isEmptyCollection(toolMessages)) {
            return 0;
        }
        return turnEstimateCache.toolLogTokens(chatId, turnId, toolMessages, () ->
                ESTIMATOR.estimateTokenCountInText(NullSafe.string(toolLog(aiDao.getMessagesById(chatId,
                        toolMessages.stream()
                                .map(AiChatMessage::getId)
                                .toList())))));
    }

    /// Forgets what the usage estimate keeps of a turn, as one of its messages has changed.
    ///
    /// @param chatId The chat.
    /// @param turnId The turn.
    public void forgetTurn(final int chatId, final int turnId) {
        turnEstimateCache.forgetTurn(chatId, turnId);
    }

    private String systemPrompt() {
        return NullSafe.getOrElse(
                defaultConfigProvider.get(),
                AskStroomAiConfig::getChatSystemPrompt,
                AskStroomAiConfig.DEFAULT_CHAT_SYSTEM_PROMPT);
    }

    /**
     * @return What the agent is told about memory, and the memory it starts with, or null if memory cannot be
     * read (the question is answered without it).
     */
    // What the model is told about the chat's mode. A model without tools is told nothing in Agent mode, as it
    // has nothing to change things with.
    private String modeGuidance(final int chatId, final boolean hasTools) {
        final AiAgentMode mode = aiDao == null
                ? null
                : aiDao.getAgentMode(chatId);
        if (mode == AiAgentMode.ASK) {
            return "\n\n" + ASK_GUIDANCE;
        } else if (mode == AiAgentMode.PLAN) {
            return "\n\n" + PLAN_GUIDANCE;
        }
        return hasTools
                ? "\n\n" + AGENT_GUIDANCE
                : "";
    }

    private int maxRowsWithoutTools() {
        return NullSafe.getOrElse(defaultConfigProvider.get(),
                AskStroomAiConfig::getTableAnalysis,
                TableAnalysisConfig::getMaxRowsWithoutTools,
                TableAnalysisConfig.DEFAULT_MAX_ROWS_WITHOUT_TOOLS);
    }

    private String memory(final int chatId) {
        return memory(chatId, true);
    }

    private String memory(final int chatId, final boolean withTools) {
        if (memoryService == null) {
            return null;
        }
        try {
            return memoryService.preload(chatId, withTools);
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> "Unable to load memory for chatId=" + chatId + ": " + e.getMessage(), e);
            return null;
        }
    }

    private int digestMaxRows() {
        return NullSafe.getOrElse(aiConfigProvider.get(),
                AiConfig::getCompaction,
                AiCompactionConfig::getDigestMaxResultRows,
                AiCompactionConfig.DEFAULT_DIGEST_MAX_RESULT_ROWS);
    }

    private static long tokens(final AiChatMessage message) {
        return message.getTokenCount() != null
                ? message.getTokenCount()
                : ESTIMATOR.estimateTokenCountInText(NullSafe.string(message.getMessage()));
    }

    private static Map<Integer, List<AiChatMessage>> toolMessagesByTurn(final List<AiChatMessage> history) {
        final Map<Integer, List<AiChatMessage>> byTurn = new LinkedHashMap<>();
        for (final AiChatMessage message : history) {
            if (message.getMessageType() == AiMessageType.TOOL_CALL
                || message.getMessageType() == AiMessageType.TOOL_RESULT) {
                byTurn.computeIfAbsent(message.getTurnId(), k -> new ArrayList<>()).add(message);
            }
        }
        return byTurn;
    }

    /// @param toolMessages The TOOL_CALL and TOOL_RESULT messages of a turn, in order, or null.
    /// @return A short record of the tools used in the turn, one line per call, or null if none were.
    static String toolLog(final List<AiChatMessage> toolMessages) {
        if (NullSafe.isEmptyCollection(toolMessages)) {
            return null;
        }
        final Map<String, ToolResultRecord> results = new HashMap<>();
        final List<ToolCallRecord> calls = new ArrayList<>();
        for (final AiChatMessage message : toolMessages) {
            try {
                if (message.getMessageType() == AiMessageType.TOOL_CALL) {
                    calls.add(JsonUtil.readValue(message.getMessage(), ToolCallRecord.class));
                } else {
                    final ToolResultRecord result = JsonUtil.readValue(message.getMessage(), ToolResultRecord.class);
                    results.put(result.callId(), result);
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> "Unable to read tool message " + message.getId(), e);
            }
        }
        if (calls.isEmpty()) {
            return null;
        }
        final StringBuilder sb = new StringBuilder("Tools you used to answer this:");
        for (final ToolCallRecord call : calls) {
            sb.append("\n- ").append(call.tool()).append('(')
                    .append(TurnDigests.arguments(call.arguments(), TOOL_LOG_ARGS_LIMIT)).append(')');
            final ToolResultRecord result = results.get(call.callId());
            if (result != null) {
                sb.append(" -> ");
                if (result.path() != null) {
                    sb.append("result saved to ").append(result.path());
                } else {
                    sb.append(TurnDigests.oneLine(result.text(), TOOL_LOG_RESULT_LIMIT));
                }
            }
        }
        return sb.toString();
    }


    // --------------------------------------------------------------------------------


    /// Gathers the calls of one of the model's steps (calls made together, with the same thing said), to add them
    /// to the messages as the model made them: what it said with all its calls, then their results.
    private static final class Step {

        private final List<ChatMessage> messages;
        private final List<ToolExecutionRequest> requests = new ArrayList<>();
        private final List<String> results = new ArrayList<>();
        private String rationale;

        private Step(final List<ChatMessage> messages) {
            this.messages = messages;
        }

        void add(final ToolCallRecord call, final ToolResultRecord result) {
            if (!requests.isEmpty() && !Objects.equals(rationale, call.rationale())) {
                end();
            }
            rationale = call.rationale();
            requests.add(ToolExecutionRequest.builder()
                    .id(call.callId())
                    .name(call.tool())
                    .arguments(call.arguments())
                    .build());
            // A table the chat showed the user isn't the model's to repeat (ToolOutputs.forModel).
            results.add(ToolOutputs.forModel(NullSafe.string(result.text())));
        }

        void end() {
            if (requests.isEmpty()) {
                return;
            }
            messages.add(NullSafe.isNonBlankString(rationale)
                    ? AiMessage.from(rationale, List.copyOf(requests))
                    : AiMessage.from(List.copyOf(requests)));
            for (int i = 0; i < requests.size(); i++) {
                messages.add(ToolExecutionResultMessage.from(requests.get(i), results.get(i)));
            }
            requests.clear();
            results.clear();
            rationale = null;
        }
    }
}
