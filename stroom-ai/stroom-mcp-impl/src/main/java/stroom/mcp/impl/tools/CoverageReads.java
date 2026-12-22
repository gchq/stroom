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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.KindGroups;
import stroom.ai.impl.tools.cef.CefEvents;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XmlElement;
import stroom.ai.impl.tools.generation.XmlParser;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.sample.SplitterDryRun;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.XmlTree;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What review_coverage reads of Stroom: a pipeline's Error streams in bounded batches by Id, the records they log as
/// missed, a raw record for an example, Unknown events sampled from its newest Events streams, and the streams it
/// wrote. Everything is read as the user: only streams of feeds they may view are found.
class CoverageReads {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CoverageReads.class);

    /// The most streams a find gives at once.
    static final int PAGE = 200;
    /// The most markers read of one Error stream.
    static final int MAX_MARKERS = 5_000;
    /// The most markers of one severity Stroom writes to an Error stream (RecordErrorReceiver): past it, the rest
    /// are counted but not written.
    static final int MAX_WRITTEN_MARKERS = 1_000;
    /// The most raw streams kept for each source type value a whole translation logged as not seen in its survey.
    static final int UNSEEN_SOURCE_TYPE_STREAMS = 20;
    /// The most parts of Events streams read in a call for the records of the event types kept from the vendor
    /// documentation unseen ([#typesSeen]).
    static final int KEPT_UNSEEN_PARTS = 2_000;
    // An event's TypeId element, in any namespace prefix.
    private static final Pattern TYPE_ID = Pattern.compile("<(?:\\w+:)?TypeId>([^<]*)</(?:\\w+:)?TypeId>");
    private static final Pattern LOGGED = Pattern.compile(
            "(?:No event mapping matched record |Kept as Unknown by rule '(.*)': record "
            + "|Caught by rule '(.*)': record )(\\d+)(?: \\((.*)\\))?\\s*$");
    private static final Pattern DATA_NAME = Pattern.compile("Data\\[@Name='([^']+)'\\]");
    // The value of a Data element (the innermost of nested ones): its name.
    private static final Pattern DATA_VALUE = Pattern.compile("Data\\[@Name='([^']+)'\\]/@Value$");
    // The INFO line of the records it passed over in a document an older source type group XSLT logged
    // (XsltGenerator.PASSED_OVER).
    private static final Pattern PASSED_OVER_LINE = Pattern.compile(Pattern.quote(XsltGenerator.PASSED_OVER)
                                                                    + "(\\d+)"
                                                                    + Pattern.quote(XsltGenerator.PASSED_OVER_END));
    // A whole translation's INFO line of a source type value its survey didn't see: the value, then the field
    // (XsltGenerator.UNSEEN_SOURCE_TYPE).
    private static final Pattern UNSEEN_LINE = Pattern.compile(Pattern.quote(XsltGenerator.UNSEEN_SOURCE_TYPE)
                                                               + "(.*)"
                                                               + Pattern.quote(XsltGenerator.UNSEEN_SOURCE_TYPE_IN)
                                                               + "(.+?)"
                                                               + Pattern.quote(
            XsltGenerator.UNSEEN_SOURCE_TYPE_END));
    private static final List<String> COUNTS = List.of("Warning Count", "Error Count", "Fatal Error Count",
            "Info Count");

    private final StreamReader streamReader;
    private final StreamSummaries streamSummaries;
    private final SampleStreamTexts sampleStreamTexts;

    /// @param streamReader      Finds and reads streams as the user.
    /// @param streamSummaries   Reads an Error stream's markers.
    /// @param sampleStreamTexts Reads a raw stream's text, for an example.
    @Inject
    CoverageReads(final StreamReader streamReader,
                  final StreamSummaries streamSummaries,
                  final SampleStreamTexts sampleStreamTexts) {
        this.streamReader = streamReader;
        this.streamSummaries = streamSummaries;
        this.sampleStreamTexts = sampleStreamTexts;
    }

    /// What a log line of the generated translation says.
    ///
    /// @param message A marker's message.
    /// @return The record, the rule that kept it as Unknown (null for no rule matched) and the values the rules
    /// test; null if it is not such a line.
    static Logged parseLogged(final String message) {
        final Matcher matcher = LOGGED.matcher(NullSafe.string(message));
        if (!matcher.find()) {
            return null;
        }
        final Map<String, String> values = new LinkedHashMap<>();
        for (final String part : NullSafe.string(matcher.group(4)).split(Pattern.quote(" | "), -1)) {
            final int equals = part.indexOf('=');
            if (equals >= 0) {
                values.put(part.substring(0, equals), part.substring(equals + 1));
            }
        }
        return matcher.group(2) != null
                ? new Logged(0, null, Integer.parseInt(matcher.group(3)), matcher.group(2), values, true)
                : new Logged(0, null, Integer.parseInt(matcher.group(3)), matcher.group(1), values);
    }

    /// Up to `budget` of the pipeline's Error streams with an Id above `after`, oldest first.
    ///
    /// @param pipeline The pipeline.
    /// @param after    The Id to read after.
    /// @param budget   The most Error streams.
    /// @return The Error streams (not deleted), and the Id to continue after, or null when there are no more.
    ErrorBatch errorBatch(final DocRef pipeline, final long after, final int budget) {
        final List<ErrorStream> out = new ArrayList<>();
        long from = after;
        while (out.size() < budget) {
            final int want = Math.min(PAGE, budget - out.size());
            final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                    .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, pipeline)
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.ERROR)
                    .addIdTerm(MetaFields.ID, Condition.GREATER_THAN, from)
                    .build();
            final List<MetaRow> rows = rows(streamReader.find(expression, want, false));
            if (rows.isEmpty()) {
                return new ErrorBatch(out, null);
            }
            for (final MetaRow row : rows) {
                final Meta meta = row.getMeta();
                if (meta.getStatus() != Status.DELETED) {
                    out.add(new ErrorStream(meta.getId(), meta.getParentMetaId(), meta.getCreateMs(),
                            NullSafe.map(row.getAttributes())));
                }
            }
            from = rows.getLast().getMeta().getId();
            if (rows.size() < want) {
                return new ErrorBatch(out, null);
            }
        }
        return new ErrorBatch(out, from);
    }

    /// Each record no rule matched or a rule kept as Unknown, from these Error streams. A stream Stroom counts as clean
    /// is not read, nor one that is not a raw stream's.
    ///
    /// @param progress Where the call is, said now and then.
    /// @param errors   Error streams.
    /// @return The records logged, and how many of the Error streams were gone through before the call's time
    /// ran out (all of them, if it didn't).
    /// @throws stroom.ai.impl.workspace.ToolTimeoutException if the call is cancelled.
    LoggedRecords logged(final CallProgress progress, final List<ErrorStream> errors) {
        final List<Logged> found = new ArrayList<>();
        final List<Long> capped = new ArrayList<>();
        final SourceTypeLines sourceTypes = new SourceTypeLines();
        int read = 0;
        for (final ErrorStream meta : errors) {
            if (PipelineStepping.timeIsUp()) {
                break;
            }
            read++;
            progress.nowAndThen("Reading Error streams: " + read + " of " + errors.size());
            final Map<String, String> counts = new LinkedHashMap<>();
            meta.attributes().forEach((key, value) -> {
                if (COUNTS.contains(key)) {
                    counts.put(key, value);
                }
            });
            if (!counts.isEmpty() && counts.values().stream().noneMatch(CoverageReads::nonZero)) {
                // Counted, and clean (a find doesn't always give the counts: then it is read).
                continue;
            }
            if (meta.parentId() == null) {
                continue;
            }
            final List<ErrorTriage.Marker> markers;
            try {
                markers = streamSummaries.errorMarkers(meta.id(), MAX_MARKERS);
            } catch (final Exception e) {
                // An Error stream Stroom can't read (its volume gone): the batch's others still counted.
                LOGGER.debug(() -> LogUtil.message("Unable to read Error stream {}", meta.id()), e);
                continue;
            }
            final Map<String, Integer> bySeverity = new LinkedHashMap<>();
            final Set<String> loggedAt = new HashSet<>();
            for (final ErrorTriage.Marker marker : markers) {
                bySeverity.merge(NullSafe.string(marker.severity()), 1, Integer::sum);
                final Logged parsed = parseLogged(marker.message());
                if (parsed != null) {
                    loggedAt.add(NullSafe.string(marker.severity()));
                    found.add(new Logged(meta.parentId(), meta.createMs(), parsed.record(), parsed.rule(),
                            parsed.values(), parsed.caught()));
                } else {
                    sourceTypes.add(meta.parentId(), marker.message());
                }
            }
            // An Error stream can hold exactly 1,000 "Kept as Unknown" lines for 2,003 records, Stroom writing no more
            // of that severity.
            if (loggedAt.stream().anyMatch(severity -> bySeverity.get(severity) >= MAX_WRITTEN_MARKERS)) {
                capped.add(meta.parentId());
            }
        }
        return new LoggedRecords(found, read, capped, sourceTypes);
    }

    /// One raw record, as the mapping reads it, for an example.
    ///
    /// @param mapping   The pipeline's mapping.
    /// @param converter The pipeline's Data Splitter (XML), read by Stroom's own parser as processing reads the
    ///                  stream, or null to infer a spec from the text.
    /// @param raw       A raw stream.
    /// @param record    The record in it, from 0, as step_records takes it.
    /// @return The record shown, or null if it can't be read.
    String example(final TranslationMapping mapping, final String converter, final long raw, final int record) {
        final String text;
        try {
            text = sampleStreamTexts.read(List.of(raw)).texts().values().stream().findFirst().orElse("");
        } catch (final ToolRefusal e) {
            return null;
        }
        final List<Object> records;
        try {
            // The pipeline's own converter where it has one: examples read with an inferred spec can split records
            // otherwise than processing did.
            final SplitterSpec splitter = !"data_splitter".equals(mapping.input())
                    ? null
                    : converter != null
                            ? SplitterSpec.ofConverter(converter)
                            : SplitterDryRun.inferSpec(text).spec();
            records = LocalCheck.sampleRecords(mapping, text, splitter).records();
        } catch (final RuntimeException e) {
            // Only an example: a record this can't read leaves its kind without one.
            return null;
        }
        return record >= 0 && record < records.size()
                ? shown(records.get(record))
                : null;
    }

    /// A record, briefly.
    ///
    /// @param record A record: a map, an XML element or other text.
    /// @return Its first 12 fields as `name=value`, its XML, or its text; at most 400 characters.
    static String shown(final Object record) {
        if (record instanceof final Map<?, ?> map) {
            final List<String> fields = new ArrayList<>();
            map.entrySet().stream().limit(12).forEach(e -> fields.add(e.getKey() + "="
                                                                      + ToolText.str(e.getValue())));
            return ToolText.head(String.join(", ", fields), 400);
        }
        if (record instanceof final XmlTree.Element element) {
            return ToolText.head(XmlTree.toText(element), 400);
        }
        return ToolText.head(ToolText.str(record), 400);
    }

    /// For an XSLT that logs no Unknown records (saved before they were logged, or by hand): events kept as Unknown in
    /// its newest Events streams, grouped by TypeId and their kind: the values of the kind fields among their Data
    /// ([KindGroups]: not by every Data they carry, as optional fields would split one kind into many), else the names
    /// of the Data they carry.
    ///
    /// @param pipeline   The pipeline.
    /// @param streams    The most Events streams to read.
    /// @param perStream  The most records to read of each.
    /// @param kindFields The kind fields the build's rules test (none to take them by name).
    /// @return The counts and an example of each kind, and the raw streams they came from.
    SampledUnknown sampledUnknown(final DocRef pipeline,
                                  final int streams,
                                  final int perStream,
                                  final Collection<String> kindFields) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, pipeline)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.EVENTS)
                .build();
        final Map<UnknownKind, Integer> kinds = new LinkedHashMap<>();
        final Map<UnknownKind, Map<String, Object>> examples = new LinkedHashMap<>();
        final Set<Long> raws = new TreeSet<>();
        for (final MetaRow row : rows(streamReader.find(expression, streams, true))) {
            final Meta meta = row.getMeta();
            if (meta.getStatus() == Status.DELETED) {
                continue;
            }
            final List<String> bodies = new ArrayList<>();
            try {
                final StreamReader.Fetched first = streamReader.fetch(meta.getId(), 0, null);
                final long total = Math.min(first.totalItems() == null || first.totalItems() == 0
                        ? 1
                        : first.totalItems(), perStream);
                bodies.add(NullSafe.string(first.data()));
                for (long i = 1; i < total; i++) {
                    bodies.add(NullSafe.string(streamReader.fetch(meta.getId(), i, null).data()));
                }
            } catch (final RuntimeException e) {
                // An Events stream Stroom can't read: the others still sampled.
                LOGGER.debug(() -> LogUtil.message("Unable to read Events stream {}", meta.getId()), e);
                continue;
            }
            for (final String data : bodies) {
                if (data.contains("Unknown")) {
                    unknownIn(data, meta, kindFields, kinds, examples, raws);
                }
            }
        }
        return new SampledUnknown(kinds, examples, raws);
    }

    /// The events of some event types (by TypeId) in a pipeline's Events streams created since a time, newest first, up
    /// to so many streams and [#KEPT_UNSEEN_PARTS] parts in all, within the call's time: each type's records counted,
    /// and when it was first seen (the create time of the oldest stream read holding it).
    ///
    /// @param pipeline The pipeline.
    /// @param sinceMs  The time, in epoch milliseconds; streams created before it are not read.
    /// @param typeIds  The TypeIds.
    /// @param streams  The most streams to read.
    /// @return What was seen.
    TypesSeen typesSeen(final DocRef pipeline,
                        final long sinceMs,
                        final Collection<String> typeIds,
                        final int streams) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, pipeline)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.EVENTS)
                .addDateTerm(MetaFields.CREATE_TIME, Condition.GREATER_THAN_OR_EQUAL_TO, StreamProcessing.iso(sinceMs))
                .build();
        final ResultPage<MetaRow> page = streamReader.find(expression, streams + 1, true);
        final List<MetaRow> found = rows(page);
        final Map<String, Seen> seen = new LinkedHashMap<>();
        int read = 0;
        int partsLeft = KEPT_UNSEEN_PARTS;
        boolean stopped = false;
        for (final MetaRow row : found.subList(0, Math.min(streams, found.size()))) {
            final Meta meta = row.getMeta();
            if (meta.getStatus() == Status.DELETED) {
                read++;
                continue;
            }
            if (partsLeft <= 0 || PipelineStepping.timeIsUp()) {
                stopped = true;
                break;
            }
            try {
                final StreamReader.Fetched first = streamReader.fetch(meta.getId(), 0, null);
                final long parts = first.totalItems() == null || first.totalItems() == 0
                        ? 1
                        : first.totalItems();
                final Map<String, Integer> counted = new LinkedHashMap<>(typeIdsIn(NullSafe.string(first.data()),
                        typeIds));
                partsLeft--;
                for (long i = 1; i < parts; i++) {
                    if (partsLeft <= 0 || PipelineStepping.timeIsUp()) {
                        stopped = true;
                        break;
                    }
                    typeIdsIn(NullSafe.string(streamReader.fetch(meta.getId(), i, null).data()), typeIds)
                            .forEach((typeId, count) -> counted.merge(typeId, count, Integer::sum));
                    partsLeft--;
                }
                counted.forEach((typeId, count) -> seen.merge(typeId, new Seen(count, meta.getCreateMs()),
                        (was, now) -> new Seen(was.records() + now.records(), Math.min(was.firstMs(),
                                now.firstMs()))));
                if (stopped) {
                    break;
                }
                read++;
            } catch (final RuntimeException e) {
                // An Events stream Stroom can't read: the others still read, and the reading said to be partial.
                LOGGER.debug(() -> LogUtil.message("Unable to read Events stream {}", meta.getId()), e);
                stopped = true;
            }
        }
        return new TypesSeen(seen, read, !stopped && found.size() <= streams && read == found.size());
    }

    /// @param data    Events XML (a part of an Events stream).
    /// @param typeIds The TypeIds looked for.
    /// @return The events of each TypeId the text holds, by TypeId; none for one it doesn't.
    static Map<String, Integer> typeIdsIn(final String data, final Collection<String> typeIds) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        final Matcher found = TYPE_ID.matcher(data);
        while (found.find()) {
            final String typeId = found.group(1).strip().replace("&amp;", "&");
            if (typeIds.contains(typeId)) {
                out.merge(typeId, 1, Integer::sum);
            }
        }
        return out;
    }

    /// The events kept as Unknown in a part of an Events stream, counted by kind, an example of each kept.
    ///
    /// @param data       The part's text.
    /// @param meta       The Events stream.
    /// @param kindFields The kind fields the build's rules test (none to take them by name).
    /// @param kinds      The kinds, counted into.
    /// @param examples   An example of each kind, kept into.
    /// @param raws       The raw streams they came from, added to.
    static void unknownIn(final String data,
                          final Meta meta,
                          final Collection<String> kindFields,
                          final Map<UnknownKind, Integer> kinds,
                          final Map<UnknownKind, Map<String, Object>> examples,
                          final Set<Long> raws) {
        final List<XmlElement> events;
        try {
            events = CefEvents.eventsOf(StreamReader.rootClosed(data));
        } catch (final XmlParser.XmlParseException e) {
            return;
        }
        for (final XmlElement event : events) {
            if (!"Unknown".equals(CefEvents.eventKind(event))) {
                continue;
            }
            final Map<String, String> values = CefEvents.eventValues(event);
            final Matcher matcher = DATA_NAME.matcher(String.join(" ", values.keySet()));
            final List<String> found = new ArrayList<>();
            while (matcher.find()) {
                found.add(matcher.group(1));
            }
            final String kind = KindGroups.kindKeyOf(dataValues(values), kindFields);
            final List<String> sorted = found.stream().sorted().toList();
            final UnknownKind key = kind != null
                    ? new UnknownKind(values.getOrDefault("EventDetail/TypeId", ""), kind, List.of())
                    : new UnknownKind(values.getOrDefault("EventDetail/TypeId", ""), null,
                            List.copyOf(sorted.subList(0, Math.min(6, sorted.size()))));
            kinds.merge(key, 1, Integer::sum);
            examples.computeIfAbsent(key, k -> {
                final Map<String, Object> example = new LinkedHashMap<>();
                example.put("events_stream", meta.getId());
                example.put("raw_stream", meta.getParentMetaId());
                final Map<String, String> shown = new LinkedHashMap<>();
                values.entrySet().stream().limit(14).forEach(e -> shown.put(e.getKey(), e.getValue()));
                example.put("values", shown);
                return example;
            });
            if (meta.getParentMetaId() != null) {
                raws.add(meta.getParentMetaId());
            }
        }
    }

    // An event's Data values by their names (the innermost Data's name for a nested one).
    private static Map<String, Object> dataValues(final Map<String, String> values) {
        final Map<String, Object> out = new LinkedHashMap<>();
        values.forEach((path, value) -> {
            final Matcher valued = DATA_VALUE.matcher(path);
            if (valued.find()) {
                out.putIfAbsent(valued.group(1), value);
            }
        });
        return out;
    }

    /// @param pipeline The pipeline.
    /// @return One of the Events streams it wrote, if any (the newest), with its meta values.
    List<MetaRow> anyEvents(final DocRef pipeline) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, pipeline)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.EVENTS)
                .build();
        return rows(streamReader.find(expression, 1, true));
    }

    /// The newest streams of a type the pipeline wrote.
    ///
    /// @param pipeline The pipeline.
    /// @param type     The stream type, e.g. [StreamTypeNames#ERROR].
    /// @param limit    The most streams to find.
    /// @return Its streams of that type (not deleted), newest first, with their meta values.
    List<MetaRow> newest(final DocRef pipeline, final String type, final int limit) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, pipeline)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, type)
                .build();
        return rows(streamReader.find(expression, limit, true)).stream()
                .filter(row -> row.getMeta().getStatus() != Status.DELETED)
                .toList();
    }

    /// The Events streams the pipeline wrote from these raw streams (their documents are in the index).
    ///
    /// @param pipeline The pipeline.
    /// @param raws     Raw streams.
    /// @return The Events streams' Ids (not deleted), in order.
    List<Long> oldEvents(final DocRef pipeline, final List<Long> raws) {
        final Set<Long> out = new TreeSet<>();
        for (int n = 0; n < raws.size(); n += 50) {
            final ExpressionOperator.Builder parents = ExpressionOperator.builder().op(Op.OR);
            raws.subList(n, Math.min(raws.size(), n + 50))
                    .forEach(raw -> parents.addIdTerm(MetaFields.PARENT_ID, Condition.EQUALS, raw));
            final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                    .addOperator(parents.build())
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.EVENTS)
                    .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, pipeline)
                    .build();
            rows(streamReader.find(expression, 500, true)).stream()
                    .map(MetaRow::getMeta)
                    .filter(meta -> meta.getStatus() != Status.DELETED)
                    .forEach(meta -> out.add(meta.getId()));
        }
        return List.copyOf(out);
    }

    /// The raw streams the pipeline processed into the Events streams it wrote with an Id in a range: a review's
    /// range of Error stream Ids (after the last call's, up to this one's last), so each Events stream falls in one
    /// call's range only.
    ///
    /// @param pipeline The pipeline.
    /// @param after    The Id the range starts after.
    /// @param upTo     The last Id in the range, or null for no end.
    /// @param limit    The most raw streams.
    /// @return The raw streams (each once), oldest first, and whether there were more than the limit.
    ProcessedRaws processedRaws(final DocRef pipeline, final long after, final Long upTo, final int limit) {
        final ExpressionOperator.Builder expression = ExpressionOperator.builder().op(Op.AND)
                .addDocRefTerm(MetaFields.PIPELINE, Condition.IS_DOC_REF, pipeline)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.EVENTS)
                .addIdTerm(MetaFields.ID, Condition.GREATER_THAN, after);
        if (upTo != null) {
            expression.addIdTerm(MetaFields.ID, Condition.LESS_THAN_OR_EQUAL_TO, upTo);
        }
        final Set<Long> raws = new TreeSet<>();
        boolean more = false;
        for (final MetaRow row : rows(streamReader.find(expression.build(), limit + 1, false))) {
            final Meta meta = row.getMeta();
            if (meta.getStatus() == Status.DELETED || meta.getParentMetaId() == null) {
                continue;
            }
            if (raws.size() >= limit && !raws.contains(meta.getParentMetaId())) {
                more = true;
                break;
            }
            raws.add(meta.getParentMetaId());
        }
        return new ProcessedRaws(List.copyOf(raws), more);
    }

    /// The newest streams of a type on a feed.
    ///
    /// @param feed  The feed's name.
    /// @param type  The stream type, e.g. [StreamTypeNames#RAW_EVENTS].
    /// @param limit The most streams to find.
    /// @return Their Ids (not deleted), newest first.
    List<Long> newestOnFeed(final String feed, final String type, final int limit) {
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, type)
                .build();
        return rows(streamReader.find(expression, limit, true)).stream()
                .map(MetaRow::getMeta)
                .filter(meta -> meta.getStatus() != Status.DELETED)
                .map(Meta::getId)
                .toList();
    }

    /// A few of the newest raw streams on the feed the pipeline's Events are in.
    ///
    /// @param anyEvents Events streams the pipeline wrote ([#anyEvents]).
    /// @return Up to 3 raw streams, newest first; none if the feed isn't known.
    List<Long> newestRaw(final List<MetaRow> anyEvents) {
        final String feed = anyEvents.stream()
                .map(row -> row.getMeta().getFeedName())
                .filter(NullSafe::isNonBlankString)
                .findFirst()
                .orElse(null);
        if (feed == null) {
            return List.of();
        }
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.RAW_EVENTS)
                .build();
        return rows(streamReader.find(expression, 50, true)).stream()
                .map(MetaRow::getMeta)
                .sorted((a, b) -> Long.compare(b.getCreateMs(), a.getCreateMs()))
                .limit(3)
                .map(Meta::getId)
                .toList();
    }

    private static List<MetaRow> rows(final ResultPage<MetaRow> page) {
        return NullSafe.list(NullSafe.get(page, ResultPage::getValues));
    }

    private static boolean nonZero(final String value) {
        try {
            return NullSafe.isNonBlankString(value) && Long.parseLong(value.strip()) != 0;
        } catch (final NumberFormatException e) {
            return true;
        }
    }


    // --------------------------------------------------------------------------------


    /// An Error stream, as a find gives it.
    ///
    /// @param id         Its Id.
    /// @param parentId   The raw stream it is of, or null.
    /// @param createMs   When it was made.
    /// @param attributes Its meta values, e.g. `Warning Count`.
    record ErrorStream(long id, Long parentId, Long createMs, Map<String, String> attributes) {

    }

    /// A batch of Error streams.
    ///
    /// @param errors The Error streams.
    /// @param more   The Id to continue after, or null when there are no more.
    record ErrorBatch(List<ErrorStream> errors, Long more) {

    }

    /// A record the generated translation logged as missed.
    ///
    /// @param raw     The raw stream it is in.
    /// @param created When its Error stream was made, or null.
    /// @param record  The record (from 0).
    /// @param rule    The rule that kept it as Unknown or caught it, or null for no rule matched.
    /// @param values  The values the rules test.
    /// @param caught  Whether a catch-all rule took it (a kind no rule names), not one kept as Unknown.
    record Logged(long raw, Long created, int record, String rule, Map<String, String> values, boolean caught) {

        /// A record no rule matched (no rule), or a rule kept as Unknown.
        Logged(final long raw, final Long created, final int record, final String rule,
               final Map<String, String> values) {
            this(raw, created, record, rule, values, false);
        }
    }

    /// The records logged in a batch of Error streams.
    ///
    /// @param records The records.
    /// @param read    How many of the Error streams were gone through.
    /// @param capped  The raw streams whose Error stream held as many log lines of a severity as Stroom writes
    ///                ([#MAX_WRITTEN_MARKERS]): their counts are short.
    /// @param sourceTypes What the XSLT logged of an aggregated feed's source types in them: a whole translation's
    ///                    values its survey didn't see.
    record LoggedRecords(List<Logged> records, int read, List<Long> capped, SourceTypeLines sourceTypes) {

        /// Records logged, none of their Error streams capped.
        ///
        /// @param records The records logged.
        /// @param read    How many of the Error streams were gone through.
        LoggedRecords(final List<Logged> records, final int read) {
            this(records, read, List.of(), new SourceTypeLines());
        }

        /// Records logged, with the raw streams whose Error streams were capped; no source type lines.
        ///
        /// @param records The records logged.
        /// @param read    How many of the Error streams were gone through.
        /// @param capped  The raw streams whose Error stream was capped.
        LoggedRecords(final List<Logged> records, final int read, final List<Long> capped) {
            this(records, read, capped, new SourceTypeLines());
        }
    }

    /// The raw streams a pipeline processed, in a review's range.
    ///
    /// @param raws The raw streams, oldest first.
    /// @param more True if there were more than were asked for.
    record ProcessedRaws(List<Long> raws, boolean more) {

    }

    /// A kind of Unknown event: its TypeId and its kind value, else the names of the Data it carries.
    ///
    /// @param typeId Its TypeId, or "".
    /// @param kind   Its kind key ([KindGroups]: `Operation=Set-Mailbox`), or null where its Data hold no kind value.
    /// @param data   Without a kind value, up to 6 Data names, sorted; else none.
    record UnknownKind(String typeId, String kind, List<String> data) {

    }

    /// Unknown events sampled.
    ///
    /// @param kinds    How many of each kind, in the order first seen.
    /// @param examples An example of each kind: `events_stream`, `raw_stream`, `values`.
    /// @param raws     The raw streams they came from.
    record SampledUnknown(Map<UnknownKind, Integer> kinds,
                          Map<UnknownKind, Map<String, Object>> examples,
                          Set<Long> raws) {

    }

    /// The events of some event types seen in a pipeline's Events streams ([#typesSeen]).
    ///
    /// @param seen  Each type seen, by TypeId; a type not seen is absent.
    /// @param read  The Events streams read.
    /// @param whole True if every part of every Events stream created since the time was read: false where the
    ///              stream or part caps, or the call's time, stopped the reading.
    record TypesSeen(Map<String, Seen> seen, int read, boolean whole) {

    }

    /// One event type's events seen.
    ///
    /// @param records The events.
    /// @param firstMs The create time of the oldest Events stream read holding one, in epoch milliseconds.
    record Seen(int records, long firstMs) {

    }

    /// What a pipeline's XSLT logged of an aggregated feed's source types in the Error streams read: a whole
    /// translation's values of the source type field its survey didn't see, each with the raw streams it was met in.
    /// A source type group's records passed over are told from the raw streams instead
    /// ([SourceTypeCoverage]); the line older group XSLTs logged of them ([XsltGenerator#PASSED_OVER]) is
    /// taken as one of these and not counted.
    static final class SourceTypeLines {

        private final Map<String, Set<Long>> unseen = new LinkedHashMap<>();
        private String field;

        /// Reads one log line, if it is one of these; other lines are left alone.
        ///
        /// @param raw     The raw stream the line was logged for, or null.
        /// @param message The line's message.
        /// @return True if it was one of these lines.
        boolean add(final Long raw, final String message) {
            final String text = NullSafe.string(message);
            if (PASSED_OVER_LINE.matcher(text).find()) {
                // An older group XSLT's count: the records passed over are told from the raw streams.
                return true;
            }
            final Matcher found = UNSEEN_LINE.matcher(text);
            if (found.find()) {
                field = found.group(2);
                final Set<Long> streams = unseen.computeIfAbsent(found.group(1), ignored -> new TreeSet<>());
                if (raw != null && streams.size() < UNSEEN_SOURCE_TYPE_STREAMS) {
                    streams.add(raw);
                }
                return true;
            }
            return false;
        }

        /// @return Each value a whole translation's survey didn't see, with up to [#UNSEEN_SOURCE_TYPE_STREAMS] raw
        /// streams it was met in, in the order first met.
        Map<String, Set<Long>> unseen() {
            return Collections.unmodifiableMap(unseen);
        }

        /// @return The source type field the unseen values' lines named, or null if none was logged.
        String field() {
            return field;
        }

        /// @return True if no such line was read.
        boolean isEmpty() {
            return unseen.isEmpty();
        }

        /// @return The raw streams the lines were logged for.
        Set<Long> rawStreams() {
            final Set<Long> out = new TreeSet<>();
            unseen.values().forEach(out::addAll);
            return out;
        }
    }
}
