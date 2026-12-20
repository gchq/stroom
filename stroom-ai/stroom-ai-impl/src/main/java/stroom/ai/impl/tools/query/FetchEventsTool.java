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

package stroom.ai.impl.tools.query;

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.tools.AbstractWorkspaceTool;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolDescription;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.IntegerSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.streams.EventSegments;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.EventsFile;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Format;
import stroom.ai.impl.workspace.TableEngine.Query;
import stroom.ai.impl.workspace.TableEngine.Result;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.InputStreamProvider;
import stroom.data.store.api.Source;
import stroom.data.store.api.Store;
import stroom.meta.shared.Meta;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Fetches the source events behind the rows of a table, e.g. an attached dashboard table, into one XML file in the
/// workspace (see [EventsFile]), for search_events to search by XPath or text; or reads records from one stream
/// (raw input, Events XML, or a child part such as the receipt headers), whole records within a limit of
/// characters, with where to read on.
///
/// Events are read as the user: only streams of feeds they may see are read, and they need permission to view data.
/// What is read is data from anywhere, so the run counts as having read untrusted content.
public class FetchEventsTool extends AbstractWorkspaceTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FetchEventsTool.class);

    static final String LIMIT_ARG = "limit";
    static final String STREAM_ID_COLUMN = "StreamId";
    static final String EVENT_ID_COLUMN = "EventId";
    static final String DEFAULT_OUT = "/outputs/events.xml";
    static final String STREAM_ID_ARG = "stream_id";
    static final String FIRST_RECORD_ARG = "first_record";
    static final String PART_ARG = "part";
    static final String RECORD_COUNT_ARG = "record_count";
    static final String CHILD_TYPE_ARG = "child_type";
    static final String MAX_CHARS_ARG = "max_chars";
    static final int DEFAULT_RECORD_COUNT = 5;
    static final int MAX_RECORD_COUNT = 100;
    /// Records a call may read into a file (out): they take nothing from the conversation. Reading two 3,000-record raw
    /// streams 100 records a call would take 83 calls to scan them.
    static final int MAX_RECORD_COUNT_TO_FILE = 1_000;
    /// Characters of record data returned by default.
    static final int DEFAULT_MAX_CHARS = 60_000;
    static final int MIN_MAX_CHARS = 1_000;
    static final int MAX_MAX_CHARS = 200_000;
    /// Characters of record data a call may read into a file (out).
    static final int MAX_CHARS_TO_FILE = 2_000_000;
    // Set in a stream's records while they are read: true when they are a segmented stream's own records (e.g.
    // Events), each a document. Taken out before the result is returned.
    private static final String SEGMENTED_KEY = "_segmented";
    /// The result's key saying the records' binary data is shown shortened.
    static final String BINARY_SHORTENED_KEY = "binary_shortened";
    private static final String BINARY_SHORTENED_NOTE = "Binary data in the records (a data URI, a base64 or hex "
                                                        + "run, a byte array, a PEM block) is shown as a placeholder, "
                                                        + "«binary:<encoding>:<media type>:<size>:<characters>chars», "
                                                        + "a private key as «private-key:PEM»; the stream itself is "
                                                        + "unchanged.";

    private final Provider<Store> storeProvider;
    private final Provider<SecurityContext> securityContextProvider;
    private final AiAuditLog auditLog;
    private final StreamReader streamReader;

    /// @param workspace The chats' workspaces, which the tool reads and writes.
    /// @param storeProvider           Reads the streams.
    /// @param securityContextProvider Checks the user may read a stream.
    /// @param auditLog                Audits what is read.
    /// @param streamReader            Reads a stream's records.
    @Inject
    public FetchEventsTool(final ChatWorkspace workspace,
                           final Provider<Store> storeProvider,
                           final Provider<SecurityContext> securityContextProvider,
                           final AiAuditLog auditLog,
                           final StreamReader streamReader) {
        super(ToolName.FETCH_EVENTS, workspace);
        this.storeProvider = storeProvider;
        this.securityContextProvider = securityContextProvider;
        this.auditLog = auditLog;
        this.streamReader = streamReader;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .requires(AppPermission.VIEW_DATA_PERMISSION)
                .build();
    }

    @Override
    public boolean usesRunSlot() {
        // It reads many streams.
        return true;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.SEARCH;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(ToolDescription.builder()
                        .general("Fetches the source events behind the rows of a table with StreamId and EventId "
                                 + "columns")
                        .chatOnly(" (an attached dashboard or StroomQL table that isn't grouped, or a CSV made "
                                  + "from one with the table tool's out, to pick the rows)")
                        .general(" into one XML file: each event in a <stroom-event streamId=\"..\" "
                                 + "eventId=\"..\"> element.")
                        .chatOnly(" Then use search_events to get values from each event by XPath, or find text "
                                  + "in them, as a table.")
                        .general(" Only events the user may see are fetched, up to a limit an administrator sets; "
                                 + "the result says if any were left out. Or give stream_id instead to read records "
                                 + "from a stream: raw input, Events XML, or a child part such as the receipt "
                                 + "headers (child_type 'Meta Data'). Whole records within a limit of characters, "
                                 + "not of records: when fewer fit than asked, next_first_record says where to read "
                                 + "on.")
                        .build())
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PATH_ARG, ToolDescription.builder()
                                .general("The table")
                                .chatOnly(", e.g. /attachments/12.md")
                                .general(".")
                                .build())
                        .addIntegerProperty(LIMIT_ARG, "The most events to fetch, from the first rows.")
                        .addProperty(STREAM_ID_ARG, new IntegerSchema(ToolDescription.builder()
                                .general("Stream (meta) id to read records from")
                                .chatOnly(", e.g. from stream_meta")
                                .general(", in place of a table.")
                                .build()))
                        .addIntegerProperty(FIRST_RECORD_ARG, "With stream_id: zero-based index of the first "
                                                              + "record (default 0); of a raw stream, within the "
                                                              + "part, as step_records and review_coverage give "
                                                              + "it.")
                        .addIntegerProperty(PART_ARG, "With stream_id: the zero-based part of a raw stream of "
                                                      + "several (a file each), as step_records and "
                                                      + "review_coverage give it (default 0); with child_type, "
                                                      + "the first part whose child is read.")
                        .addIntegerProperty(RECORD_COUNT_ARG, "With stream_id: how many records (default "
                                                              + DEFAULT_RECORD_COUNT + ", at most "
                                                              + MAX_RECORD_COUNT + "; "
                                                              + StreamReader.thousands(MAX_RECORD_COUNT_TO_FILE)
                                                              + " with out).")
                        .addStringProperty(CHILD_TYPE_ARG, "With stream_id: read a child part instead, e.g. 'Meta "
                                                           + "Data' (receipt headers) or 'Context': a record "
                                                           + "per part, the part's own.")
                        .addIntegerProperty(MAX_CHARS_ARG, "With stream_id: characters of record data to return: "
                                                           + "leave the default (60,000) unless the user asks for "
                                                           + "more, for long records; up to 200,000 (with out, "
                                                           + "2,000,000, the default there).")
                        .addStringProperty(OUT_ARG, ToolDescription.builder()
                                .chatOnly("The file in /outputs/ to write the events to (default " + DEFAULT_OUT
                                          + "). With stream_id, the records are written there instead of "
                                          + "being returned (none is written without it): an Events stream's "
                                          + "as from a table, for search_events; others one after another.")
                                .build())
                        .build())
                .build();
    }

    @Override
    protected Duration timeLimit(final ToolCallContext context) {
        // Reading many streams can take longer than a workspace step.
        return limits(context).getQueryTimeLimit().getDuration();
    }

    @Override
    protected ToolResult run(final ToolCall request, final ToolCallContext context) {
        if (stringArg(request, STREAM_ID_ARG) != null) {
            return readStream(request, context);
        }
        if (stringArg(request, PATH_ARG) == null) {
            throw new WorkspaceException("Give path (a table with StreamId and EventId columns), or stream_id to "
                                         + "read records from one stream.");
        }
        final SessionWorkspace workspace = sessionWorkspace(context);
        final WorkspacePath path = pathArg(request, PATH_ARG);
        final WorkspacePath requestedOut = outArg(request);
        final WorkspacePath out = requestedOut != null
                ? requestedOut
                : WorkspacePath.parse(DEFAULT_OUT);
        workspace.checkWritable(out);
        if (!canViewData()) {
            throw new WorkspaceException("You don't have permission to view data, so events can't be fetched.");
        }
        final int maxEvents = limits(context).getMaxEventsPerFetch();
        final Integer limitArg = intArg(request, LIMIT_ARG);
        final int limit = limitArg == null
                ? maxEvents
                : Math.max(1, Math.min(limitArg, maxEvents));
        final Ids ids = readIds(workspace.localFile(path), Format.forPath(path), limit);

        final Counts counts = new Counts();
        final Path temp = workspace.tempFile();
        try {
            try (final Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                writer.write(EventsFile.start());
                for (final Map.Entry<Long, List<Long>> stream : ids.byStream().entrySet()) {
                    writeStream(writer, stream.getKey(), stream.getValue(), counts, context);
                }
                writer.write(EventsFile.end());
            }
            if (counts.written > 0) {
                workspace.write(out, temp, workspace.sourceDocUuid(path));
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            ChatWorkspace.deleteQuietly(temp);
            logView(context, counts);
        }
        final String coverage = CurrentResultsTool.coverage(workspace, path, ids.count() + ids.skipped())
                .orElse(null);
        return ToolResult.text(summary(out, ids, counts, coverage));
    }

    // --------------------------------------------------------------------------------
    // Reading one stream.
    // --------------------------------------------------------------------------------

    /// Reads records from one stream.
    private ToolResult readStream(final ToolCall request, final ToolCallContext context) {
        final long streamId = longArg(request, STREAM_ID_ARG);
        if (!canViewData()) {
            throw new WorkspaceException("You don't have permission to view data, so stream " + streamId
                                         + " can't be read.");
        }
        final int firstRecord = Math.max(0, Objects.requireNonNullElse(intArg(request, FIRST_RECORD_ARG), 0));
        final int part = Math.max(0, Objects.requireNonNullElse(intArg(request, PART_ARG), 0));
        final String childType = stringArg(request, CHILD_TYPE_ARG);
        // Records written to a file take nothing from the conversation, so more are read than are returned.
        final WorkspacePath out = outArg(request);
        final int maxRecords = out != null
                ? MAX_RECORD_COUNT_TO_FILE
                : MAX_RECORD_COUNT;
        final int askedFor = Math.max(1, Objects.requireNonNullElse(intArg(request, RECORD_COUNT_ARG),
                DEFAULT_RECORD_COUNT));
        final int recordCount = Math.min(maxRecords, askedFor);
        final SessionWorkspace workspace = out != null
                ? sessionWorkspace(context)
                : null;
        if (workspace != null) {
            workspace.checkWritable(out);
        }
        final Integer maxChars = intArg(request, MAX_CHARS_ARG);
        final int maxLimit = out != null
                ? MAX_CHARS_TO_FILE
                : MAX_MAX_CHARS;
        final int limit = maxChars == null
                ? (out != null
                        ? MAX_CHARS_TO_FILE
                        : DEFAULT_MAX_CHARS)
                : Math.max(MIN_MAX_CHARS, Math.min(maxLimit, maxChars));
        final Map<String, Object> result;
        try {
            result = readRecords(streamId, part, firstRecord, recordCount, childType, limit);
        } catch (final StreamReader.StreamReadException e) {
            throw new WorkspaceException(e.getMessage());
        } finally {
            auditLog.streamsViewed(context.session(), List.of(streamId), "Read records of stream " + streamId
                                                                         + " with the " + ToolName.FETCH_EVENTS.id()
                                                                         + " tool");
        }
        shortenBinary(result);
        final boolean segmented = Boolean.TRUE.equals(result.remove(SEGMENTED_KEY));
        if (askedFor > maxRecords) {
            sayCapped(result, firstRecord, askedFor, maxRecords, out != null);
        }
        Map<String, Object> chatOutline = null;
        if (workspace != null) {
            writeRecords(workspace, out, result, segmented
                    ? streamId
                    : null, firstRecord);
        } else {
            // A client outside Stroom takes only so much of a result; Stroom AI's chat keeps a large result itself,
            // and gives its model the outline in the result's stub.
            final FetchEventsOutline.Read read = new FetchEventsOutline.Read(streamId, part, childType, segmented);
            chatOutline = LargeResults.forCaller(context.caller(), result,
                    (caller, said, most) -> FetchEventsOutline.outlineIfLarge(caller, context.workspace(), read,
                            said, most));
        }
        return ToolResult.text(JsonUtil.writeValueAsString(result, false)).withStructuredContent(result)
                .withChatOutline(chatOutline);
    }

    /// Says in the result that fewer records were read than asked for, because of the most a call reads, and where
    /// to read on. Otherwise an agent asking for 170 records, given 100 without a word, reads on from 170, leaving
    /// gaps it finds only by counting.
    ///
    /// @param result      The result of the read, changed in place.
    /// @param firstRecord The zero-based index of the first record asked for.
    /// @param askedFor    The records asked for.
    /// @param maxRecords  The most a call reads.
    /// @param toFile      True if the records go to a file (out).
    static void sayCapped(final Map<String, Object> result,
                          final int firstRecord,
                          final int askedFor,
                          final int maxRecords,
                          final boolean toFile) {
        final int read = result.get("records") instanceof final List<?> list
                ? list.size()
                : 0;
        final long total = result.get("total_records") instanceof final Number number
                ? number.longValue()
                : -1;
        final String most = "at most " + StreamReader.thousands(maxRecords) + " records a call"
                            + (toFile
                ? ""
                : " (" + StreamReader.thousands(MAX_RECORD_COUNT_TO_FILE) + " with out, to a file)");
        // A hint already there (a character limit, or past the end) says more about where to go on.
        if (read < maxRecords || result.containsKey("hint")) {
            result.put("record_count_capped", "Asked for " + StreamReader.thousands(askedFor) + ": " + most + ".");
            return;
        }
        final int next = firstRecord + read;
        result.put("record_count_capped", "Asked for " + StreamReader.thousands(askedFor) + ", read "
                                          + StreamReader.thousands(read) + ": "
                                          + most + ".");
        if (total < 0 || next < total) {
            result.put("next_first_record", next);
            result.put("hint", "Read on with first_record=" + next + ", not " + (firstRecord + askedFor)
                               + ", or records are missed.");
        }
    }

    // Writes the records read to the file in place of them in the result, which says where they are: an Events
    // stream's records (each a document of its own, with its own XML declaration) as fetch_events writes events from
    // a table, so search_events reads them; anything else one after another, as read.
    private static void writeRecords(final SessionWorkspace workspace,
                                     final WorkspacePath out,
                                     final Map<String, Object> result,
                                     final Long segmentedStreamId,
                                     final int firstRecord) {
        final List<String> records = result.get("records") instanceof final List<?> list
                ? list.stream().map(String::valueOf).toList()
                : List.of();
        final boolean asEvents = segmentedStreamId != null && !records.isEmpty() && records.stream()
                .allMatch(FetchEventsTool::isXml);
        if (asEvents) {
            workspace.write(out, eventsFile(segmentedStreamId, firstRecord, records), null);
        } else {
            workspace.write(out, String.join("\n", records) + (records.isEmpty()
                    ? ""
                    : "\n"), null);
        }
        result.remove("records");
        result.put("records_read", records.size());
        result.put("out", out.toString());
        result.put("note", asEvents
                ? "The events are in " + out + ", each in a <" + EventsFile.EVENT_ELEMENT + " streamId=\"..\" "
                  + "eventId=\"..\"> element, as from a table: use search_events on it to get values by XPath or "
                  + "find text, per event, or grep or read_file."
                : "The records are in " + out + ", one after another: use grep, read_file or xpath on it.");
    }

    /// @param streamId    The segmented stream the records are of.
    /// @param firstRecord The zero-based index of the first record.
    /// @param records     The records read from it, in order, each a document.
    /// @return The file's text, as [EventsFile] has it: record index `n` is event `n + 1`, as the table form (and
    /// the index's EventId) numbers it, since segment 0 of the stream is its header.
    static String eventsFile(final long streamId, final int firstRecord, final List<String> records) {
        final StringBuilder sb = new StringBuilder(EventsFile.start());
        for (int i = 0; i < records.size(); i++) {
            sb.append(EventsFile.element(streamId, (long) firstRecord + i + 1, records.get(i)));
        }
        return sb.append(EventsFile.end()).toString();
    }

    // True if the record is XML (after any byte order mark and white space), not text.
    private static boolean isXml(final String record) {
        return record.replace("\uFEFF", "").stripLeading().startsWith("<");
    }

    /// The records' binary data (a data URI, a base64 run...) each shown as its placeholder ([BinaryText]: otherwise
    /// some 60,000 characters of an image's base64 can go into the conversation), said in
    /// the result; the stream itself is unchanged.
    ///
    /// @param result The records read, changed in place.
    static void shortenBinary(final Map<String, Object> result) {
        if (!(result.get("records") instanceof final List<?> records)) {
            return;
        }
        final List<Object> shortened = new ArrayList<>(records.size());
        boolean changed = false;
        for (final Object record : records) {
            final Object kept = record instanceof final String text
                    ? BinaryText.shorten(text)
                    : record;
            changed = changed || kept != record;
            shortened.add(kept);
        }
        if (changed) {
            result.put("records", shortened);
            result.put(BINARY_SHORTENED_KEY, BINARY_SHORTENED_NOTE);
        }
    }

    /// @return The records of the stream's first part, with where to read on.
    Map<String, Object> readRecords(final long streamId,
                                    final int firstRecord,
                                    final int recordCount,
                                    final String childType,
                                    final int limit) {
        return readRecords(streamId, 0, firstRecord, recordCount, childType, limit);
    }

    /// @return The records, with where to read on: of a raw stream, those of the part given, split from its text
    /// and numbered as a pipeline numbers them. Otherwise record 9,000 of part 0 of a two-part CSV stream, as
    /// review_coverage gives it, would be read as Stroom's record 9,000, which a raw stream doesn't have, and the agent
    /// given the part's start, header and all, twice.
    Map<String, Object> readRecords(final long streamId,
                                    final int part,
                                    final int firstRecord,
                                    final int recordCount,
                                    final String childType,
                                    final int limit) {
        List<String> records;
        StreamReader.Fetched first;
        // A child held a record a part (Meta Data, Context) is read by part: the part asked for, else firstRecord.
        final int start = childType != null && part > 0
                ? part
                : firstRecord;
        try {
            final StreamReader.Records read = streamReader.readRecords(streamId, start, recordCount, childType,
                    limit);
            records = read.records();
            first = read.first();
        } catch (final StreamReader.StreamReadException e) {
            if (childType != null || !NullSafe.string(e.getMessage()).contains(StreamReader.UNDECODABLE)) {
                throw e;
            }
            // Bytes its feed's character set can't decode: Stroom won't show the text. Read as a pipeline reads
            // it, through the bytes, each such byte replaced (StreamCharsets); the records are split from that
            // text below.
            final String text = streamReader.cachedRawText(streamId, StreamReader.MAX_SAMPLE_CHARS).text();
            final Meta meta = streamReader.meta(streamId);
            records = List.of(text.substring(0, Math.min(text.length(), limit)));
            first = new StreamReader.Fetched(meta.getFeedName(), meta.getTypeName(), null, false, 1L, null,
                    List.of());
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("stream_id", streamId);
        result.put("feed", first.feedName());
        result.put("type", first.streamTypeName());
        result.put("first_record", firstRecord);
        result.put("total_records", first.totalItems());
        result.put("available_child_types", first.availableChildTypes());
        result.put("records", records);
        if (childType == null && first.segmented()
            && !StreamTypeNames.ALL_HARD_CODED_RAW_STREAM_TYPE_NAMES.contains(first.streamTypeName())) {
            result.put(SEGMENTED_KEY, true);
        }
        final Map<String, Object> report = childType == null
                ? streamReader.charsetReport(streamId)
                : null;
        if (report != null) {
            result.put("undecodable_bytes", report);
        }
        if (childType != null && !first.segmented()) {
            final Map<String, Object> byPart = childByPart(streamId, childType, start, records, first.totalItems());
            result.putAll(byPart);
            if (byPart.containsKey("hint")) {
                return result;
            }
        }
        if (childType == null && !first.segmented()) {
            // A raw stream: Stroom holds each part as one record, whatever it holds.
            final int parts = streamReader.partCount(streamId);
            if (parts > 1) {
                result.put("parts", parts);
                result.put("part", part);
            }
            if (part >= parts) {
                result.put("records", List.of());
                result.put("hint", "Stream " + streamId + " has " + parts + " part(s): part runs from 0 to "
                                   + (parts - 1) + ".");
                return result;
            }
            final Map<String, Object> split = streamReader.splitRaw(streamId, part, firstRecord, recordCount,
                    limit);
            if (split != null) {
                result.putAll(split);
                // The records' container is for reading records back in it, not the agent's.
                result.remove(StreamReader.CONTAINER);
                records = castList(split.get("records"));
                if (records.isEmpty()) {
                    return result;
                }
            } else if (parts > 1) {
                // A part of one record: its text (Stroom counts the parts as its records).
                final String text = streamReader.cachedRawText(streamId, part, StreamReader.MAX_SAMPLE_CHARS).text();
                records = List.of(text.substring(0, Math.min(text.length(), limit)));
                result.put("records", records);
                result.put("total_records", 1);
            }
        }
        final long total = result.get("total_records") instanceof final Number number
                ? number.longValue()
                : 0;
        if (records.stream().mapToInt(String::length).sum() >= limit) {
            result.put("truncated", true);
            result.put("hint", "Record data was trimmed at " + StreamReader.thousands(limit) + " characters: read "
                               + "fewer records at a time"
                               + (limit < MAX_MAX_CHARS
                    ? ", or, if the user asks for more, max_chars (up to 200,000)"
                    : "")
                               + ".");
        } else if (records.size() < recordCount && start + records.size() < total) {
            // The size limit was reached before the next whole record: the rest from where this stops.
            final int next = start + records.size();
            result.put("next_first_record", next);
            result.put("hint", records.size() + " whole records fit in " + StreamReader.thousands(limit)
                               + " characters (a limit of characters, not of records); read on with first_record="
                               + next + ". survey_feed reads a stream's records without this limit.");
        }
        return result;
    }

    // What to say of a child read by part: the parts its records are, or, past the last part, that it has no more.
    private static Map<String, Object> childByPart(final long streamId,
                                                   final String childType,
                                                   final int start,
                                                   final List<String> records,
                                                   final Long parts) {
        final Map<String, Object> result = new LinkedHashMap<>();
        final long count = Objects.requireNonNullElse(parts, 1L);
        result.put("first_record", start);
        if (count <= 1) {
            return result;
        }
        result.put("parts", count);
        if (records.isEmpty()) {
            result.put("hint", "Stream " + streamId + " has " + count + " part(s), each with its own '" + childType
                               + "': part (or first_record) runs from 0 to " + (count - 1) + ".");
            return result;
        }
        result.put("records_are", "'" + childType + "' of part(s) " + start + " to " + (start + records.size() - 1)
                                  + ", a record a part (record n is part n), each as that part was received");
        return result;
    }

    @SuppressWarnings("unchecked")
    private static List<String> castList(final Object value) {
        return (List<String>) value;
    }

    private long longArg(final ToolCall request, final String name) {
        final String value = stringArg(request, name);
        try {
            return Long.parseLong(value.replace(",", ""));
        } catch (final NumberFormatException e) {
            throw new WorkspaceException("'" + value + "' isn't a stream id: give a whole number, e.g. from "
                                         + "stream_meta.");
        }
    }

    /// Records in the audit log the streams events were read from.
    private void logView(final ToolCallContext context, final Counts counts) {
        if (counts.streams.isEmpty()) {
            return;
        }
        auditLog.streamsViewed(context.session(), counts.streams, "Read " + counts.written + " event(s) from "
                                                     + counts.streams.size() + " stream(s) with the "
                                                     + ToolName.FETCH_EVENTS.id()
                                                     + " tool");
    }

    /// Writes the events of one stream, reading its header and footer once.
    private void writeStream(final Writer writer,
                             final long streamId,
                             final List<Long> eventIds,
                             final Counts counts,
                             final ToolCallContext context) throws IOException {
        final int maxBytes = limits(context).getMaxEventBytes();
        try (final Source source = storeProvider.get().openSource(streamId);
                final InputStreamProvider provider = source.get(0)) {
            final long segments = segmentCount(provider);
            // Segment 0 is the header and the last the footer, so events are 1 to segments - 2.
            if (segments < 3) {
                counts.notEvents += eventIds.size();
                return;
            }
            final String header = readSegment(provider, 0, maxBytes);
            final String footer = readSegment(provider, segments - 1, maxBytes);
            for (final long eventId : eventIds) {
                ToolDeadline.check();
                if (eventId < 1 || eventId > segments - 2) {
                    counts.missing++;
                    continue;
                }
                final String event = readSegment(provider, eventId, maxBytes);
                if (event == null || header == null || footer == null) {
                    counts.tooBig++;
                    continue;
                }
                writer.write(EventsFile.element(streamId, eventId, header + event + footer));
                counts.written++;
                counts.streams.add(streamId);
            }
        } catch (final ToolTimeoutException e) {
            throw e;
        } catch (final RuntimeException e) {
            // E.g. a stream of a feed the user may not see, or one that has been deleted.
            LOGGER.debug(() -> "Unable to read stream " + streamId + ": " + e.getMessage(), e);
            counts.unreadable += eventIds.size();
        }
    }

    private static long segmentCount(final InputStreamProvider provider) throws IOException {
        return EventSegments.count(provider);
    }

    // True if the user may view data, as the Data screen needs; false if they may not, or if checking fails (failing
    // closed, as the other tools' checks do).
    private boolean canViewData() {
        try {
            return securityContextProvider.get().hasAppPermission(AppPermission.VIEW_DATA_PERMISSION);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to check the View Data permission", e);
            return false;
        }
    }

    /// @return The segment's text, or null if it is larger than the limit.
    private static String readSegment(final InputStreamProvider provider,
                                      final long segment,
                                      final int maxBytes) throws IOException {
        return EventSegments.read(provider, segment, maxBytes);
    }

    /// @return The stream and event ids of the table's rows, in order, without repeats, up to the limit.
    static Ids readIds(final Path table, final Format format, final int limit) {
        final Result result = TableEngine.run(table, format,
                new Query(null, null, null, null, false, false, null, null));
        final int streamColumn = indexOf(result.columns(), STREAM_ID_COLUMN);
        final int eventColumn = indexOf(result.columns(), EVENT_ID_COLUMN);
        if (streamColumn < 0 || eventColumn < 0) {
            throw new WorkspaceException("The table has no " + STREAM_ID_COLUMN + " and " + EVENT_ID_COLUMN
                                         + " columns, so its rows can't be traced to events. A grouped table "
                                         + "has none; ask for the table without grouping.");
        }
        final Set<List<Long>> seen = new LinkedHashSet<>();
        int skipped = 0;
        int more = 0;
        for (final List<String> row : result.rows()) {
            final Long streamId = parseId(row.get(streamColumn));
            final Long eventId = parseId(row.get(eventColumn));
            if (streamId == null || eventId == null) {
                skipped++;
            } else if (!seen.contains(List.of(streamId, eventId))) {
                if (seen.size() < limit) {
                    seen.add(List.of(streamId, eventId));
                } else {
                    more++;
                }
            }
        }
        final Map<Long, List<Long>> byStream = new LinkedHashMap<>();
        for (final List<Long> id : seen) {
            byStream.computeIfAbsent(id.get(0), k -> new ArrayList<>()).add(id.get(1));
        }
        // In the order they are stored, so reading moves forward through each stream: stored data is compressed
        // in blocks, and reading out of order would decompress the same block again.
        byStream.values().forEach(Collections::sort);
        return new Ids(byStream, seen.size(), skipped, more);
    }

    private static int indexOf(final List<String> columns, final String name) {
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).strip().equalsIgnoreCase(name)) {
                return i;
            }
        }
        return -1;
    }

    private static Long parseId(final String value) {
        try {
            final long id = Long.parseLong(value.strip().replace(",", ""));
            return id > 0
                    ? id
                    : null;
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static String summary(final WorkspacePath out,
                                  final Ids ids,
                                  final Counts counts,
                                  final String coverage) {
        final StringBuilder sb = new StringBuilder();
        if (counts.written > 0) {
            sb.append(String.format(Locale.ROOT, "Wrote %d event(s) from %d stream(s) to %s. Use search_events "
                                                 + "on it to get values by XPath or find text, per event.",
                    counts.written, counts.streams.size(), out));
        } else {
            sb.append("No events could be fetched.");
        }
        // On the first line, so a pipeline's log of this step keeps it.
        if (coverage != null) {
            sb.append(' ').append(coverage);
        }
        note(sb, ids.more(), "more row(s) were left out, over the limit; fetch them with a filtered table");
        note(sb, ids.skipped(), "row(s) had no stream or event id");
        note(sb, counts.unreadable, "event(s) couldn't be read: the streams may be of feeds you can't see, "
                                    + "or deleted");
        note(sb, counts.missing, "event(s) weren't in their streams");
        note(sb, counts.notEvents, "row(s) were of streams that don't hold separate events");
        note(sb, counts.tooBig, "event(s) were too large to fetch");
        return sb.toString();
    }

    private static void note(final StringBuilder sb, final long count, final String text) {
        if (count > 0) {
            sb.append(' ').append(count).append(' ').append(text).append('.');
        }
    }

    /// @param byStream The event ids of each stream, in order, with the streams in the order they were first seen.
    /// @param count    How many events there are.
    /// @param skipped  How many rows had no usable ids.
    /// @param more     How many more events there were, over the limit.
    record Ids(Map<Long, List<Long>> byStream, int count, int skipped, int more) {

    }

    private static class Counts {

        private int written;
        private int unreadable;
        private int missing;
        private int notEvents;
        private int tooBig;
        private final Set<Long> streams = new LinkedHashSet<>();
    }
}
