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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.sample.PartSampler;
import stroom.ai.impl.tools.sample.RecordLengths;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.RecordStream;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.data.shared.DataInfoSection;
import stroom.data.shared.DataType;
import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.DataService;
import stroom.data.store.api.InputStreamProvider;
import stroom.data.store.api.SegmentInputStream;
import stroom.data.store.api.Source;
import stroom.data.store.api.Store;
import stroom.feed.api.FeedProperties;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.AttributeMapUtil;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.shared.AbstractFetchDataResult;
import stroom.pipeline.shared.FetchDataRequest;
import stroom.pipeline.shared.FetchDataRequest.DisplayMode;
import stroom.pipeline.shared.FetchDataResult;
import stroom.pipeline.shared.SourceLocation;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.task.api.TaskTerminatedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Count;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Finds and reads streams for the tools, as the user: their meta, their records (raw input, Events XML, or a
/// child part such as the receipt headers), a raw stream's text, and the attributes a raw stream carries.
///
/// Meta is found through [MetaService], which only finds streams of feeds the user may view. Records are read
/// through [DataService], as the data viewer reads them, which needs the View Data permission. A raw stream's text
/// is read through the stream store, which checks the user may view the stream's feed when it opens it, decoded
/// with the feed's encoding as a pipeline decodes it (see [StreamCharsets]); the store doesn't check the View Data
/// permission the data viewer needs, so that is checked here, before any stream's text (raw, cached or an Error
/// stream's) is read, whatever its caller checked. Each caller logs what it read.
@Singleton
public class StreamReader {

    // What Stroom says of a stream it won't read yet, being written.
    private static final Pattern LOCKED = Pattern.compile("locked stream|with valid status",
            Pattern.CASE_INSENSITIVE);
    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StreamReader.class);

    /// What the data viewer says of a stream with bytes its feed's character set can't decode.
    public static final String UNDECODABLE = "Unable to decode";
    /// The key, in [#splitRaw(long, int, int, int, int)]'s result, of the container the part holds its records in
    /// ([RecordSplitter#container]): a JSON array, the object wrapping one, an XML document's root.
    public static final String CONTAINER = "container";
    /// The key, in [#splitRawEach(long, int, Collection, int)]'s result for a record, set when the call's time ran
    /// out before the part was read through to it.
    public static final String TIMED_OUT = "timed_out";
    /// How long a raw stream's text is kept between calls: a stream never changes, and the same sample is read on every
    /// attempt at a mapping (rather than each attempt reading it from Stroom again).
    static final long SAMPLE_TTL_MS = 900_000L;
    /// The most text kept, in all.
    static final long SAMPLE_CACHE_CHARS = 64_000_000L;
    /// The most reports of undecodable bytes kept.
    static final int MAX_REPORTS = 500;
    /// The most characters of a raw stream read to split it into records (as a survey reads a sample).
    public static final int MAX_SAMPLE_CHARS = 1_000_000;
    /// The most records a raw stream is split into.
    static final int MAX_SPLIT_RECORDS = 1_000_000;
    /// The formats [RecordSplitter] reads a record a line: a head's records are then its lines as they are in the
    /// stream, and a record past the head is read through the part. Named by the profiler's and splitter's format
    /// constants.
    static final Set<String> LINE_FORMATS = Set.of(RecordSplitter.XML_FRAGMENTS, RecordSplitter.JSON_LINES,
            SampleProfiler.KEY_VALUE_FORMAT, RecordSplitter.DELIMITED, SampleProfiler.SYSLOG_3164_FORMAT,
            SampleProfiler.SYSLOG_5424_FORMAT, SampleProfiler.CEF_FORMAT, SampleProfiler.LEEF_FORMAT,
            RecordSplitter.UNKNOWN_TEXT);

    private static final Pattern PREFIXED_ROOT = Pattern.compile(
            "^\\s*(?:<\\?xml[^>]*\\?>\\s*)?<([\\w.-]+):([\\w.-]+)[\\s/>]");
    private static final int MAX_BYTES_PER_CHAR = 4;
    /// How many times a head's characters, as stored, are read at most to give its characters with its binary data
    /// shortened ([#readHead]).
    static final int HEAD_READ_FACTOR = 16;
    private static final int CHUNK_CHARS = 64 * 1024;

    private final Provider<MetaService> metaServiceProvider;
    private final Provider<DataService> dataServiceProvider;
    private final Provider<Store> storeProvider;
    private final Provider<FeedProperties> feedPropertiesProvider;
    private final Provider<SecurityContext> securityContextProvider;
    private final LongSupplier clock;
    private final long cacheChars;
    private final Map<List<Object>, Cached> texts = new LinkedHashMap<>();
    private final Map<Long, Map<String, Object>> reports = new LinkedHashMap<>();

    /// @param metaServiceProvider     Finds the streams, as the user.
    /// @param dataServiceProvider     Fetches their records and reads their attributes.
    /// @param storeProvider           Reads their raw data.
    /// @param feedPropertiesProvider  Gives each feed's encoding.
    /// @param securityContextProvider Checks the user may view data.
    @Inject
    public StreamReader(final Provider<MetaService> metaServiceProvider,
                        final Provider<DataService> dataServiceProvider,
                        final Provider<Store> storeProvider,
                        final Provider<FeedProperties> feedPropertiesProvider,
                        final Provider<SecurityContext> securityContextProvider) {
        this(metaServiceProvider, dataServiceProvider, storeProvider, feedPropertiesProvider,
                securityContextProvider, System::currentTimeMillis);
    }

    /// As the injected constructor, with the clock given, for tests.
    StreamReader(final Provider<MetaService> metaServiceProvider,
                 final Provider<DataService> dataServiceProvider,
                 final Provider<Store> storeProvider,
                 final Provider<FeedProperties> feedPropertiesProvider,
                 final Provider<SecurityContext> securityContextProvider,
                 final LongSupplier clock) {
        this(metaServiceProvider, dataServiceProvider, storeProvider, feedPropertiesProvider, securityContextProvider,
                clock, SAMPLE_CACHE_CHARS);
    }

    /// As the injected constructor, with the clock and the most text kept given, for tests.
    StreamReader(final Provider<MetaService> metaServiceProvider,
                 final Provider<DataService> dataServiceProvider,
                 final Provider<Store> storeProvider,
                 final Provider<FeedProperties> feedPropertiesProvider,
                 final Provider<SecurityContext> securityContextProvider,
                 final LongSupplier clock,
                 final long cacheChars) {
        this.metaServiceProvider = metaServiceProvider;
        this.dataServiceProvider = dataServiceProvider;
        this.storeProvider = storeProvider;
        this.feedPropertiesProvider = feedPropertiesProvider;
        this.securityContextProvider = securityContextProvider;
        this.clock = clock;
        this.cacheChars = cacheChars;
    }

    // --------------------------------------------------------------------------------
    // Meta.
    // --------------------------------------------------------------------------------

    /// @param expression The search.
    /// @param limit      The most streams to find.
    /// @param newestFirst True for the newest first, false for the oldest.
    /// @return The streams found, of feeds the user may view, with their meta values.
    public ResultPage<MetaRow> find(final ExpressionOperator expression, final int limit, final boolean newestFirst) {
        final FindMetaCriteria criteria = new FindMetaCriteria(expression);
        criteria.setPageRequest(new PageRequest(0, limit));
        criteria.setSort(MetaFields.FIELD_ID, newestFirst, false);
        return metaServiceProvider.get().findRows(criteria);
    }

    /// @param streamId A stream (meta) id.
    /// @return The stream's meta and meta values, whatever its status, if it exists and the user may view its
    /// feed.
    public Optional<MetaRow> metaRow(final long streamId) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addIdTerm(MetaFields.ID, Condition.EQUALS, streamId)
                .build();
        return NullSafe.list(NullSafe.get(find(expression, 1, true), ResultPage::getValues)).stream().findFirst();
    }

    /// @param streamId A stream (meta) id.
    /// @return The stream's meta.
    /// @throws StreamReadException if there is no such stream, or the user may not view its feed.
    public Meta meta(final long streamId) {
        return metaRow(streamId)
                .map(MetaRow::getMeta)
                .orElseThrow(() -> new StreamReadException("No stream with id " + streamId));
    }

    /// @param streamId A stream (meta) id.
    /// @param limit    The most to find.
    /// @return The streams produced from it (e.g. the Events and Error streams from a Raw Events stream), newest
    /// first, whatever their status.
    public List<MetaRow> children(final long streamId, final int limit) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addIdTerm(MetaFields.PARENT_ID, Condition.EQUALS, streamId)
                .build();
        return NullSafe.list(NullSafe.get(find(expression, limit, true), ResultPage::getValues));
    }

    // --------------------------------------------------------------------------------
    // Records.
    // --------------------------------------------------------------------------------

    /// Up to `count` records from `first`, within a character budget.
    ///
    /// Stroom returns one record per fetch from a segmented stream (e.g. Events), whatever count is asked for, so
    /// segmented streams are read record by record. A raw stream is one record.
    ///
    /// @param streamId  The stream.
    /// @param first     The zero-based index of the first record.
    /// @param count     The most records.
    /// @param childType A child part to read instead (e.g. `Meta Data` or `Context`), or null.
    /// @param budget    The most characters of record data.
    /// @return The records, and what the first fetch said of the stream.
    /// @throws StreamReadException if Stroom could not read the stream, saying why.
    public Records readRecords(final long streamId,
                               final long first,
                               final int count,
                               final String childType,
                               final int budget) {
        Fetched fetched = fetch(streamId, 0, first, childType);
        if (!fetched.errors().isEmpty()) {
            throw couldNotRead(streamId, String.join("; ", fetched.errors()));
        }
        final long total = Math.max(1, fetched.totalItems() == null
                ? 1
                : fetched.totalItems());
        // A child the data viewer holds as one record a part (e.g. Meta Data, each part's receipt headers): its records
        // are the stream's parts, read by part. Otherwise fetch_events childType 'Meta Data' gives part 0's headers for
        // every firstRecord and part asked, of a five-part stream whose parts came from five hosts.
        final boolean byPart = childType != null && !fetched.segmented();
        if (byPart && first >= total) {
            return new Records(List.of(), fetched);
        }
        if (byPart && first > 0) {
            fetched = fetch(streamId, first, 0, childType);
            if (!fetched.errors().isEmpty()) {
                throw couldNotRead(streamId, String.join("; ", fetched.errors()));
            }
        }
        final Fetched firstFetched = fetched;
        final List<String> records = new ArrayList<>();
        int used = 0;
        long index = first;
        while (true) {
            final String whole = NullSafe.string(fetched.data());
            if ((fetched.segmented() || byPart) && !records.isEmpty() && whole.length() > budget - used) {
                // An event cut at the budget is not well-formed XML: validated, it gives "attributes construct error".
                // It is left for the next page (first_record) rather than returned cut; only a first record is ever
                // cut.
                return new Records(records, firstFetched);
            }
            final String data = whole.substring(0, Math.min(whole.length(), Math.max(0, budget - used)));
            records.add(fetched.segmented()
                    ? rootClosed(data)
                    : data);
            used += data.length();
            index++;
            if (records.size() >= count || index >= total || used >= budget || !(fetched.segmented() || byPart)) {
                return new Records(records, firstFetched);
            }
            fetched = byPart
                    ? fetch(streamId, index, 0, childType)
                    : fetch(streamId, 0, index, childType);
        }
    }

    /// @param streamId  The stream.
    /// @param record    The zero-based index of the record (of the first part).
    /// @param childType A child part to read instead, or null.
    /// @return What the data viewer gives for one record, as text.
    public Fetched fetch(final long streamId, final long record, final String childType) {
        return fetch(streamId, 0, record, childType);
    }

    /// @param streamId  The stream.
    /// @param part      The zero-based index of the part.
    /// @param record    The zero-based index of the record within the part (of a segmented stream; the data
    ///                  viewer gives a part of any other stream as one record).
    /// @param childType A child part to read instead, or null.
    /// @return What the data viewer gives for one record, as text.
    public Fetched fetch(final long streamId, final long part, final long record, final String childType) {
        final SourceLocation location = SourceLocation.builder(streamId)
                .withPartIndex(part)
                .withRecordIndex(record)
                .withChildStreamType(childType)
                .build();
        final FetchDataRequest request = new FetchDataRequest(location, 1L, null, false, Severity.SEVERITIES,
                DisplayMode.TEXT);
        final AbstractFetchDataResult result = dataServiceProvider.get().fetch(request);
        final String data = result instanceof final FetchDataResult dataResult
                ? dataResult.getData()
                : null;
        final boolean segmented = result instanceof final FetchDataResult dataResult
                                  && DataType.SEGMENTED.equals(dataResult.getDataType());
        return new Fetched(result.getFeedName(), result.getStreamTypeName(), data, segmented,
                NullSafe.get(result.getTotalItemCount(), Count::getCount),
                childTypes(result),
                NullSafe.list(result.getErrors()));
    }

    // The child streams the data viewer says the stream has. For a processed Events stream the set can hold a null,
    // which List.copyOf refuses (check_events would fail on every Events stream).
    private static List<String> childTypes(final AbstractFetchDataResult result) {
        return result.getAvailableChildStreamTypes() == null
                ? null
                : result.getAvailableChildStreamTypes().stream()
                        .filter(Objects::nonNull)
                        .toList();
    }

    /// A segmented record as a well-formed document. Stroom wraps each record in the stream's root element, but
    /// closes a prefixed root (`<evt:Events>`, written by an XSLT with a namespace prefix) by its local name alone
    /// (`</Events>`).
    ///
    /// @param record A record.
    /// @return It with its root closed by its own name.
    public static String rootClosed(final String record) {
        final Matcher matcher = PREFIXED_ROOT.matcher(record);
        if (!matcher.find()) {
            return record;
        }
        final String prefix = matcher.group(1);
        final String local = matcher.group(2);
        final String body = record.stripTrailing();
        final String close = "</" + local + ">";
        if (body.endsWith(close)) {
            return body.substring(0, body.length() - close.length()) + "</" + prefix + ":" + local + ">"
                   + record.substring(body.length());
        }
        return record;
    }

    // --------------------------------------------------------------------------------
    // Raw text.
    // --------------------------------------------------------------------------------

    /// A raw stream's text (its first part), up to `maxChars` and then cut at a line end, decoded with its feed's
    /// encoding as a pipeline decodes it: each byte the encoding can't decode is replaced, and what was replaced is
    /// remembered for the stream (see [#charsetReport(long)]).
    ///
    /// @param streamId The stream.
    /// @param maxChars The most characters.
    /// @return The text, and whether it was cut short.
    /// @throws StreamReadException if the stream can't be read.
    public RawText rawText(final long streamId, final int maxChars) {
        return rawText(streamId, 0, maxChars);
    }

    /// As [#rawText(long, int)], of one part of the stream.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @param maxChars The most characters.
    /// @return The text, and whether it was cut short.
    /// @throws StreamReadException if the stream can't be read.
    public RawText rawText(final long streamId, final int part, final int maxChars) {
        final RawHead head = readHead(streamId, part, maxChars);
        return new RawText(head.text(), head.truncated());
    }

    /// @param streamId A stream.
    /// @return How many parts it has (a stream of several files received at once has a part each).
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public int partCount(final long streamId) {
        requireViewData(streamId);
        try (final Source source = storeProvider.get().openSource(streamId)) {
            return (int) Math.min(Integer.MAX_VALUE, Math.max(1, source.count()));
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read stream {}: {}", streamId, e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
    }

    /// Records of one part of a raw stream held a record a line, read through from the part's start
    /// ([RecordStream]): a record any way in, however big the part, as a pipeline numbers them (step_records' and
    /// review_coverage's `part` and `record`). Reading stops, with what is read so far, when the call's time is
    /// nearly up.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @param quote    The quote of delimited text whose quoted values may hold new lines, or null.
    /// @param header   True if the part starts with a header line, not counted as a record.
    /// @param first    The zero-based index of the first record wanted.
    /// @param count    How many records are wanted.
    /// @param budget   The most characters of record data.
    /// @return The records, and how far the part was read.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public RecordStream.Read rawRecords(final long streamId,
                                        final int part,
                                        final Character quote,
                                        final boolean header,
                                        final long first,
                                        final int count,
                                        final int budget) {
        return throughPart(streamId, part, reader -> RecordStream.read(reader, quote, header, first, count, budget,
                StreamReader::timeIsUp));
    }

    /// As [#rawRecords(long, int, Character, boolean, long, int, int)] for the records at the indexes given, read
    /// through the part once for them all.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @param quote    The quote of delimited text whose quoted values may hold new lines, or null.
    /// @param header   True if the part starts with a header line, not counted as a record.
    /// @param indexes  The zero-based indexes of the records wanted.
    /// @param budget   The most characters of each record.
    /// @return The records, by index, and how far the part was read.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public RecordStream.ReadEach rawRecordsEach(final long streamId,
                                                final int part,
                                                final Character quote,
                                                final boolean header,
                                                final SortedSet<Long> indexes,
                                                final int budget) {
        return throughPart(streamId, part, reader -> RecordStream.readEach(reader, quote, header, indexes, budget,
                StreamReader::timeIsUp));
    }

    // Reads one part of a raw stream from its start, decoded as a pipeline decodes it.
    private <T> T throughPart(final long streamId, final int part, final PartReading<T> reading) {
        requireViewData(streamId);
        try (final Source source = storeProvider.get().openSource(streamId)) {
            final Charset charset = StreamCharsets.charset(encoding(source.getMeta()));
            try (final InputStreamProvider provider = source.get(part);
                    final SegmentInputStream in = provider.get()) {
                in.includeAll();
                // Bytes the encoding can't decode are replaced, as a pipeline replaces them.
                return reading.read(new InputStreamReader(in, charset));
            }
        } catch (final IOException | RuntimeException e) {
            if (e instanceof final ToolTimeoutException timeout) {
                throw timeout;
            }
            if (e instanceof final TaskTerminatedException stopped) {
                // The chat's Stop (see ToolDeadline#check): the run ends stopped, not a stream that can't be read.
                throw stopped;
            }
            LOGGER.debug(() -> LogUtil.message("Unable to read stream {}: {}", streamId, e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
    }

    /// The start of one part of a raw stream (a stream of several files received at once has a part each), as a survey
    /// reads it: up to `maxChars` and then cut at a line end, decoded with its feed's encoding as a pipeline decodes it
    /// (each byte the encoding can't decode replaced, and what was replaced remembered for the stream: see
    /// [#charsetReport(long)]). Read through the stream store, the text is the stream as stored, emoji and all, however
    /// big the part, but for its binary data (a data URI, a base64 run...), each read as its placeholder
    /// ([BinaryText]): a record holding an image is read whole within the budget, its other fields seen. As much of the
    /// part is read as gives `maxChars` so shortened, up to [#HEAD_READ_FACTOR] times as many characters as stored.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @param maxChars The most characters.
    /// @return The text, whether it was cut short, and the number of parts the stream has.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public RawHead readHead(final long streamId, final int part, final int maxChars) {
        requireViewData(streamId);
        final StringBuilder read = new StringBuilder();
        final boolean more;
        final long parts;
        try (final Source source = storeProvider.get().openSource(streamId)) {
            final Meta meta = source.getMeta();
            parts = Math.max(1, source.count());
            try (final InputStreamProvider provider = source.get(part);
                    final SegmentInputStream in = provider.get()) {
                in.includeAll();
                final StreamCharsets.ReportingReader decoded = StreamCharsets.reader(in, encoding(meta));
                final LimitedReader limited = new LimitedReader(decoded, (long) maxChars * HEAD_READ_FACTOR);
                final Reader reader = BinaryText.shortenRuns(limited);
                final char[] chunk = new char[CHUNK_CHARS];
                int count;
                while (read.length() <= maxChars && (count = reader.read(chunk, 0, (int) Math.min(chunk.length,
                        maxChars + 1L - read.length()))) > 0) {
                    read.append(chunk, 0, count);
                }
                more = read.length() > maxChars || limited.cut();
                remember(streamId, decoded.report());
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read stream {}: {}", streamId, e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
        String text = BinaryText.shorten(read.toString());
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            // A byte order mark, which a pipeline doesn't read as text either.
            text = text.substring(1);
        }
        final boolean truncated = more || text.length() > maxChars;
        if (truncated) {
            text = text.substring(0, Math.min(text.length(), maxChars));
            final int lineEnd = text.lastIndexOf('\n');
            if (lineEnd >= 0) {
                text = text.substring(0, lineEnd + 1);
            }
        }
        return new RawHead(text, truncated, (int) Math.min(Integer.MAX_VALUE, parts));
    }

    /// The text of one part's child stream (its `Context`, say), decoded with its feed's encoding; cut at a line end
    /// when it is longer than `maxChars`, as [#readHead(long, int, int)] cuts a part's head.
    ///
    /// @param streamId  The stream.
    /// @param part      The zero-based index of the part.
    /// @param childType The child stream type, e.g. `Context`.
    /// @param maxChars  The most characters.
    /// @return The child's text, and whether it was cut short; empty when the part has no such child.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public Optional<RawText> childText(final long streamId,
                                       final int part,
                                       final String childType,
                                       final int maxChars) {
        requireViewData(streamId);
        final int maxBytes = (int) Math.min(Integer.MAX_VALUE - 8L, (long) maxChars * MAX_BYTES_PER_CHAR);
        final byte[] bytes;
        final String encoding;
        try (final Source source = storeProvider.get().openSource(streamId)) {
            encoding = encoding(source.getMeta());
            try (final InputStreamProvider provider = source.get(part)) {
                final InputStream in = provider.get(childType);
                if (in == null) {
                    return Optional.empty();
                }
                try (in) {
                    bytes = in.readNBytes(maxBytes + 1);
                }
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the {} of stream {}: {}", childType, streamId,
                    e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
        if (bytes.length == 0) {
            return Optional.empty();
        }
        final boolean moreBytes = bytes.length > maxBytes;
        String text = StreamCharsets.decode(moreBytes
                ? Arrays.copyOf(bytes, maxBytes)
                : bytes, encoding, !moreBytes).text();
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        final boolean truncated = moreBytes || text.length() > maxChars;
        if (truncated) {
            // Cut at its last line end, as a part's head is (readHead): its last line, cut at the limit, would
            // otherwise be read as a whole one.
            text = text.substring(0, Math.min(text.length(), maxChars));
            final int lineEnd = text.lastIndexOf('\n');
            if (lineEnd >= 0) {
                text = text.substring(0, lineEnd + 1);
            }
        }
        return Optional.of(new RawText(text, truncated));
    }

    /// The size of one part of a raw stream, in bytes as stored (before decoding), to tell how much of it a survey
    /// has left to read.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @return Its size in bytes.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public long partSize(final long streamId, final int part) {
        requireViewData(streamId);
        try (final Source source = storeProvider.get().openSource(streamId);
                final InputStreamProvider provider = source.get(part);
                final SegmentInputStream in = provider.get()) {
            in.includeAll();
            return in.size();
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read stream {}: {}", streamId, e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
    }

    /// The meta attributes one part of a stream carries: its receipt headers, what `stroom:meta()` reads while the
    /// part is processed or stepped. Each part of a stream proxy aggregated from many sources carries its own.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @return Its attributes by name, in the order held; none when the part carries none.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public Map<String, String> partAttributes(final long streamId, final int part) {
        requireViewData(streamId);
        try (final Source source = storeProvider.get().openSource(streamId);
                final InputStreamProvider provider = source.get(part)) {
            final AttributeMap attributes = new AttributeMap();
            try (final SegmentInputStream in = provider.get(StreamTypeNames.META)) {
                if (in != null) {
                    AttributeMapUtil.read(in, attributes);
                }
            }
            final Map<String, String> out = new LinkedHashMap<>();
            attributes.forEach(out::put);
            return out;
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the meta of stream {} part {}: {}", streamId, part,
                    e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
    }

    /// Text from further into one part of a raw stream than its head: windows spread evenly from `fromByte` to the
    /// part's end, the last one its tail, each starting at the start of a line and cut at a line end, with the number
    /// of the line it starts on, so a record in it can be stepped where it is. Otherwise a survey reads only the first
    /// 5,000,000 characters of a 160 MB part, and the kinds of event only further in are found only once the whole feed
    /// is processed. The part is read through once (the store can't jump into it), holding only a window's text at a
    /// time; reading stops, with the windows read so far, when the call's time is nearly up. Only for an encoding whose
    /// line end is one byte (not UTF-16 or UTF-32).
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @param fromByte Where its head, already read, ends.
    /// @param count    The most windows.
    /// @param maxChars The most characters in a window.
    /// @return The windows, in order; none when the part is no longer than its head, or its encoding's line end is
    /// more than one byte.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public List<Window> readWindows(final long streamId,
                                    final int part,
                                    final long fromByte,
                                    final int count,
                                    final int maxChars) {
        requireViewData(streamId);
        final int maxBytes = (int) Math.min(Integer.MAX_VALUE - 8L, (long) maxChars * MAX_BYTES_PER_CHAR);
        try (final Source source = storeProvider.get().openSource(streamId)) {
            final String encoding = encoding(source.getMeta());
            if (count < 1 || !lineEndIsOneByte(encoding)) {
                return List.of();
            }
            try (final InputStreamProvider provider = source.get(part);
                    final SegmentInputStream in = provider.get()) {
                in.includeAll();
                final long size = in.size();
                if (size <= fromByte) {
                    return List.of();
                }
                return windows(in, encoding, windowStarts(fromByte, size, count, maxChars), maxBytes, maxChars);
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read stream {}: {}", streamId, e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
    }

    /// The longest line of each part of a raw stream, and, given the quote of delimited text whose quoted values may
    /// hold new lines, the longest record with them joined ([RecordLengths]): what a Data Splitter's read buffer must
    /// hold. Every part is read through once, decoded with its feed's encoding as a pipeline decodes it, holding only a
    /// chunk at a time, so a stream of any size can be measured. A buffer sized from a sample of a 159 MB stream's
    /// start would lose records of over 105,000 characters further in. Reading stops, with the parts measured so far
    /// (the last one perhaps only partly), when the call's time is nearly up.
    ///
    /// @param streamId The stream.
    /// @param quote    The quote character, or null to measure lines only.
    /// @return Each part measured, in order, and how many parts the stream has.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public PartLengths recordLengths(final long streamId, final Character quote) {
        requireViewData(streamId);
        final List<RecordLengths.Measured> measured = new ArrayList<>();
        try (final Source source = storeProvider.get().openSource(streamId)) {
            final Charset charset = StreamCharsets.charset(encoding(source.getMeta()));
            final long parts = Math.max(1, source.count());
            for (int part = 0; part < parts; part++) {
                if (part > 0 && timeIsUp()) {
                    break;
                }
                try (final InputStreamProvider provider = source.get(part);
                        final SegmentInputStream in = provider.get()) {
                    in.includeAll();
                    // Bytes the encoding can't decode are replaced, as a pipeline replaces them.
                    final RecordLengths.Measured lengths = RecordLengths.measure(new InputStreamReader(in, charset),
                            quote, StreamReader::timeIsUp);
                    measured.add(lengths);
                    if (!lengths.complete()) {
                        break;
                    }
                }
            }
            return new PartLengths(measured, (int) Math.min(Integer.MAX_VALUE, parts));
        } catch (final IOException | RuntimeException e) {
            if (e instanceof final ToolTimeoutException timeout) {
                throw timeout;
            }
            if (e instanceof final TaskTerminatedException stopped) {
                // The chat's Stop (see ToolDeadline#check): the run ends stopped, not a stream that can't be read.
                throw stopped;
            }
            LOGGER.debug(() -> LogUtil.message("Unable to read stream {}: {}", streamId, e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        }
    }

    // Where each window starts: spread evenly from the head's end to the part's end, the last one ending there.
    private static List<Long> windowStarts(final long fromByte, final long size, final int count, final int maxChars) {
        final long last = Math.max(fromByte, size - maxChars);
        final List<Long> starts = new ArrayList<>();
        for (int n = 0; n < count; n++) {
            final long start = count == 1
                    ? last
                    : fromByte + (last - fromByte) * n / (count - 1);
            if (starts.isEmpty() || start > starts.getLast()) {
                starts.add(start);
            }
        }
        return starts;
    }

    // The windows, read in one pass: the bytes before each passed over, counting line ends, then up to maxChars from
    // the start of the next line, cut at the last line end (the end of the part need not be one).
    private static List<Window> windows(final SegmentInputStream in,
                                        final String encoding,
                                        final List<Long> starts,
                                        final int maxBytes,
                                        final int maxChars) throws IOException {
        final List<Window> out = new ArrayList<>();
        final byte[] buffer = new byte[64 * 1024];
        long position = 0;
        long lines = 0;
        boolean atLineStart = true;
        for (int n = 0; n < starts.size(); n++) {
            final long start = starts.get(n);
            if (start < position) {
                continue;
            }
            while (position < start) {
                if (timeIsUp()) {
                    return out;
                }
                final int read = in.read(buffer, 0, (int) Math.min(buffer.length, start - position));
                if (read < 0) {
                    return out;
                }
                lines += lineEnds(buffer, 0, read);
                atLineStart = buffer[read - 1] == '\n';
                position += read;
            }
            // Never past the next window's start, which would then be passed over: windows reading as many bytes as a
            // window's characters could take (four a character) would pass the last windows' starts, so the part's
            // tail, the last window, would never be read.
            final long next = n + 1 < starts.size()
                    ? starts.get(n + 1)
                    : Long.MAX_VALUE;
            final int want = (int) Math.max(1, Math.min(maxBytes, next - position));
            final byte[] read = in.readNBytes(want);
            final boolean last = read.length < want;
            // The rest of the line the window starts in belongs to a record before it: passed over.
            int from = 0;
            if (!atLineStart) {
                while (from < read.length && read[from] != '\n') {
                    from++;
                }
                from = Math.min(read.length, from + 1);
            }
            final long firstLine = lines + lineEnds(read, 0, from);
            final String text = StreamCharsets.decode(Arrays.copyOfRange(read, from, read.length), encoding, last)
                    .text();
            final String whole = last && text.length() <= maxChars
                    ? text
                    : text.substring(0, text.substring(0, Math.min(text.length(), maxChars)).lastIndexOf('\n') + 1);
            if (!whole.isEmpty()) {
                out.add(new Window(whole, firstLine, start));
            }
            lines += lineEnds(read, 0, read.length);
            position += read.length;
            atLineStart = read.length == 0 || read[read.length - 1] == '\n';
            if (last) {
                break;
            }
        }
        return out;
    }

    // Why a stream couldn't be read, for the agent: a stream still being written says so, and what to do, by how it is
    // made. Otherwise "You cannot view locked streams" and "Unable to find meta data ... with valid status" are read as
    // faults, call after call retrying a stream its processing hasn't finished writing. A stream received (one with no
    // parent stream, as a raw stream is) is still arriving, so it is read later, never said to wait for "the processing
    // that makes it".
    private StreamReadException couldNotRead(final long streamId, final String reason) {
        final String said = NullSafe.string(reason);
        if (!LOCKED.matcher(said).find()) {
            return new StreamReadException("Stroom could not read stream " + streamId + ": " + said);
        }
        return new StreamReadException("Stroom could not read stream " + streamId + ": " + said + (received(streamId)
                ? " It is still being received (locked): try again later, once it is written."
                : " It is most likely still being written (locked) by the processing that makes it: "
                  + "wait_for_processing for that pipeline and its input streams, then read it again."));
    }

    // Whether a stream was received rather than made by processing: it has no parent stream. False when it can't be
    // told.
    private boolean received(final long streamId) {
        try {
            return metaRow(streamId)
                    .map(row -> row.getMeta().getParentMetaId() == null)
                    .orElse(false);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to find the meta of stream {}: {}", streamId,
                    e.getMessage()), e);
            return false;
        }
    }

    // Whether the call's time is up: what is read so far is given (an interrupted call stops at once).
    private static boolean timeIsUp() {
        try {
            ToolDeadline.check();
            return false;
        } catch (final ToolTimeoutException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            return true;
        }
    }

    private static long lineEnds(final byte[] bytes, final int from, final int to) {
        long count = 0;
        for (int i = from; i < to; i++) {
            if (bytes[i] == '\n') {
                count++;
            }
        }
        return count;
    }

    // Whether the encoding writes a line end as the one byte \n, which no other character's bytes hold.
    private static boolean lineEndIsOneByte(final String encoding) {
        try {
            final Charset charset = Charset.forName(encoding);
            return !charset.name().toUpperCase(Locale.ROOT).startsWith("UTF-16")
                   && !charset.name().toUpperCase(Locale.ROOT).startsWith("UTF-32")
                   && Arrays.equals("\n".getBytes(charset), new byte[]{'\n'});
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /// As [#rawText(long, int)], kept a while for the user: a stream never changes, and the same sample is read
    /// on every attempt at a mapping. Kept per user, as a stream one user may read another may not.
    ///
    /// @param streamId The stream.
    /// @param maxChars The most characters.
    /// @return The text, and whether it was cut short.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission
    ///                             (checked before the cache, as the permission may have been taken away).
    public RawText cachedRawText(final long streamId, final int maxChars) {
        return cachedRawText(streamId, 0, maxChars);
    }

    /// As [#cachedRawText(long, int)], of one part of the stream.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @param maxChars The most characters.
    /// @return The text, and whether it was cut short.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public RawText cachedRawText(final long streamId, final int part, final int maxChars) {
        requireViewData(streamId);
        return cached(List.of(userKey(), streamId, part, maxChars), () -> rawText(streamId, part, maxChars),
                text -> text.text().length(), text -> true);
    }

    /// The sample of one part of a raw stream, read as a stream of its events ([PartSampler]): whole events up to
    /// the limits, an event too long to sample left out (said) rather than cut, decoded with its feed's encoding as
    /// a pipeline decodes it (what was replaced remembered for the stream: see [#charsetReport(long)]). Kept a while
    /// for the user, as [#cachedRawText(long, int, int)] is. Reading stops, with what is read so far, when the
    /// call's time is nearly up; a sample cut short so isn't kept, so a later call reads the part again.
    ///
    /// @param streamId The stream.
    /// @param part     The zero-based index of the part.
    /// @param limits   How much is kept.
    /// @return The sample.
    /// @throws StreamReadException if the stream can't be read, or the user doesn't have the View Data permission.
    public PartSampler.Sample samplePart(final long streamId, final int part, final PartSampler.Limits limits) {
        requireViewData(streamId);
        return cached(List.of(userKey(), "sample", streamId, part, limits), () -> readSample(streamId, part, limits),
                sample -> sample.text().length(), sample -> !sample.timedOut());
    }

    // A value kept a while for the user: read when it isn't kept, then kept if it may be (not more than may be held).
    @SuppressWarnings("unchecked")
    private <T> T cached(final List<Object> key,
                         final Supplier<T> read,
                         final ToIntFunction<T> chars,
                         final Predicate<T> keep) {
        final long now = clock.getAsLong();
        synchronized (texts) {
            texts.values().removeIf(cached -> now - cached.at() > SAMPLE_TTL_MS);
            final Cached cached = texts.get(key);
            if (cached != null) {
                return (T) cached.value();
            }
        }
        final T value = read.get();
        final int length = chars.applyAsInt(value);
        if (length > cacheChars || !keep.test(value)) {
            // Not kept: too big (it would push out everything else), or cut short by the call's time.
            return value;
        }
        synchronized (texts) {
            long held = texts.values().stream().mapToLong(Cached::chars).sum();
            while (!texts.isEmpty() && held + length > cacheChars) {
                final List<Object> oldest = texts.keySet().iterator().next();
                held -= texts.remove(oldest).chars();
            }
            texts.put(key, new Cached(now, value, length));
        }
        return value;
    }

    // A part's sample, read through a fresh reader each way the sampler reads it.
    private PartSampler.Sample readSample(final long streamId, final int part, final PartSampler.Limits limits) {
        final List<AutoCloseable> open = new ArrayList<>();
        final List<StreamCharsets.ReportingReader> readers = new ArrayList<>();
        try {
            final PartSampler.Sample sample = PartSampler.sample(() -> {
                closeAll(open);
                final Source source = storeProvider.get().openSource(streamId);
                open.add(source);
                final InputStreamProvider provider = source.get(part);
                open.add(provider);
                final SegmentInputStream in = provider.get();
                open.add(in);
                in.includeAll();
                // Bytes the encoding can't decode are replaced, as a pipeline replaces them.
                final StreamCharsets.ReportingReader reader = StreamCharsets.reader(in, encoding(source.getMeta()));
                readers.add(reader);
                return reader;
            }, limits, StreamReader::timeIsUp);
            if (!readers.isEmpty()) {
                remember(streamId, readers.getLast().report());
            }
            return sample;
        } catch (final IOException | RuntimeException e) {
            if (e instanceof final ToolTimeoutException timeout) {
                throw timeout;
            }
            if (e instanceof final TaskTerminatedException stopped) {
                // The chat's Stop (see ToolDeadline#check): the run ends stopped, not a stream that can't be read.
                throw stopped;
            }
            LOGGER.debug(() -> LogUtil.message("Unable to read stream {}: {}", streamId, e.getMessage()), e);
            throw couldNotRead(streamId, e.getMessage());
        } finally {
            closeAll(open);
        }
    }

    // Closes what is open, last opened first, and forgets it.
    private static void closeAll(final List<AutoCloseable> open) {
        for (final AutoCloseable closeable : open.reversed()) {
            try {
                closeable.close();
            } catch (final Exception e) {
                LOGGER.debug(() -> LogUtil.message("Unable to close a stream read: {}", e.getMessage()), e);
            }
        }
        open.clear();
    }

    /// @param streamId A stream read with [#rawText(long, int)].
    /// @return What reading it replaced, as [StreamCharsets.Decoded#report()] gives it, or null if every byte
    /// decoded (or it hasn't been read).
    public Map<String, Object> charsetReport(final long streamId) {
        synchronized (reports) {
            return reports.get(streamId);
        }
    }

    private void remember(final long streamId, final Map<String, Object> report) {
        synchronized (reports) {
            if (report == null) {
                reports.remove(streamId);
                return;
            }
            if (reports.size() >= MAX_REPORTS) {
                reports.remove(reports.keySet().iterator().next());
            }
            reports.put(streamId, report);
        }
    }

    private String encoding(final Meta meta) {
        try {
            return feedPropertiesProvider.get().getEncoding(meta.getFeedName(), meta.getTypeName(), null);
        } catch (final IOException | RuntimeException e) {
            // The feed unreadable: Stroom's default.
            LOGGER.debug(() -> LogUtil.message("Unable to read the encoding of feed {}", meta.getFeedName()), e);
            return null;
        }
    }

    // Refuses to read a stream's text without the View Data permission, as the data viewer does.
    private void requireViewData(final long streamId) {
        if (!canViewData()) {
            throw noViewData(streamId);
        }
    }

    // True if the user has the View Data permission; false if not, or if checking fails (failing closed).
    private boolean canViewData() {
        try {
            return securityContextProvider.get().hasAppPermission(AppPermission.VIEW_DATA_PERMISSION);
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to check the View Data permission", e);
            return false;
        }
    }

    private static StreamReadException noViewData(final long streamId) {
        return new StreamReadException("Stream " + streamId + "'s text can't be read: you don't have permission to "
                                       + "view data (View Data), which reading a stream's text needs, as the data "
                                       + "viewer does.");
    }

    /// @return The user streams are read for, as the texts kept are keyed by; blank where there is none.
    public String userKey() {
        try {
            return NullSafe.getOrElse(securityContextProvider.get().getUserRef(), Object::toString, "");
        } catch (final RuntimeException e) {
            return "";
        }
    }

    /// Records of a raw stream Stroom holds as one record, split from its text as a survey splits them: otherwise reads
    /// of records 200, 450, 700 and 950 of a 1,000-fragment sample each return its first four.
    ///
    /// @param streamId The raw stream.
    /// @param first    The zero-based index of the first record.
    /// @param count    The most records.
    /// @param budget   The most characters of record data.
    /// @return `records`, `total_records`, any `header`, `records_are` and any `hint`; or null when it holds only one
    /// record after all, or its text can't be split.
    public Map<String, Object> splitRaw(final long streamId, final int first, final int count, final int budget) {
        return splitRaw(streamId, 0, first, count, budget);
    }

    /// As [#splitRaw(long, int, int, int)], of one part of the stream, numbered as a pipeline numbers them
    /// (step_records' and review_coverage's `part` and `record`). Records past the part's first [#MAX_SAMPLE_CHARS]
    /// characters, held a record a line, are read through the part ([#rawRecords]), so an agent asking for record 9,000
    /// of a 100 MB part isn't given the stream's start.
    ///
    /// @param streamId The raw stream.
    /// @param part     The zero-based index of the part.
    /// @param first    The zero-based index of the first record.
    /// @param count    The most records.
    /// @param budget   The most characters of record data.
    /// @return `records`, `total_records`, any `header`, any [#CONTAINER], `records_are` and any `hint`; or null
    /// when it holds only one record after all, or its text can't be split.
    public Map<String, Object> splitRaw(final long streamId,
                                        final int part,
                                        final int first,
                                        final int count,
                                        final int budget) {
        final Head head = splitHead(streamId, part);
        if (head == null) {
            return null;
        }
        if (head.readsThrough(first, count)) {
            return readThrough(streamId, part, head.chunk(), first, count, budget);
        }
        return head.records(first, count, budget);
    }

    /// As [#splitRaw(long, int, int, int, int)] for one record at each index given, the part's head split once for them
    /// all and the records past it read through the part once (a catalogue's example records each splitting the same 1
    /// MB part again take 49 s of a call, against 0.7 s split once).
    ///
    /// @param streamId The raw stream.
    /// @param part     The zero-based index of the part.
    /// @param indexes  The zero-based indexes of the records.
    /// @param budget   The most characters of each record.
    /// @return For each index, what [#splitRaw(long, int, int, int, int)] gives for its record alone (`records`, of
    /// one record or none, any `header` and [#CONTAINER]; [#TIMED_OUT] where the call's time ran out before it was
    /// read through to); or null when the part holds only one record after all, or its text can't be split.
    public Map<Long, Map<String, Object>> splitRawEach(final long streamId,
                                                       final int part,
                                                       final Collection<Long> indexes,
                                                       final int budget) {
        final Head head = head(streamId, part);
        if (head == null) {
            return null;
        }
        final Map<Long, Map<String, Object>> out = new LinkedHashMap<>();
        final SortedSet<Long> past = new TreeSet<>();
        for (final long index : new TreeSet<>(indexes)) {
            final int first = (int) Math.min(Integer.MAX_VALUE - 1, index);
            if (head.readsThrough(first, 1)) {
                past.add(index);
            } else {
                out.put(index, head.records(first, 1, budget));
            }
        }
        if (!past.isEmpty()) {
            out.putAll(readThroughEach(streamId, part, head.chunk(), past, budget));
        }
        return out;
    }

    /// A part's head (its first [#MAX_SAMPLE_CHARS] characters) split into its records, as
    /// [#splitRaw(long, int, int, int, int)] splits it. Not private so a test can count the splits.
    ///
    /// @param streamId The raw stream.
    /// @param part     The zero-based index of the part.
    /// @return The head split; null when it holds only one record, or can't be split.
    Head head(final long streamId, final int part) {
        return splitHead(streamId, part);
    }

    // The head split, as head() gives it; called directly by splitRaw, so a mock calling splitRaw's real method
    // needs only the text stubbed.
    private Head splitHead(final long streamId, final int part) {
        final RawText raw = cachedRawText(streamId, part, MAX_SAMPLE_CHARS);
        final String text = raw.text();
        final boolean truncated = raw.truncated();
        final RecordSplitter.Chunk chunk;
        try {
            chunk = RecordSplitter.split(text, MAX_SPLIT_RECORDS, truncated);
        } catch (final RuntimeException e) {
            // A text the splitter can't read: Stroom's one record, as before.
            return null;
        }
        if (chunk.records().size() <= 1) {
            return null;
        }
        List<String> lines = RecordSplitter.lines(text);
        if (truncated && !lines.isEmpty() && !text.endsWith("\n") && !text.endsWith("\r")) {
            lines = lines.subList(0, lines.size() - 1);
        }
        if (chunk.header() != null && !lines.isEmpty() && lines.getFirst().equals(chunk.header())) {
            lines = lines.subList(1, lines.size());
        }
        // One record a line: each as it is in the stream (an XML fragment keeps its namespace declaration);
        // otherwise each record as the splitter gives it.
        final boolean aLine = LINE_FORMATS.contains(chunk.format()) && lines.size() == chunk.records().size();
        final List<String> whole = aLine
                ? lines
                : chunk.records();
        return new Head(text, truncated, chunk, whole, aLine);
    }

    // Records further into each of several parts than its head holds, read through the part once for them all.
    private Map<Long, Map<String, Object>> readThroughEach(final long streamId,
                                                           final int part,
                                                           final RecordSplitter.Chunk chunk,
                                                           final SortedSet<Long> indexes,
                                                           final int budget) {
        final Character quote = RecordSplitter.DELIMITED.equals(chunk.format())
                ? '"'
                : null;
        final RecordStream.ReadEach read = rawRecordsEach(streamId, part, quote, chunk.header() != null, indexes,
                budget);
        final Map<Long, Map<String, Object>> out = new LinkedHashMap<>();
        for (final long index : indexes) {
            final String record = read.records().get(index);
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("records", record == null
                    ? List.of()
                    : List.of(record));
            result.put("total_records", read.ended()
                    ? read.seen()
                    : null);
            if (chunk.header() != null) {
                result.put("header", Objects.requireNonNullElse(read.header(), chunk.header()));
            }
            if (record == null && read.timedOut()) {
                result.put(TIMED_OUT, true);
            }
            out.put(index, result);
        }
        return out;
    }

    // Records further into a part than its head holds, read through the part: a record a line, or, delimited, a
    // record ending at a new line outside quotes (as a Data Splitter reads quoted values holding new lines).
    private Map<String, Object> readThrough(final long streamId,
                                            final int part,
                                            final RecordSplitter.Chunk chunk,
                                            final int first,
                                            final int count,
                                            final int budget) {
        final Character quote = RecordSplitter.DELIMITED.equals(chunk.format())
                ? '"'
                : null;
        final RecordStream.Read read = rawRecords(streamId, part, quote, chunk.header() != null, first, count,
                budget);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", read.records());
        result.put("total_records", read.ended()
                ? read.seen()
                : null);
        if (chunk.header() != null) {
            result.put("header", Objects.requireNonNullElse(read.header(), chunk.header()));
        }
        result.put("records_are", "split from the stream's text (" + chunk.format()
                                  + (chunk.header() != null
                ? "; its header line, naming the columns, is header"
                : "")
                                  + "), as Stroom holds it as one record; read through part " + part
                                  + " from its start to record " + first);
        if (read.records().isEmpty()) {
            result.put("hint", read.timedOut()
                    ? "Time ran out reading to record " + first + " (" + thousands(read.seen()) + " records read "
                      + "through): step_records reads a record wherever it is."
                    : "Records run from 0 to " + (read.seen() - 1) + " in part " + part + ": first_record=" + first
                      + " is past the end.");
        }
        return result;
    }

    /// @param number A number.
    /// @return It with thousands separated by commas, e.g. `60,000`.
    public static String thousands(final long number) {
        return String.format(Locale.ROOT, "%,d", number);
    }

    // --------------------------------------------------------------------------------
    // Attributes.
    // --------------------------------------------------------------------------------

    /// Attributes a raw stream carries: its receipt headers (e.g. Feed, RemoteAddress, ReceivedTime, or custom ones
    /// such as MyHost) with values, usable in XSLT as `stroom:meta('Name')`, and the stream's own details.
    ///
    /// @param streamId The stream.
    /// @return `stream_id`, `attributes` (the headers) and `stream` (its details).
    public Map<String, Object> streamAttributes(final long streamId) {
        final Map<String, String> headers = new LinkedHashMap<>();
        final Fetched fetched = fetch(streamId, 0, StreamTypeNames.META);
        for (final String line : NullSafe.string(fetched.data()).split("\\R")) {
            final int colon = line.indexOf(':');
            if (colon >= 0) {
                headers.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
            }
        }
        final Map<String, String> details = new LinkedHashMap<>();
        for (final DataInfoSection section : NullSafe.list(dataServiceProvider.get().info(streamId))) {
            if ("Stream".equals(section.getTitle()) || "Attributes".equals(section.getTitle())) {
                for (final DataInfoSection.Entry entry : NullSafe.list(section.getEntries())) {
                    if (NullSafe.isNonEmptyString(entry.getKey())) {
                        details.put(entry.getKey(), entry.getValue());
                    }
                }
            }
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("stream_id", streamId);
        result.put("attributes", headers);
        result.put("stream", details);
        return result;
    }

    // --------------------------------------------------------------------------------
    // Error streams.
    // --------------------------------------------------------------------------------

    /// The start of an Error stream's text, all its parts, as UTF-8, read as the user.
    ///
    /// @param streamId The Error stream.
    /// @param maxBytes The most bytes to read.
    /// @return The text, and whether it was cut short.
    /// @throws IOException         if it can't be read.
    /// @throws StreamReadException if the user doesn't have the View Data permission.
    /// @throws RuntimeException    if it can't be opened, e.g. it has been deleted or the user may not view its
    ///                             feed.
    public RawText errorStreamText(final long streamId, final int maxBytes) throws IOException {
        return errorStreamText(storeProvider.get(), this::canViewData, streamId, maxBytes);
    }

    /// The start of an Error stream's text, all its parts, as UTF-8, for a caller without a [StreamReader].
    ///
    /// @param store       The stream store.
    /// @param canViewData Whether the user has the View Data permission (e.g. [DocumentAccess#canViewData()]).
    /// @param streamId    The Error stream.
    /// @param maxBytes    The most bytes to read.
    /// @return The text, and whether it was cut short.
    /// @throws IOException         if it can't be read.
    /// @throws StreamReadException if the user doesn't have the View Data permission.
    /// @throws RuntimeException    if it can't be opened, e.g. it has been deleted or the user may not view its
    ///                             feed.
    public static RawText errorStreamText(final Store store,
                                          final BooleanSupplier canViewData,
                                          final long streamId,
                                          final int maxBytes) throws IOException {
        if (!canViewData.getAsBoolean()) {
            throw noViewData(streamId);
        }
        try (final Source source = store.openSource(streamId)) {
            final long parts = source.count();
            final StringBuilder text = new StringBuilder();
            int remaining = maxBytes;
            boolean truncated = false;
            for (long part = 0; part < parts; part++) {
                if (remaining <= 0) {
                    truncated = true;
                    break;
                }
                try (final InputStreamProvider provider = source.get(part);
                        final SegmentInputStream in = provider.get()) {
                    in.includeAll();
                    final byte[] bytes = in.readNBytes(remaining + 1);
                    final int length = Math.min(bytes.length, remaining);
                    if (bytes.length > remaining) {
                        truncated = true;
                    }
                    text.append(new String(bytes, 0, length, StandardCharsets.UTF_8));
                    if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n' && !truncated) {
                        text.append('\n');
                    }
                    remaining -= length;
                }
            }
            return new RawText(text.toString(), truncated);
        }
    }


    // --------------------------------------------------------------------------------


    /// What the data viewer gives for one record.
    ///
    /// @param feedName            The stream's feed.
    /// @param streamTypeName      The stream's type.
    /// @param data                The record's text, or null.
    /// @param segmented           True if the stream is segmented into records (e.g. Events); false for a raw
    ///                            stream, held as one record.
    /// @param totalItems          How many records (or parts) there are, or null.
    /// @param availableChildTypes The child parts it has, e.g. `Meta Data` or `Context`, or null.
    /// @param errors              Why it couldn't be read, if it couldn't; else empty.
    public record Fetched(String feedName,
                          String streamTypeName,
                          String data,
                          boolean segmented,
                          Long totalItems,
                          List<String> availableChildTypes,
                          List<String> errors) {
    }

    /// Records read.
    ///
    /// @param records The records, each whole but a first one larger than the budget.
    /// @param first   What the first fetch said of the stream.
    public record Records(List<String> records, Fetched first) {

    }

    /// A stream's text.
    ///
    /// @param text      The text.
    /// @param truncated True if it was cut short.
    public record RawText(String text, boolean truncated) {

    }

    /// The start of one part of a stream.
    ///
    /// @param text      The text.
    /// @param truncated True if it was cut short.
    /// @param parts     The number of parts the stream has.
    public record RawHead(String text, boolean truncated, int parts) {

    }

    /// Text from further into a part than its head.
    ///
    /// @param text      Whole lines of it.
    /// @param firstLine The zero-based number, in the part, of the line it starts with.
    /// @param fromByte  Where in the part it was taken from (it starts at the first line start at or after it).
    public record Window(String text, long firstLine, long fromByte) {

    }

    /// A raw stream's parts measured.
    ///
    /// @param measured Each part measured, in order; fewer than its parts when time ran out.
    /// @param parts    How many parts the stream has.
    public record PartLengths(List<RecordLengths.Measured> measured, int parts) {

        /// @return True if every part was read through.
        public boolean complete() {
            return measured.size() == parts && measured.stream().allMatch(RecordLengths.Measured::complete);
        }

        /// @return The longest record as a Data Splitter reads it, over every part measured.
        public int longest() {
            return measured.stream().mapToInt(RecordLengths.Measured::longest).max().orElse(0);
        }
    }

    // Reads a part's text.
    @FunctionalInterface
    private interface PartReading<T> {

        T read(Reader reader) throws IOException;
    }


    /// A part's head split into its records ([#head(long, int)]).
    ///
    /// @param text      The head's text.
    /// @param truncated True if the part runs on past it.
    /// @param chunk     Its records, as split.
    /// @param whole     Its records as the stream holds them: its lines, for a format of a record a line; else as
    ///                  split.
    /// @param aLine     True if its records are its lines.
    record Head(String text, boolean truncated, RecordSplitter.Chunk chunk, List<String> whole, boolean aLine) {

        // True if records from first are past the head, and are read through the part.
        private boolean readsThrough(final int first, final int count) {
            return truncated && (long) first + count > whole.size() && LINE_FORMATS.contains(chunk.format())
                   && (aLine || RecordSplitter.DELIMITED.equals(chunk.format()));
        }

        // Records from first, within the budget, said as splitRaw says them.
        private Map<String, Object> records(final int first, final int count, final int budget) {
            final List<String> out = new ArrayList<>();
            int used = 0;
            for (final String record : whole.subList(Math.min(first, whole.size()),
                    (int) Math.min(whole.size(), (long) first + count))) {
                if (!out.isEmpty() && used + record.length() > budget) {
                    break;
                }
                out.add(record.substring(0, Math.min(record.length(), budget - used)));
                used += out.getLast().length();
            }
            final int total = whole.size();
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("records", out);
            result.put("total_records", truncated
                    ? null
                    : total);
            // The header line names the columns: given apart from the records (otherwise it is dropped from the records
            // and given nowhere, so the fields a translation never reads can't be named).
            if (chunk.header() != null) {
                result.put("header", chunk.header());
            }
            final String container = RecordSplitter.container(text, chunk);
            if (container != null) {
                result.put(CONTAINER, container);
            }
            result.put("records_are", "split from the stream's text (" + chunk.format()
                                      + (chunk.header() != null
                    ? "; its header line, naming the columns, is header"
                    : "")
                                      + "), as Stroom holds it as one record"
                                      + (truncated
                    ? "; only its first " + thousands(text.length()) + " characters were read, holding "
                      + total + " records"
                    : ""));
            if (first >= total) {
                result.put("hint", truncated
                        ? "first_record=" + first + " is past the " + total + " records in the first "
                          + thousands(text.length()) + " characters read."
                        : "Records run from 0 to " + (total - 1) + ": first_record=" + first + " is past the end.");
            }
            return result;
        }
    }


    private record Cached(long at, Object value, int chars) {

    }

    /// A stream that couldn't be found or read, saying why.
    public static class StreamReadException extends RuntimeException {

        /// @param message Why, for the agent.
        public StreamReadException(final String message) {
            super(message);
        }
    }


    // A text read to so many characters at most, saying whether it held more.
    private static final class LimitedReader extends Reader {

        private final Reader in;
        private final long most;
        private long read;
        private boolean cut;

        private LimitedReader(final Reader in, final long most) {
            this.in = in;
            this.most = most;
        }

        @Override
        public int read(final char[] buffer, final int offset, final int length) throws IOException {
            if (read >= most) {
                cut = cut || in.read() >= 0;
                return -1;
            }
            final int count = in.read(buffer, offset, (int) Math.min(length, most - read));
            if (count > 0) {
                read += count;
            }
            return count;
        }

        // True if the text held more than was read.
        private boolean cut() {
            return cut;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
