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

import stroom.util.shared.AbstractConfig;
import stroom.util.shared.IsStroomConfig;
import stroom.util.time.StroomDuration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// Limits on the files in 'Ask Stroom AI' chat workspaces, and on the tools that work on them.
@JsonPropertyOrder(alphabetic = true)
public class AiWorkspaceConfig extends AbstractConfig implements IsStroomConfig {

    static final long DEFAULT_MAX_FILE_BYTES = 20L * 1024 * 1024;
    static final long DEFAULT_MAX_CHAT_BYTES = 100L * 1024 * 1024;
    static final long DEFAULT_MAX_USER_BYTES = 500L * 1024 * 1024;
    static final int DEFAULT_MAX_LINES_PER_READ = 500;
    static final int DEFAULT_MAX_CHARS_PER_READ = 20_000;
    static final StroomDuration DEFAULT_TOOL_TIME_LIMIT = StroomDuration.ofSeconds(30);
    static final StroomDuration DEFAULT_QUERY_TIME_LIMIT = StroomDuration.ofMinutes(2);
    static final int DEFAULT_MAX_QUERY_LENGTH = 10_000;
    static final int DEFAULT_MAX_QUERY_ROWS = 10_000;
    static final int DEFAULT_MAX_GROUPED_QUERY_ROWS = 1_000_000;
    // A million rows at 64 bytes a row: a grouped result of a few short columns.
    static final long DEFAULT_MAX_QUERY_RESULT_FILE_BYTES = 64L * 1024 * 1024;
    // The words go into the chat's button record and the browser's editor (diffed there to apply and undo); ten
    // thousand host names or IP addresses is a few hundred kilobytes, well past a Lucene search's default clause
    // limit and well under Elasticsearch's default terms limit (65,536).
    static final int DEFAULT_MAX_DICTIONARY_WORDS = 10_000;
    static final int DEFAULT_MAX_EVENTS_PER_FETCH = 500;
    static final int DEFAULT_MAX_EVENT_BYTES = 1024 * 1024;
    static final int DEFAULT_MAX_STREAM_STORE_READS = 500;
    static final long DEFAULT_MAX_TOOL_ARGUMENT_BYTES = 1024 * 1024;
    static final StroomDuration DEFAULT_EQL_MAXSPAN = StroomDuration.ofMinutes(5);
    static final int DEFAULT_JOIN_WORKERS = 4;
    static final int DEFAULT_JOIN_PUSH_DOWN_KEYS = 50_000;
    static final long DEFAULT_JOIN_MAX_KEYS = 1_000_000;
    static final long DEFAULT_JOIN_MAX_ROWS = 10_000_000;
    static final StroomDuration DEFAULT_JOIN_TIME_LIMIT = StroomDuration.ofMinutes(15);
    static final StroomDuration DEFAULT_TIMELINE_IDLE_CAP = StroomDuration.ofMinutes(30);
    static final int DEFAULT_TIMELINE_MAX_EVENTS = 200_000;
    static final int DEFAULT_CHARACTERISE_EXCERPT_CHARS = 200;
    static final int DEFAULT_CHARACTERISE_BATCH_ITEMS = 50;
    static final int DEFAULT_CHARACTERISE_MAX_ITEMS = 1_000;
    static final int DEFAULT_TIMELINE_MAX_XML_EVENTS = 50_000;
    static final int DEFAULT_CHARACTERISE_WORKERS = 4;
    static final int DEFAULT_SCREEN_ASK_PEOPLE = 300;
    static final StroomDuration DEFAULT_SCREEN_TIME_LIMIT = StroomDuration.ofMinutes(60);
    static final long DEFAULT_MAX_KEPT_PAGES_BYTES = 1024L * 1024 * 1024;
    static final int DEFAULT_CHARACTERISE_MAX_CALLS = 100;
    static final int DEFAULT_CHARACTERISE_TOP_LINKS = 20;

    private final long maxFileBytes;
    private final long maxChatBytes;
    private final long maxUserBytes;
    private final int maxLinesPerRead;
    private final int maxCharsPerRead;
    private final StroomDuration toolTimeLimit;
    private final StroomDuration queryTimeLimit;
    private final int maxQueryLength;
    private final int maxQueryRows;
    private final int maxGroupedQueryRows;
    private final long maxQueryResultFileBytes;
    private final int maxDictionaryWords;
    private final int maxEventsPerFetch;
    private final int maxEventBytes;
    private final int maxStreamStoreReads;
    private final long maxToolArgumentBytes;
    private final StroomDuration eqlDefaultMaxspan;
    private final int joinWorkers;
    private final int joinPushDownKeys;
    private final long joinMaxKeys;
    private final long joinMaxRows;
    private final StroomDuration joinTimeLimit;
    private final StroomDuration timelineIdleCap;
    private final int timelineMaxEvents;
    private final int characteriseExcerptChars;
    private final int characteriseBatchItems;
    private final int characteriseMaxItems;
    private final int timelineMaxXmlEvents;
    private final int characteriseWorkers;
    private final int screenAskPeople;
    private final StroomDuration screenTimeLimit;
    private final long maxKeptPagesBytes;
    private final int characteriseMaxCalls;
    private final int characteriseTopLinks;

    public AiWorkspaceConfig() {
        maxFileBytes = DEFAULT_MAX_FILE_BYTES;
        maxChatBytes = DEFAULT_MAX_CHAT_BYTES;
        maxUserBytes = DEFAULT_MAX_USER_BYTES;
        maxLinesPerRead = DEFAULT_MAX_LINES_PER_READ;
        maxCharsPerRead = DEFAULT_MAX_CHARS_PER_READ;
        toolTimeLimit = DEFAULT_TOOL_TIME_LIMIT;
        queryTimeLimit = DEFAULT_QUERY_TIME_LIMIT;
        maxQueryLength = DEFAULT_MAX_QUERY_LENGTH;
        maxQueryRows = DEFAULT_MAX_QUERY_ROWS;
        maxGroupedQueryRows = DEFAULT_MAX_GROUPED_QUERY_ROWS;
        maxQueryResultFileBytes = DEFAULT_MAX_QUERY_RESULT_FILE_BYTES;
        maxDictionaryWords = DEFAULT_MAX_DICTIONARY_WORDS;
        maxEventsPerFetch = DEFAULT_MAX_EVENTS_PER_FETCH;
        maxEventBytes = DEFAULT_MAX_EVENT_BYTES;
        maxStreamStoreReads = DEFAULT_MAX_STREAM_STORE_READS;
        maxToolArgumentBytes = DEFAULT_MAX_TOOL_ARGUMENT_BYTES;
        eqlDefaultMaxspan = DEFAULT_EQL_MAXSPAN;
        joinWorkers = DEFAULT_JOIN_WORKERS;
        joinPushDownKeys = DEFAULT_JOIN_PUSH_DOWN_KEYS;
        joinMaxKeys = DEFAULT_JOIN_MAX_KEYS;
        joinMaxRows = DEFAULT_JOIN_MAX_ROWS;
        joinTimeLimit = DEFAULT_JOIN_TIME_LIMIT;
        timelineIdleCap = DEFAULT_TIMELINE_IDLE_CAP;
        timelineMaxEvents = DEFAULT_TIMELINE_MAX_EVENTS;
        characteriseExcerptChars = DEFAULT_CHARACTERISE_EXCERPT_CHARS;
        characteriseBatchItems = DEFAULT_CHARACTERISE_BATCH_ITEMS;
        characteriseMaxItems = DEFAULT_CHARACTERISE_MAX_ITEMS;
        timelineMaxXmlEvents = DEFAULT_TIMELINE_MAX_XML_EVENTS;
        characteriseWorkers = DEFAULT_CHARACTERISE_WORKERS;
        characteriseMaxCalls = DEFAULT_CHARACTERISE_MAX_CALLS;
        characteriseTopLinks = DEFAULT_CHARACTERISE_TOP_LINKS;
        screenAskPeople = DEFAULT_SCREEN_ASK_PEOPLE;
        screenTimeLimit = DEFAULT_SCREEN_TIME_LIMIT;
        maxKeptPagesBytes = DEFAULT_MAX_KEPT_PAGES_BYTES;
    }

    /// The limits, with the default EQL sequence window.
    ///
    /// @param maxFileBytes         The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes         The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes         The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead      The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead      The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit        The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit       The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength       The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch    The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes        The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads  The most streams read from the stream store in one call, or null for the default.
    /// @param maxQueryRows         The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes The largest a tool call's arguments may be, or null for the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, null);
    }

    /// The limits, with the default streaming join settings.
    ///
    /// @param maxFileBytes         The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes         The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes         The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead      The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead      The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit        The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit       The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength       The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch    The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes        The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads  The most streams read from the stream store in one call, or null for the default.
    /// @param maxQueryRows         The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan    The window a sequence suggests, or null for the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, null, null, null, null);
    }

    /// @param maxFileBytes         The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes         The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes         The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead      The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead      The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit        The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit       The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength       The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch    The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes        The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads  The most streams read from the stream store in one call, or null for the default.
    /// @param maxQueryRows         The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan    The window a sequence suggests, or null for the default.
    /// @param joinWorkers          The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys     The most keys a side pushed down as a filter may have, or null for the default.
    /// @param joinMaxKeys          The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows          The most rows a streaming join reads, or null for the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                null);
    }

    /// @param maxFileBytes         The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes         The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes         The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead      The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead      The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit        The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit       The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength       The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch    The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes        The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads  The most streams read from the stream store in one call, or null for the default.
    /// @param maxQueryRows         The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan    The window a sequence suggests, or null for the default.
    /// @param joinWorkers          The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys     The most keys a side pushed down as a filter may have, or null for the default.
    /// @param joinMaxKeys          The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows          The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit        The longest a streaming join may run when the user agrees, or null for the
    ///                             default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows,
                             final StroomDuration joinTimeLimit) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                joinTimeLimit, null, null, null, null, null);
    }

    /// @param maxFileBytes             The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes             The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes             The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead          The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead          The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit            The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit           The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength           The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch        The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes            The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads      The most streams read from the stream store in one call, or null for the
    ///                                 default.
    /// @param maxQueryRows             The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes     The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan        The window a sequence suggests, or null for the default.
    /// @param joinWorkers              The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys         The most keys a side pushed down as a filter may have, or null for the
    ///                                 default.
    /// @param joinMaxKeys              The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows              The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit            The longest a streaming join may run when the user agrees, or null for the
    ///                                 default.
    /// @param timelineIdleCap          How long with no event ends an activity timeline's interval, or null for the
    ///                                 default.
    /// @param timelineMaxEvents        The most events an activity timeline reads, or null for the default.
    /// @param characteriseExcerptChars The most characters of an item's text a characterisation sends to the
    ///                                 model, or null for the default.
    /// @param characteriseBatchItems   The items a characterisation sends the model in one call, or null for the
    ///                                 default.
    /// @param characteriseMaxItems     The most events of a source whose Events XML a characterisation reads for
    ///                                 their content, or null for the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows,
                             final StroomDuration joinTimeLimit,
                             final StroomDuration timelineIdleCap,
                             final Integer timelineMaxEvents,
                             final Integer characteriseExcerptChars,
                             final Integer characteriseBatchItems,
                             final Integer characteriseMaxItems) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                joinTimeLimit, timelineIdleCap, timelineMaxEvents, characteriseExcerptChars, characteriseBatchItems,
                characteriseMaxItems, null, null);
    }

    /// The limits, with the default cap on the pages a chat keeps.
    ///
    /// @param maxFileBytes             The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes             The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes             The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead          The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead          The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit            The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit           The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength           The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch        The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes            The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads      The most streams read from the stream store in one call, or null for the
    ///                                 default.
    /// @param maxQueryRows             The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes     The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan        The window a sequence suggests, or null for the default.
    /// @param joinWorkers              The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys         The most keys a side pushed down as a filter may have, or null for the
    ///                                 default.
    /// @param joinMaxKeys              The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows              The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit            The longest a streaming join may run when the user agrees, or null for the
    ///                                 default.
    /// @param timelineIdleCap          How long with no event ends an activity timeline's interval, or null for the
    ///                                 default.
    /// @param timelineMaxEvents        The most events an activity timeline reads, or null for the default.
    /// @param characteriseExcerptChars The most characters of an item's text a characterisation sends to the
    ///                                 model, or null for the default.
    /// @param characteriseBatchItems   The items a characterisation sends the model in one call, or null for the
    ///                                 default.
    /// @param characteriseMaxItems     The most events of a source whose Events XML a characterisation reads for
    ///                                 their content, or null for the default.
    /// @param timelineMaxXmlEvents     The most events whose Events XML an activity timeline reads, or null for the
    ///                                 default.
    /// @param characteriseWorkers      The calls a characterisation makes to the model at once, or null for the
    ///                                 default.
    /// @param screenAskPeople          The most people a population screen reads without asking the user first, or
    ///                                 null for the default.
    /// @param screenTimeLimit          The longest a population screen may run, or null for the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows,
                             final StroomDuration joinTimeLimit,
                             final StroomDuration timelineIdleCap,
                             final Integer timelineMaxEvents,
                             final Integer characteriseExcerptChars,
                             final Integer characteriseBatchItems,
                             final Integer characteriseMaxItems,
                             final Integer timelineMaxXmlEvents,
                             final Integer characteriseWorkers,
                             final Integer screenAskPeople,
                             final StroomDuration screenTimeLimit) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                joinTimeLimit, timelineIdleCap, timelineMaxEvents, characteriseExcerptChars, characteriseBatchItems,
                characteriseMaxItems, timelineMaxXmlEvents, characteriseWorkers, screenAskPeople, screenTimeLimit,
                null, null, null);
    }

    /// @param maxFileBytes             The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes             The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes             The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead          The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead          The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit            The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit           The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength           The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch        The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes            The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads      The most streams read from the stream store in one call, or null for the
    ///                                 default.
    /// @param maxQueryRows             The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes     The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan        The window a sequence suggests, or null for the default.
    /// @param joinWorkers              The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys         The most keys a side pushed down as a filter may have, or null for the
    ///                                 default.
    /// @param joinMaxKeys              The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows              The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit            The longest a streaming join may run when the user agrees, or null for the
    ///                                 default.
    /// @param timelineIdleCap          How long with no event ends an activity timeline's interval, or null for the
    ///                                 default.
    /// @param timelineMaxEvents        The most events an activity timeline reads, or null for the default.
    /// @param characteriseExcerptChars The most characters of an item's text a characterisation sends to the
    ///                                 model, or null for the default.
    /// @param characteriseBatchItems   The items a characterisation sends the model in one call, or null for the
    ///                                 default.
    /// @param characteriseMaxItems     The most events of a source whose Events XML a characterisation reads for
    ///                                 their content, or null for the default.
    /// @param timelineMaxXmlEvents     The most events whose Events XML an activity timeline reads, or null for the
    ///                                 default.
    /// @param characteriseWorkers      The calls a characterisation makes to the model at once, or null for the
    ///                                 default.
    /// @param screenAskPeople          The most people a population screen reads without asking the user first, or
    ///                                 null for the default.
    /// @param screenTimeLimit          The longest a population screen may run, or null for the default.
    /// @param maxKeptPagesBytes        The most the pages a chat keeps for a re-screen may hold, or null for the
    ///                                 default.
    /// @param characteriseMaxCalls     The most model calls an activity timeline makes at Standard for
    ///                                 characterising and its themes together, or null for the default.
    /// @param characteriseTopLinks     The strongest links each session keeps in a characterisation's graph of
    ///                                 sessions, or null for the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows,
                             final StroomDuration joinTimeLimit,
                             final StroomDuration timelineIdleCap,
                             final Integer timelineMaxEvents,
                             final Integer characteriseExcerptChars,
                             final Integer characteriseBatchItems,
                             final Integer characteriseMaxItems,
                             final Integer timelineMaxXmlEvents,
                             final Integer characteriseWorkers,
                             final Integer screenAskPeople,
                             final StroomDuration screenTimeLimit,
                             final Long maxKeptPagesBytes,
                             final Integer characteriseMaxCalls,
                             final Integer characteriseTopLinks) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                joinTimeLimit, timelineIdleCap, timelineMaxEvents, characteriseExcerptChars, characteriseBatchItems,
                characteriseMaxItems, timelineMaxXmlEvents, characteriseWorkers, screenAskPeople, screenTimeLimit,
                maxKeptPagesBytes, characteriseMaxCalls, characteriseTopLinks, null);
    }

    /// @param maxFileBytes             The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes             The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes             The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead          The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead          The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit            The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit           The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength           The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch        The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes            The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads      The most streams read from the stream store in one call, or null for the
    ///                                 default.
    /// @param maxQueryRows             The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes     The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan        The window a sequence suggests, or null for the default.
    /// @param joinWorkers              The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys         The most keys a side pushed down as a filter may have, or null for the
    ///                                 default.
    /// @param joinMaxKeys              The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows              The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit            The longest a streaming join may run when the user agrees, or null for the
    ///                                 default.
    /// @param timelineIdleCap          How long with no event ends an activity timeline's interval, or null for the
    ///                                 default.
    /// @param timelineMaxEvents        The most events an activity timeline reads, or null for the default.
    /// @param characteriseExcerptChars The most characters of an item's text a characterisation sends to the
    ///                                 model, or null for the default.
    /// @param characteriseBatchItems   The items a characterisation sends the model in one call, or null for the
    ///                                 default.
    /// @param characteriseMaxItems     The most events of a source whose Events XML a characterisation reads for
    ///                                 their content, or null for the default.
    /// @param timelineMaxXmlEvents     The most events whose Events XML an activity timeline reads, or null for the
    ///                                 default.
    /// @param characteriseWorkers      The calls a characterisation makes to the model at once, or null for the
    ///                                 default.
    /// @param screenAskPeople          The most people a population screen reads without asking the user first, or
    ///                                 null for the default.
    /// @param screenTimeLimit          The longest a population screen may run, or null for the default.
    /// @param maxKeptPagesBytes        The most the pages a chat keeps for a re-screen may hold, or null for the
    ///                                 default.
    /// @param characteriseMaxCalls     The most model calls an activity timeline makes at Standard for
    ///                                 characterising and its themes together, or null for the default.
    /// @param characteriseTopLinks     The strongest links each session keeps in a characterisation's graph of
    ///                                 sessions, or null for the default.
    /// @param maxGroupedQueryRows      The most rows a query run by the agent that groups may return, or null for
    ///                                 the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows,
                             final StroomDuration joinTimeLimit,
                             final StroomDuration timelineIdleCap,
                             final Integer timelineMaxEvents,
                             final Integer characteriseExcerptChars,
                             final Integer characteriseBatchItems,
                             final Integer characteriseMaxItems,
                             final Integer timelineMaxXmlEvents,
                             final Integer characteriseWorkers,
                             final Integer screenAskPeople,
                             final StroomDuration screenTimeLimit,
                             final Long maxKeptPagesBytes,
                             final Integer characteriseMaxCalls,
                             final Integer characteriseTopLinks,
                             final Integer maxGroupedQueryRows) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                joinTimeLimit, timelineIdleCap, timelineMaxEvents, characteriseExcerptChars, characteriseBatchItems,
                characteriseMaxItems, timelineMaxXmlEvents, characteriseWorkers, screenAskPeople, screenTimeLimit,
                maxKeptPagesBytes, characteriseMaxCalls, characteriseTopLinks, maxGroupedQueryRows, null);
    }

    /// The limits, with the default most words of a proposed dictionary.
    ///
    /// @param maxFileBytes             The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes             The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes             The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead          The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead          The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit            The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit           The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength           The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch        The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes            The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads      The most streams read from the stream store in one call, or null for the
    ///                                 default.
    /// @param maxQueryRows             The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes     The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan        The window a sequence suggests, or null for the default.
    /// @param joinWorkers              The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys         The most keys a side pushed down as a filter may have, or null for the
    ///                                 default.
    /// @param joinMaxKeys              The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows              The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit            The longest a streaming join may run when the user agrees, or null for the
    ///                                 default.
    /// @param timelineIdleCap          How long with no event ends an activity timeline's interval, or null for the
    ///                                 default.
    /// @param timelineMaxEvents        The most events an activity timeline reads, or null for the default.
    /// @param characteriseExcerptChars The most characters of an item's text a characterisation sends to the
    ///                                 model, or null for the default.
    /// @param characteriseBatchItems   The items a characterisation sends the model in one call, or null for the
    ///                                 default.
    /// @param characteriseMaxItems     The most events of a source whose Events XML a characterisation reads for
    ///                                 their content, or null for the default.
    /// @param timelineMaxXmlEvents     The most events whose Events XML an activity timeline reads, or null for the
    ///                                 default.
    /// @param characteriseWorkers      The calls a characterisation makes to the model at once, or null for the
    ///                                 default.
    /// @param screenAskPeople          The most people a population screen reads without asking the user first, or
    ///                                 null for the default.
    /// @param screenTimeLimit          The longest a population screen may run, or null for the default.
    /// @param maxKeptPagesBytes        The most the pages a chat keeps for a re-screen may hold, or null for the
    ///                                 default.
    /// @param characteriseMaxCalls     The most model calls an activity timeline makes at Standard for
    ///                                 characterising and its themes together, or null for the default.
    /// @param characteriseTopLinks     The strongest links each session keeps in a characterisation's graph of
    ///                                 sessions, or null for the default.
    /// @param maxGroupedQueryRows      The most rows a query run by the agent that groups may return, or null for
    ///                                 the default.
    /// @param maxQueryResultFileBytes  The largest a query's results file may be, or null for the default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows,
                             final StroomDuration joinTimeLimit,
                             final StroomDuration timelineIdleCap,
                             final Integer timelineMaxEvents,
                             final Integer characteriseExcerptChars,
                             final Integer characteriseBatchItems,
                             final Integer characteriseMaxItems,
                             final Integer timelineMaxXmlEvents,
                             final Integer characteriseWorkers,
                             final Integer screenAskPeople,
                             final StroomDuration screenTimeLimit,
                             final Long maxKeptPagesBytes,
                             final Integer characteriseMaxCalls,
                             final Integer characteriseTopLinks,
                             final Integer maxGroupedQueryRows,
                             final Long maxQueryResultFileBytes) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                joinTimeLimit, timelineIdleCap, timelineMaxEvents, characteriseExcerptChars, characteriseBatchItems,
                characteriseMaxItems, timelineMaxXmlEvents, characteriseWorkers, screenAskPeople, screenTimeLimit,
                maxKeptPagesBytes, characteriseMaxCalls, characteriseTopLinks, maxGroupedQueryRows,
                maxQueryResultFileBytes, null);
    }

    /// @param maxFileBytes             The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes             The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes             The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead          The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead          The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit            The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit           The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength           The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch        The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes            The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads      The most streams read from the stream store in one call, or null for the
    ///                                 default.
    /// @param maxQueryRows             The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes     The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan        The window a sequence suggests, or null for the default.
    /// @param joinWorkers              The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys         The most keys a side pushed down as a filter may have, or null for the
    ///                                 default.
    /// @param joinMaxKeys              The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows              The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit            The longest a streaming join may run when the user agrees, or null for the
    ///                                 default.
    /// @param timelineIdleCap          How long with no event ends an activity timeline's interval, or null for the
    ///                                 default.
    /// @param timelineMaxEvents        The most events an activity timeline reads, or null for the default.
    /// @param characteriseExcerptChars The most characters of an item's text a characterisation sends to the
    ///                                 model, or null for the default.
    /// @param characteriseBatchItems   The items a characterisation sends the model in one call, or null for the
    ///                                 default.
    /// @param characteriseMaxItems     The most events of a source whose Events XML a characterisation reads for
    ///                                 their content, or null for the default.
    /// @param timelineMaxXmlEvents     The most events whose Events XML an activity timeline reads, or null for the
    ///                                 default.
    /// @param characteriseWorkers      The calls a characterisation makes to the model at once, or null for the
    ///                                 default.
    /// @param screenAskPeople          The most people a population screen reads without asking the user first, or
    ///                                 null for the default.
    /// @param screenTimeLimit          The longest a population screen may run, or null for the default.
    /// @param maxKeptPagesBytes        The most the pages a chat keeps for a re-screen may hold, or null for the
    ///                                 default.
    /// @param characteriseMaxCalls     The most model calls an activity timeline makes at Standard for
    ///                                 characterising and its themes together, or null for the default.
    /// @param characteriseTopLinks     The strongest links each session keeps in a characterisation's graph of
    ///                                 sessions, or null for the default.
    /// @param maxGroupedQueryRows      The most rows a query run by the agent that groups may return, or null for
    ///                                 the default.
    /// @param maxQueryResultFileBytes  The largest a query's results file may be, or null for the default.
    /// @param maxDictionaryWords       The most words propose_dictionary offers, or null for the default.
    @JsonCreator
    public AiWorkspaceConfig(@JsonProperty("maxFileBytes") final Long maxFileBytes,
                             @JsonProperty("maxChatBytes") final Long maxChatBytes,
                             @JsonProperty("maxUserBytes") final Long maxUserBytes,
                             @JsonProperty("maxLinesPerRead") final Integer maxLinesPerRead,
                             @JsonProperty("maxCharsPerRead") final Integer maxCharsPerRead,
                             @JsonProperty("toolTimeLimit") final StroomDuration toolTimeLimit,
                             @JsonProperty("queryTimeLimit") final StroomDuration queryTimeLimit,
                             @JsonProperty("maxQueryLength") final Integer maxQueryLength,
                             @JsonProperty("maxEventsPerFetch") final Integer maxEventsPerFetch,
                             @JsonProperty("maxEventBytes") final Integer maxEventBytes,
                             @JsonProperty("maxStreamStoreReads") final Integer maxStreamStoreReads,
                             @JsonProperty("maxQueryRows") final Integer maxQueryRows,
                             @JsonProperty("maxToolArgumentBytes") final Long maxToolArgumentBytes,
                             @JsonProperty("eqlDefaultMaxspan") final StroomDuration eqlDefaultMaxspan,
                             @JsonProperty("joinWorkers") final Integer joinWorkers,
                             @JsonProperty("joinPushDownKeys") final Integer joinPushDownKeys,
                             @JsonProperty("joinMaxKeys") final Long joinMaxKeys,
                             @JsonProperty("joinMaxRows") final Long joinMaxRows,
                             @JsonProperty("joinTimeLimit") final StroomDuration joinTimeLimit,
                             @JsonProperty("timelineIdleCap") final StroomDuration timelineIdleCap,
                             @JsonProperty("timelineMaxEvents") final Integer timelineMaxEvents,
                             @JsonProperty("characteriseExcerptChars") final Integer characteriseExcerptChars,
                             @JsonProperty("characteriseBatchItems") final Integer characteriseBatchItems,
                             @JsonProperty("characteriseMaxItems") final Integer characteriseMaxItems,
                             @JsonProperty("timelineMaxXmlEvents") final Integer timelineMaxXmlEvents,
                             @JsonProperty("characteriseWorkers") final Integer characteriseWorkers,
                             @JsonProperty("screenAskPeople") final Integer screenAskPeople,
                             @JsonProperty("screenTimeLimit") final StroomDuration screenTimeLimit,
                             @JsonProperty("maxKeptPagesBytes") final Long maxKeptPagesBytes,
                             @JsonProperty("characteriseMaxCalls") final Integer characteriseMaxCalls,
                             @JsonProperty("characteriseTopLinks") final Integer characteriseTopLinks,
                             @JsonProperty("maxGroupedQueryRows") final Integer maxGroupedQueryRows,
                             @JsonProperty("maxQueryResultFileBytes") final Long maxQueryResultFileBytes,
                             @JsonProperty("maxDictionaryWords") final Integer maxDictionaryWords) {
        this.maxFileBytes = Objects.requireNonNullElse(maxFileBytes, DEFAULT_MAX_FILE_BYTES);
        this.maxChatBytes = Objects.requireNonNullElse(maxChatBytes, DEFAULT_MAX_CHAT_BYTES);
        this.maxUserBytes = Objects.requireNonNullElse(maxUserBytes, DEFAULT_MAX_USER_BYTES);
        this.maxLinesPerRead = Objects.requireNonNullElse(maxLinesPerRead, DEFAULT_MAX_LINES_PER_READ);
        this.maxCharsPerRead = Objects.requireNonNullElse(maxCharsPerRead, DEFAULT_MAX_CHARS_PER_READ);
        this.toolTimeLimit = Objects.requireNonNullElse(toolTimeLimit, DEFAULT_TOOL_TIME_LIMIT);
        this.queryTimeLimit = Objects.requireNonNullElse(queryTimeLimit, DEFAULT_QUERY_TIME_LIMIT);
        this.maxQueryLength = Objects.requireNonNullElse(maxQueryLength, DEFAULT_MAX_QUERY_LENGTH);
        this.maxEventsPerFetch = Objects.requireNonNullElse(maxEventsPerFetch, DEFAULT_MAX_EVENTS_PER_FETCH);
        this.maxEventBytes = Objects.requireNonNullElse(maxEventBytes, DEFAULT_MAX_EVENT_BYTES);
        this.maxStreamStoreReads = Objects.requireNonNullElse(maxStreamStoreReads, DEFAULT_MAX_STREAM_STORE_READS);
        this.maxQueryRows = Objects.requireNonNullElse(maxQueryRows, DEFAULT_MAX_QUERY_ROWS);
        this.maxGroupedQueryRows = Objects.requireNonNullElse(maxGroupedQueryRows,
                DEFAULT_MAX_GROUPED_QUERY_ROWS);
        this.maxQueryResultFileBytes = Objects.requireNonNullElse(maxQueryResultFileBytes,
                DEFAULT_MAX_QUERY_RESULT_FILE_BYTES);
        this.maxToolArgumentBytes = Objects.requireNonNullElse(maxToolArgumentBytes,
                DEFAULT_MAX_TOOL_ARGUMENT_BYTES);
        this.eqlDefaultMaxspan = Objects.requireNonNullElse(eqlDefaultMaxspan, DEFAULT_EQL_MAXSPAN);
        this.joinWorkers = Objects.requireNonNullElse(joinWorkers, DEFAULT_JOIN_WORKERS);
        this.joinPushDownKeys = Objects.requireNonNullElse(joinPushDownKeys, DEFAULT_JOIN_PUSH_DOWN_KEYS);
        this.joinMaxKeys = Objects.requireNonNullElse(joinMaxKeys, DEFAULT_JOIN_MAX_KEYS);
        this.joinMaxRows = Objects.requireNonNullElse(joinMaxRows, DEFAULT_JOIN_MAX_ROWS);
        this.joinTimeLimit = Objects.requireNonNullElse(joinTimeLimit, DEFAULT_JOIN_TIME_LIMIT);
        this.timelineIdleCap = Objects.requireNonNullElse(timelineIdleCap, DEFAULT_TIMELINE_IDLE_CAP);
        this.timelineMaxEvents = Objects.requireNonNullElse(timelineMaxEvents, DEFAULT_TIMELINE_MAX_EVENTS);
        this.characteriseExcerptChars = Objects.requireNonNullElse(characteriseExcerptChars,
                DEFAULT_CHARACTERISE_EXCERPT_CHARS);
        this.characteriseBatchItems = Objects.requireNonNullElse(characteriseBatchItems,
                DEFAULT_CHARACTERISE_BATCH_ITEMS);
        this.characteriseMaxItems = Objects.requireNonNullElse(characteriseMaxItems, DEFAULT_CHARACTERISE_MAX_ITEMS);
        this.timelineMaxXmlEvents = Objects.requireNonNullElse(timelineMaxXmlEvents, DEFAULT_TIMELINE_MAX_XML_EVENTS);
        this.characteriseWorkers = Objects.requireNonNullElse(characteriseWorkers, DEFAULT_CHARACTERISE_WORKERS);
        this.screenAskPeople = Objects.requireNonNullElse(screenAskPeople, DEFAULT_SCREEN_ASK_PEOPLE);
        this.screenTimeLimit = Objects.requireNonNullElse(screenTimeLimit, DEFAULT_SCREEN_TIME_LIMIT);
        this.maxKeptPagesBytes = Objects.requireNonNullElse(maxKeptPagesBytes, DEFAULT_MAX_KEPT_PAGES_BYTES);
        this.characteriseMaxCalls = Objects.requireNonNullElse(characteriseMaxCalls,
                DEFAULT_CHARACTERISE_MAX_CALLS);
        this.characteriseTopLinks = Objects.requireNonNullElse(characteriseTopLinks,
                DEFAULT_CHARACTERISE_TOP_LINKS);
        this.maxDictionaryWords = Objects.requireNonNullElse(maxDictionaryWords, DEFAULT_MAX_DICTIONARY_WORDS);
    }

    /// The limits, with a population screen's defaults.
    ///
    /// @param maxFileBytes             The largest a workspace file may be, or null for the default.
    /// @param maxChatBytes             The most a chat's workspace files may hold, or null for the default.
    /// @param maxUserBytes             The most a user's chat workspaces may hold, or null for the default.
    /// @param maxLinesPerRead          The most lines a tool returns in one call, or null for the default.
    /// @param maxCharsPerRead          The most characters a tool returns in one call, or null for the default.
    /// @param toolTimeLimit            The longest a workspace tool call may run, or null for the default.
    /// @param queryTimeLimit           The longest a query run by the agent may take, or null for the default.
    /// @param maxQueryLength           The longest a query run by the agent may be, or null for the default.
    /// @param maxEventsPerFetch        The most source events fetched in one call, or null for the default.
    /// @param maxEventBytes            The largest source event fetched, or null for the default.
    /// @param maxStreamStoreReads      The most streams read from the stream store in one call, or null for the
    ///                                 default.
    /// @param maxQueryRows             The most rows a query run by the agent may return, or null for the default.
    /// @param maxToolArgumentBytes     The largest a tool call's arguments may be, or null for the default.
    /// @param eqlDefaultMaxspan        The window a sequence suggests, or null for the default.
    /// @param joinWorkers              The workers a streaming join uses, or null for the default.
    /// @param joinPushDownKeys         The most keys a side pushed down as a filter may have, or null for the
    ///                                 default.
    /// @param joinMaxKeys              The most keys a streaming join merges, or null for the default.
    /// @param joinMaxRows              The most rows a streaming join reads, or null for the default.
    /// @param joinTimeLimit            The longest a streaming join may run when the user agrees, or null for the
    ///                                 default.
    /// @param timelineIdleCap          How long with no event ends an activity timeline's interval, or null for the
    ///                                 default.
    /// @param timelineMaxEvents        The most events an activity timeline reads, or null for the default.
    /// @param characteriseExcerptChars The most characters of an item's text a characterisation sends to the
    ///                                 model, or null for the default.
    /// @param characteriseBatchItems   The items a characterisation sends the model in one call, or null for the
    ///                                 default.
    /// @param characteriseMaxItems     The most events of a source whose Events XML a characterisation reads for
    ///                                 their content, or null for the default.
    /// @param timelineMaxXmlEvents     The most events whose Events XML an activity timeline reads, or null for the
    ///                                 default.
    /// @param characteriseWorkers      The calls a characterisation makes to the model at once, or null for the
    ///                                 default.
    public AiWorkspaceConfig(final Long maxFileBytes,
                             final Long maxChatBytes,
                             final Long maxUserBytes,
                             final Integer maxLinesPerRead,
                             final Integer maxCharsPerRead,
                             final StroomDuration toolTimeLimit,
                             final StroomDuration queryTimeLimit,
                             final Integer maxQueryLength,
                             final Integer maxEventsPerFetch,
                             final Integer maxEventBytes,
                             final Integer maxStreamStoreReads,
                             final Integer maxQueryRows,
                             final Long maxToolArgumentBytes,
                             final StroomDuration eqlDefaultMaxspan,
                             final Integer joinWorkers,
                             final Integer joinPushDownKeys,
                             final Long joinMaxKeys,
                             final Long joinMaxRows,
                             final StroomDuration joinTimeLimit,
                             final StroomDuration timelineIdleCap,
                             final Integer timelineMaxEvents,
                             final Integer characteriseExcerptChars,
                             final Integer characteriseBatchItems,
                             final Integer characteriseMaxItems,
                             final Integer timelineMaxXmlEvents,
                             final Integer characteriseWorkers) {
        this(maxFileBytes, maxChatBytes, maxUserBytes, maxLinesPerRead, maxCharsPerRead, toolTimeLimit,
                queryTimeLimit, maxQueryLength, maxEventsPerFetch, maxEventBytes, maxStreamStoreReads, maxQueryRows,
                maxToolArgumentBytes, eqlDefaultMaxspan, joinWorkers, joinPushDownKeys, joinMaxKeys, joinMaxRows,
                joinTimeLimit, timelineIdleCap, timelineMaxEvents, characteriseExcerptChars, characteriseBatchItems,
                characteriseMaxItems, timelineMaxXmlEvents, characteriseWorkers, null, null);
    }

    @JsonPropertyDescription("The largest a single workspace file may be, in bytes.")
    @JsonProperty("maxFileBytes")
    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    @JsonPropertyDescription("The most a chat's workspace files may hold in all, in bytes.")
    @JsonProperty("maxChatBytes")
    public long getMaxChatBytes() {
        return maxChatBytes;
    }

    @JsonPropertyDescription("The most all of a user's chat workspaces may hold in all, in bytes.")
    @JsonProperty("maxUserBytes")
    public long getMaxUserBytes() {
        return maxUserBytes;
    }

    @JsonPropertyDescription("The most lines of a file a tool returns to the model in one call.")
    @JsonProperty("maxLinesPerRead")
    public int getMaxLinesPerRead() {
        return maxLinesPerRead;
    }

    @JsonPropertyDescription("The most characters a tool returns to the model in one call.")
    @JsonProperty("maxCharsPerRead")
    public int getMaxCharsPerRead() {
        return maxCharsPerRead;
    }

    @JsonPropertyDescription("The longest a single workspace tool call (e.g. a search, query or table step) may " +
                             "run before it is stopped.")
    @JsonProperty("toolTimeLimit")
    public StroomDuration getToolTimeLimit() {
        return toolTimeLimit;
    }

    @JsonPropertyDescription("The longest a StroomQL query run by the agent (run_stroomql) may take, including " +
                             "writing its results to the workspace.")
    @JsonProperty("queryTimeLimit")
    public StroomDuration getQueryTimeLimit() {
        return queryTimeLimit;
    }

    @JsonPropertyDescription("The longest a StroomQL query run by the agent (run_stroomql) may be, in characters.")
    @JsonProperty("maxQueryLength")
    public int getMaxQueryLength() {
        return maxQueryLength;
    }

    @JsonPropertyDescription("The most rows a StroomQL query run by the agent (run_stroomql) may return. A query "
                             + "with no limit is given this one, and a larger limit is lowered to it, so the "
                             + "agent's searches are never unbounded.")
    @JsonProperty("maxQueryRows")
    public int getMaxQueryRows() {
        return maxQueryRows;
    }

    @JsonPropertyDescription("The most rows a StroomQL query run by the agent (run_stroomql) that groups its rows "
                             + "(group by) may return, in place of maxQueryRows. Its rows are written to a workspace "
                             + "file, which maxFileBytes still limits.")
    @JsonProperty("maxGroupedQueryRows")
    public int getMaxGroupedQueryRows() {
        return maxGroupedQueryRows;
    }

    @JsonPropertyDescription("The largest the results file of a StroomQL query run by the agent (run_stroomql) may "
                             + "be, in bytes, in place of maxFileBytes when larger, so a query that groups can "
                             + "write up to maxGroupedQueryRows rows. The chat's and the user's workspace limits "
                             + "still apply.")
    @JsonProperty("maxQueryResultFileBytes")
    public long getMaxQueryResultFileBytes() {
        return maxQueryResultFileBytes;
    }

    @JsonPropertyDescription("The most words a dictionary the agent proposes (propose_dictionary) may have. The "
                             + "words go into the chat's button and the dictionary editor, so a longer list is "
                             + "refused.")
    @JsonProperty("maxDictionaryWords")
    public int getMaxDictionaryWords() {
        return maxDictionaryWords;
    }

    @JsonPropertyDescription("The most source events the agent may fetch in one call of fetch_events.")
    @JsonProperty("maxEventsPerFetch")
    public int getMaxEventsPerFetch() {
        return maxEventsPerFetch;
    }

    @JsonPropertyDescription("The largest a single source event fetched by the agent (fetch_events) may be, in "
                             + "bytes. Larger events are left out.")
    @JsonProperty("maxEventBytes")
    public int getMaxEventBytes() {
        return maxEventBytes;
    }

    @JsonPropertyDescription("The most streams the agent's stream_meta tool may read attributes for from the "
                             + "stream store in one call, for values the database no longer holds (or never "
                             + "held), such as the headers each part was received with.")
    @JsonProperty("maxStreamStoreReads")
    public int getMaxStreamStoreReads() {
        return maxStreamStoreReads;
    }

    @JsonPropertyDescription("The largest a tool call's arguments (Stroom's own tools or an MCP server's) may "
                             + "be, in bytes, once the content of the workspace files they name (with "
                             + "{\"$workspace\": \"<path>\"}) has been put in.")
    @JsonProperty("maxToolArgumentBytes")
    public long getMaxToolArgumentBytes() {
        return maxToolArgumentBytes;
    }

    @JsonPropertyDescription("The window an EQL sequence run by the agent (sequence_query) suggests when the user "
                             + "hasn't said how far apart its steps may be: the default answer of the question "
                             + "the user is asked, and the suggestion given over MCP. At most 24 hours.")
    @JsonProperty("eqlDefaultMaxspan")
    public StroomDuration getEqlDefaultMaxspan() {
        return eqlDefaultMaxspan;
    }

    @JsonPropertyDescription("The workers a streaming join run by the agent (sequence_query's stream engine) uses, "
                             + "each reading its own range of the join key's values from Elasticsearch: more "
                             + "finish sooner, and put as many times the search load on the cluster. 1 reads "
                             + "the join in one stream.")
    @JsonProperty("joinWorkers")
    public int getJoinWorkers() {
        return joinWorkers;
    }

    @JsonPropertyDescription("The most join keys a step of a streaming join may have for it to be read first and "
                             + "its keys pushed down as a terms filter on the other steps (e.g. a team's users), "
                             + "so the larger sides are cut before they stream. Batched under Elasticsearch's "
                             + "terms limit (65,536 by default).")
    @JsonProperty("joinPushDownKeys")
    public int getJoinPushDownKeys() {
        return joinPushDownKeys;
    }

    @JsonPropertyDescription("The most join keys a streaming join run by the agent may merge before it stops, "
                             + "keeping what it has found. A join estimated near it is asked about before it runs.")
    @JsonProperty("joinMaxKeys")
    public long getJoinMaxKeys() {
        return joinMaxKeys;
    }

    @JsonPropertyDescription("The most rows (events, and keys read as keys) a streaming join run by the agent may "
                             + "read from Elasticsearch before it stops, keeping what it has found. A join "
                             + "estimated near it is asked about before it runs.")
    @JsonProperty("joinMaxRows")
    public long getJoinMaxRows() {
        return joinMaxRows;
    }

    @JsonPropertyDescription("The longest a streaming join run by the agent (sequence_query's stream engine) may "
                             + "run when its estimate says it won't fit the query time limit and the user agrees "
                             + "(a form in the chat, run_anyway over MCP). Otherwise a join runs within the query "
                             + "time limit. Its workers share it; one past it stops, keeping what it has found.")
    @JsonProperty("joinTimeLimit")
    public StroomDuration getJoinTimeLimit() {
        return joinTimeLimit;
    }

    @JsonPropertyDescription("How long with no event from the user on a host ends an interval of an activity "
                             + "timeline (activity_timeline), marked uncertain, where the sources hold no lock, "
                             + "sleep or logoff event to end it. A call or a skill may give another.")
    @JsonProperty("timelineIdleCap")
    public StroomDuration getTimelineIdleCap() {
        return timelineIdleCap;
    }

    @JsonPropertyDescription("The most events an activity timeline (activity_timeline) reads from its sources for "
                             + "one user and period before it stops, keeping what it has read.")
    @JsonProperty("timelineMaxEvents")
    public int getTimelineMaxEvents() {
        return timelineMaxEvents;
    }

    @JsonPropertyDescription("The most characters of an item's text (a message, an AI chat prompt) an activity "
                             + "timeline's characterisation sends to the model, from its start, cut at a word.")
    @JsonProperty("characteriseExcerptChars")
    public int getCharacteriseExcerptChars() {
        return characteriseExcerptChars;
    }

    @JsonPropertyDescription("The questions (distinct texts) an activity timeline's characterisation sends to the "
                             + "model in one call, outside the chat's conversation.")
    @JsonProperty("characteriseBatchItems")
    public int getCharacteriseBatchItems() {
        return characteriseBatchItems;
    }

    @JsonPropertyDescription("The most events of a source whose Events XML an activity timeline's "
                             + "characterisation reads for their content (text, title, object) where the index "
                             + "holds none, spread over the period.")
    @JsonProperty("characteriseMaxItems")
    public int getCharacteriseMaxItems() {
        return characteriseMaxItems;
    }

    @JsonPropertyDescription("The most events whose Events XML an activity timeline (activity_timeline) reads to "
                             + "classify them, in time order; past it, the rest are classified by the index's "
                             + "fields and the result asks for a narrower period.")
    @JsonProperty("timelineMaxXmlEvents")
    public int getTimelineMaxXmlEvents() {
        return timelineMaxXmlEvents;
    }

    @JsonPropertyDescription("The calls an activity timeline's characterisation makes to the model at once, outside "
                             + "the chat's conversation: more is faster, and uses more of the model provider's rate "
                             + "limit at once.")
    @JsonProperty("characteriseWorkers")
    public int getCharacteriseWorkers() {
        return characteriseWorkers;
    }

    @JsonPropertyDescription("The most model calls an activity timeline makes at its Standard thoroughness, for "
                             + "characterising and its thematic spans together, outside the chat's conversation: "
                             + "past it, the rest is left to code (flagged days and the most recent weeks are asked "
                             + "about first). Thorough, which the user may choose, has no cap.")
    @JsonProperty("characteriseMaxCalls")
    public int getCharacteriseMaxCalls() {
        return characteriseMaxCalls;
    }

    @JsonPropertyDescription("The strongest links each session keeps in an activity timeline's characterisation, "
                             + "where sessions are linked by the significant terms they share before being grouped "
                             + "into themes: fewer is faster and uses less memory on long or busy timelines, "
                             + "and may split themes whose sessions share only common words. Links by a shared "
                             + "artifact (a file, page or similar) or by being close in time are always kept "
                             + "besides. At least 1.")
    @JsonProperty("characteriseTopLinks")
    public int getCharacteriseTopLinks() {
        return characteriseTopLinks;
    }

    @JsonPropertyDescription("The most people a population screen (compare_activity scope population) reads "
                             + "without asking first: past it, the user is shown the people, the pages to read "
                             + "and an estimated time and asked to proceed or narrow it (over MCP, the call "
                             + "needs run_anyway).")
    @JsonProperty("screenAskPeople")
    public int getScreenAskPeople() {
        return screenAskPeople;
    }

    @JsonPropertyDescription("The longest a population screen (compare_activity scope population) may run: it "
                             + "reads every person's daily profile in pages, showing its progress, until it ends "
                             + "or the user stops it.")
    @JsonProperty("screenTimeLimit")
    public StroomDuration getScreenTimeLimit() {
        return screenTimeLimit;
    }

    @JsonPropertyDescription("The most, in bytes, the pages a tool keeps in a chat's workspace to read again "
                             + "(a population screen's aggregates, for a re-screen to fetch only the new days) may "
                             + "hold: past it the pages kept longest ago are dropped first, said in the result, and "
                             + "fetched again when next needed. They are held apart from maxChatBytes and "
                             + "maxUserBytes, which they don't count towards.")
    @JsonProperty("maxKeptPagesBytes")
    public long getMaxKeptPagesBytes() {
        return maxKeptPagesBytes;
    }

    @Override
    public String toString() {
        return "AiWorkspaceConfig{" +
               "maxFileBytes=" + maxFileBytes +
               ", maxChatBytes=" + maxChatBytes +
               ", maxUserBytes=" + maxUserBytes +
               ", maxLinesPerRead=" + maxLinesPerRead +
               ", maxCharsPerRead=" + maxCharsPerRead +
               ", toolTimeLimit=" + toolTimeLimit +
               ", queryTimeLimit=" + queryTimeLimit +
               ", maxQueryLength=" + maxQueryLength +
               ", maxQueryRows=" + maxQueryRows +
               ", maxGroupedQueryRows=" + maxGroupedQueryRows +
               ", maxQueryResultFileBytes=" + maxQueryResultFileBytes +
               ", maxDictionaryWords=" + maxDictionaryWords +
               ", maxEventsPerFetch=" + maxEventsPerFetch +
               ", maxEventBytes=" + maxEventBytes +
               ", maxStreamStoreReads=" + maxStreamStoreReads +
               ", maxToolArgumentBytes=" + maxToolArgumentBytes +
               ", eqlDefaultMaxspan=" + eqlDefaultMaxspan +
               ", joinWorkers=" + joinWorkers +
               ", joinPushDownKeys=" + joinPushDownKeys +
               ", joinMaxKeys=" + joinMaxKeys +
               ", joinMaxRows=" + joinMaxRows +
               ", joinTimeLimit=" + joinTimeLimit +
               ", timelineIdleCap=" + timelineIdleCap +
               ", timelineMaxEvents=" + timelineMaxEvents +
               ", characteriseExcerptChars=" + characteriseExcerptChars +
               ", characteriseBatchItems=" + characteriseBatchItems +
               ", characteriseMaxItems=" + characteriseMaxItems +
               ", characteriseMaxCalls=" + characteriseMaxCalls +
               ", characteriseTopLinks=" + characteriseTopLinks +
               ", timelineMaxXmlEvents=" + timelineMaxXmlEvents +
               ", characteriseWorkers=" + characteriseWorkers +
               ", screenAskPeople=" + screenAskPeople +
               ", screenTimeLimit=" + screenTimeLimit +
               ", maxKeptPagesBytes=" + maxKeptPagesBytes +
               '}';
    }
}
