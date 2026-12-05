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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.catalogue.DocumentedMatches;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SourceTypeMeta;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.meta.shared.Meta;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The documented search (decided by the user 2026-12-05): documented event types (`basis: documentation`) the
/// build's sample has no record of, looked for through the whole feed, newest streams first, a step a call as
/// survey_feed's `find=` reads (up to [FeedParts#STREAMS_A_CALL] streams, within the call's time, carrying on from the
/// oldest stream read), each stream read to the survey's depth ([FeedParts]). Every record read is matched, whatever
/// its source type (the build's scope ignored), read as the build's catalogue reads its records; each type's records
/// are counted by source type, a few of those in the build's scope located (to join its sample), and the near misses
/// of its conditions kept ([DocumentedMatches]).
///
/// The search's state is JSON, kept with the catalogue's confirmation by the caller: each feed's progress, the totals,
/// and each type's findings.
final class DocumentedSearch {

    /// The records of a type in the build's scope located, to join the build's sample.
    static final int LOCATIONS_KEPT = 5;
    /// The streams said of a type's records under a source type.
    static final int STREAMS_KEPT = 20;
    /// The most streams counted as left to read.
    static final int LEFT_COUNTED = 5_000;
    /// A type's records in the build's scope.
    static final String IN_SCOPE = "in_scope";
    /// A type's records under other source types, by source type.
    static final String ELSEWHERE = "elsewhere";
    /// A type's near misses ([DocumentedMatches#nearMisses]).
    static final String NEAR_MISSES = "near_misses";
    /// A type's located records in the build's scope, each `[stream, part, record]`.
    static final String LOCATIONS = "locations";
    /// Records.
    static final String RECORDS = "records";
    /// Streams.
    static final String STREAMS = "streams";
    /// Each feed's progress.
    static final String FEEDS = "feeds";
    /// Each type's findings.
    static final String TYPES = "types";
    /// The streams read in all.
    static final String STREAMS_READ = "streams_read";
    /// The records read in all.
    static final String RECORDS_READ = "records_read";
    /// A feed's oldest stream read: the next call reads those below it.
    static final String BELOW = "below";
    /// Whether a feed has no stream left to read.
    static final String FINISHED = "finished";
    /// The streams left to read, counted to one more than [#LEFT_COUNTED]; absent where the call's time stopped the
    /// reading before they were counted.
    static final String LEFT = "left";
    /// What a source type with no registry row is said as: its value.
    static final String VALUE_PREFIX = "value ";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DocumentedSearch.class);
    // The source type of records whose source type field holds no value a registry row matches, nor any value.
    private static final String NO_SOURCE_TYPE = SourceTypeScope.UNMATCHED;

    private final FeedParts parts;

    /// @param parts Lists and reads the feed's streams.
    DocumentedSearch(final FeedParts parts) {
        this.parts = parts;
    }

    /// One call's search: the next streams of each feed read, newest first, below the oldest read before.
    ///
    /// @param context The call's context.
    /// @param where   The feeds searched, and the stream type.
    /// @param reading How the build's catalogue reads a record.
    /// @param scope   The build's source type scope, or null for a feed of one source (every record the build's).
    /// @param types   The documented event types looked for.
    /// @param before  The search's state before the call (empty for none).
    /// @return The search's state after it, and what the call found.
    Step search(final ToolCallContext context,
                final Where where,
                final Reading reading,
                final SourceTypeScope scope,
                final List<EventType> types,
                final Map<String, Object> before) {
        final Map<String, Object> state = copy(before);
        final Map<String, Object> feeds = copyMap(state.get(FEEDS));
        final Map<String, Object> found = copyMap(state.get(TYPES));
        final DocumentedMatches matcher = new DocumentedMatches(types);
        final Tally tally = new Tally(types, scope, reading, matcher, found);
        int budget = FeedParts.STREAMS_A_CALL;
        boolean stopped = false;
        int readNow = 0;
        for (final String feed : where.feeds()) {
            final Map<String, Object> progress = copyMap(feeds.get(feed));
            if (budget <= 0 || stopped || Boolean.TRUE.equals(progress.get(FINISHED))) {
                feeds.put(feed, progress);
                continue;
            }
            final Long below = progress.get(BELOW) instanceof final Number number
                    ? number.longValue()
                    : null;
            final List<Meta> streams = parts.newest(feed, where.streamType(), below, budget);
            if (streams.isEmpty()) {
                progress.put(FINISHED, true);
                feeds.put(feed, progress);
                continue;
            }
            final FeedParts.Read read = parts.read(context, feed, streams, scope == null
                    ? null
                    : scope.field(), tally::records);
            readNow += read.streamsRead().size();
            budget -= read.streamsRead().size();
            read.streamsRead().stream().mapToLong(Long::longValue).min().ifPresent(oldest -> progress.put(BELOW,
                    below == null
                            ? oldest
                            : Math.min(below, oldest)));
            progress.put(STREAMS_READ, number(progress.get(STREAMS_READ)) + read.streamsRead().size());
            stopped = read.stopped() || read.streamsRead().size() < streams.size();
            feeds.put(feed, progress);
        }
        // The streams left: none where every feed is read to its oldest. Not counted once the call's time stopped
        // the reading (listing them would end the call, its findings unkept): the next call counts them.
        Long left = stopped
                ? null
                : 0L;
        for (final String feed : where.feeds()) {
            final Map<String, Object> progress = copyMap(feeds.get(feed));
            if (left != null && !Boolean.TRUE.equals(progress.get(FINISHED))) {
                final Long below = progress.get(BELOW) instanceof final Number number
                        ? number.longValue()
                        : null;
                final int count = parts.newest(feed, where.streamType(), below, LEFT_COUNTED + 1).size();
                if (count == 0) {
                    progress.put(FINISHED, true);
                }
                left += count;
            }
            feeds.put(feed, progress);
        }
        for (final EventType type : types) {
            final Map<String, Object> entry = copyMap(found.get(type.typeId()));
            entry.put(NEAR_MISSES, matcher.nearMisses(type, JsonValues.maps(entry.get(NEAR_MISSES))));
            found.put(type.typeId(), entry);
        }
        state.put(FEEDS, feeds);
        state.put(TYPES, found);
        state.put(STREAMS_READ, number(state.get(STREAMS_READ)) + readNow);
        state.put(RECORDS_READ, number(state.get(RECORDS_READ)) + tally.recordsRead);
        if (left == null) {
            state.remove(LEFT);
        } else {
            state.put(LEFT, Math.min(left, LEFT_COUNTED + 1));
        }
        return new Step(state, readNow, tally.recordsRead, tally.foundNow, stopped, left != null
                                                                                   && left > LEFT_COUNTED);
    }

    /// @param state A search's state.
    /// @return Whether every feed is read to its oldest stream.
    static boolean finished(final Map<String, Object> state) {
        final Map<String, Object> feeds = JsonValues.mapOrEmpty(state.get(FEEDS));
        return !feeds.isEmpty() && feeds.values().stream()
                .allMatch(progress -> Boolean.TRUE.equals(JsonValues.mapOrEmpty(progress).get(FINISHED)));
    }

    /// @param state  A search's state.
    /// @param typeId A TypeId.
    /// @return Its records in the build's scope, found so far.
    static long inScope(final Map<String, Object> state, final String typeId) {
        return number(JsonValues.mapOrEmpty(findings(state, typeId).get(IN_SCOPE)).get(RECORDS));
    }

    /// @param state  A search's state.
    /// @param typeId A TypeId.
    /// @return Its records under other source types found so far, by source type.
    static Map<String, Object> elsewhere(final Map<String, Object> state, final String typeId) {
        return JsonValues.mapOrEmpty(findings(state, typeId).get(ELSEWHERE));
    }

    /// @param state  A search's state.
    /// @param typeId A TypeId.
    /// @return What was found of it: [#IN_SCOPE], [#ELSEWHERE], [#NEAR_MISSES], [#LOCATIONS].
    static Map<String, Object> findings(final Map<String, Object> state, final String typeId) {
        return JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(state.get(TYPES)).get(typeId));
    }

    /// @param state  A search's state.
    /// @param typeId A TypeId.
    /// @return Its records located in the build's scope, each `[stream, part, record]`.
    static List<List<Long>> locations(final Map<String, Object> state, final String typeId) {
        final List<List<Long>> out = new ArrayList<>();
        for (final Object item : JsonValues.listOrEmpty(findings(state, typeId).get(LOCATIONS))) {
            if (item instanceof final List<?> at && at.size() == 3) {
                out.add(List.of(number(at.get(0)), number(at.get(1)), number(at.get(2))));
            }
        }
        return out;
    }

    private static Map<String, Object> copy(final Map<String, Object> map) {
        return new LinkedHashMap<>(map == null
                ? Map.of()
                : map);
    }

    private static Map<String, Object> copyMap(final Object value) {
        return new LinkedHashMap<>(JsonValues.mapOrEmpty(value));
    }

    static long number(final Object value) {
        return value instanceof final Number number
                ? number.longValue()
                : 0;
    }


    // --------------------------------------------------------------------------------


    // What a call reads: each part's records grouped by source type, each group read as the build reads a record and
    // matched; counted into each type's findings.
    private static final class Tally {

        private final List<EventType> types;
        private final SourceTypeScope scope;
        private final Reading reading;
        private final DocumentedMatches matcher;
        private final Map<String, Object> found;
        private final Set<String> foundNow = new LinkedHashSet<>();
        private long recordsRead;

        private Tally(final List<EventType> types,
                      final SourceTypeScope scope,
                      final Reading reading,
                      final DocumentedMatches matcher,
                      final Map<String, Object> found) {
            this.types = types;
            this.scope = scope;
            this.reading = reading;
            this.matcher = matcher;
            this.found = found;
        }

        private void records(final FeedParts.PartRecords part) {
            final int size = part.chunk().records().size();
            recordsRead += size;
            // The records by source type, and whether each source type is the build's.
            final Map<String, List<Integer>> bySourceType = new LinkedHashMap<>();
            final Map<String, Boolean> ours = new LinkedHashMap<>();
            for (int index = 0; index < size; index++) {
                final Map<String, Object> parsed = SourceTypeMeta.withPart(part.chunk().parsedAt(index),
                        part.partFields());
                final String sourceType = sourceType(parsed);
                bySourceType.computeIfAbsent(sourceType, k -> new ArrayList<>()).add(index);
                ours.putIfAbsent(sourceType, scope == null || scope.inScope(parsed));
            }
            bySourceType.forEach((sourceType, indexes) -> match(part, sourceType, ours.get(sourceType), indexes));
        }

        private String sourceType(final Map<String, Object> parsed) {
            if (scope == null) {
                return "";
            }
            final Optional<String> named = scope.sourceType(parsed);
            if (named.isPresent()) {
                return named.get();
            }
            final String value = scope.value(parsed);
            return value == null || value.isBlank()
                    ? NO_SOURCE_TYPE
                    : VALUE_PREFIX + "'" + value + "'";
        }

        private void match(final FeedParts.PartRecords part,
                           final String sourceType,
                           final boolean ours,
                           final List<Integer> indexes) {
            final CatalogueSample sample = sample(part.text(indexes));
            if (sample == null) {
                return;
            }
            final List<BitSet> matched = matcher.match(sample);
            for (int t = 0; t < types.size(); t++) {
                final int records = matched.get(t).cardinality();
                if (records == 0) {
                    continue;
                }
                final EventType type = types.get(t);
                foundNow.add(type.typeId());
                final Map<String, Object> entry = copyMap(found.get(type.typeId()));
                if (ours) {
                    entry.put(IN_SCOPE, counted(entry.get(IN_SCOPE), records, part.stream()));
                    final List<Object> located = new ArrayList<>(JsonValues.listOrEmpty(entry.get(LOCATIONS)));
                    if (located.size() < LOCATIONS_KEPT) {
                        locate(part, indexes, type, located);
                        entry.put(LOCATIONS, located);
                    }
                } else {
                    // Located too, for the build of that source type's group to start with them.
                    final Map<String, Object> elsewhere = copyMap(entry.get(ELSEWHERE));
                    final Map<String, Object> there = counted(elsewhere.get(sourceType), records, part.stream());
                    final List<Object> located = new ArrayList<>(JsonValues.listOrEmpty(there.get(LOCATIONS)));
                    if (located.size() < LOCATIONS_KEPT) {
                        locate(part, indexes, type, located);
                        there.put(LOCATIONS, located);
                    }
                    elsewhere.put(sourceType, there);
                    entry.put(ELSEWHERE, elsewhere);
                }
                found.put(type.typeId(), entry);
            }
        }

        // The records' text read as the build's catalogue reads its records; null where it can't be (said in the
        // log: a source type of another format than the build's, say).
        private CatalogueSample sample(final String text) {
            try {
                return CatalogueSample.read(reading.mapping(), List.of(text), reading.splitter(), reading.cutLength(),
                        reading.variantField());
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Records not read as the build reads them: {}", e.getMessage()));
                return null;
            }
        }

        // Where the type's records are among the indexes, halving them until each found is one record, up to the
        // most kept.
        private void locate(final FeedParts.PartRecords part,
                            final List<Integer> indexes,
                            final EventType type,
                            final List<Object> located) {
            if (located.size() >= LOCATIONS_KEPT || indexes.isEmpty()) {
                return;
            }
            final CatalogueSample sample = sample(part.text(indexes));
            if (sample == null || DocumentedMatches.recognised(sample, List.of(type)).getFirst().isEmpty()) {
                return;
            }
            if (indexes.size() == 1) {
                final List<Long> at = List.of(part.stream(), (long) part.part(),
                        part.location().applyAsLong(indexes.getFirst()));
                if (!located.contains(at)) {
                    located.add(at);
                }
                return;
            }
            final int half = indexes.size() / 2;
            locate(part, indexes.subList(0, half), type, located);
            locate(part, indexes.subList(half, indexes.size()), type, located);
        }

        // A source type's count with a part's records added: its records, and the streams holding them (the first
        // few).
        private static Map<String, Object> counted(final Object before, final int records, final long stream) {
            final Map<String, Object> out = copyMap(before);
            out.put(RECORDS, number(out.get(RECORDS)) + records);
            final List<Object> streams = new ArrayList<>(JsonValues.listOrEmpty(out.get(STREAMS)));
            if (streams.stream().noneMatch(id -> number(id) == stream) && streams.size() < STREAMS_KEPT) {
                streams.add(stream);
            }
            out.put(STREAMS, streams);
            return out;
        }
    }


    // --------------------------------------------------------------------------------


    /// The feeds searched.
    ///
    /// @param feeds      The feeds, in the order searched.
    /// @param streamType Their stream type, e.g. `Raw Events`.
    record Where(List<String> feeds, String streamType) {

    }

    /// How the build's catalogue reads a record ([CatalogueReading]).
    ///
    /// @param mapping      The reading the conditions are evaluated by.
    /// @param splitter     The Data Splitter a data_splitter input is read with, or null.
    /// @param cutLength    Where processing cuts the build's JSON strings.
    /// @param variantField The field a record's line format is written in, or null.
    record Reading(TranslationMapping mapping, SplitterSpec splitter, int cutLength, String variantField) {

    }

    /// One call's search.
    ///
    /// @param state       The search's state after it.
    /// @param streamsRead The streams it read.
    /// @param recordsRead The records it read.
    /// @param foundNow    The TypeIds it found records of.
    /// @param stopped     True when the call's time stopped it.
    /// @param moreLeft    True when more streams are left than were counted ([#LEFT_COUNTED]).
    record Step(Map<String, Object> state,
                int streamsRead,
                long recordsRead,
                Set<String> foundNow,
                boolean stopped,
                boolean moreLeft) {

    }
}
