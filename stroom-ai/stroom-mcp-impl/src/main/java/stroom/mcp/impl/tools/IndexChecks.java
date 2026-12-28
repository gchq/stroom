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

import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.fielddoc.IndexFieldDocs;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.processing.MergedPipeline.TranslationDoc;
import stroom.ai.impl.tools.processing.XsltStages;
import stroom.ai.impl.tools.processing.XsltStages.Stage;
import stroom.ai.impl.tools.processing.XsltStages.StagedXslt;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Counted;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.tools.query.IndexSearches.Probe;
import stroom.ai.impl.tools.query.MisleadingSearches;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.streams.SteppingWalks.Walk;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamReader.Fetched;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.dashboard.shared.Automate;
import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.Dimension;
import stroom.dashboard.shared.LayoutConstraints;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.dashboard.shared.Size;
import stroom.dashboard.shared.SplitLayoutConfig;
import stroom.dashboard.shared.TabConfig;
import stroom.dashboard.shared.TabLayoutConfig;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.dashboard.shared.TextComponentSettings;
import stroom.docref.DocRef;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.query.api.Column;
import stroom.query.api.ColumnRef;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.TimeRange;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/// verify_index's checks of an index: searches of the sample's streams through Stroom, as a dashboard makes them
/// (nothing saved), each hit traced back to the record it came from by stepping the indexing pipeline.
class IndexChecks {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexChecks.class);

    /// A stream's documents counted with the others; past this, each stream is counted whole on its own (by
    /// Elasticsearch where ES|QL can be used), so a count that falls short names the stream.
    static final long FULL_COUNT = 10_000;
    // What a long stream's count covers.
    private static final String EVERY_EVENT = "every event";
    // How long ES|QL may take to count the long streams.
    private static final Duration ESQL_TIME_LIMIT = Duration.ofSeconds(60);
    // Later than any event's time, so a search for one before it finds any with a time.
    private static final Instant FAR_FUTURE = Instant.parse("3000-01-01T00:00:00Z");
    // The earliest 30-day period searched for the earliest event; an event before it is found by a sorted search.
    private static final long OLDEST_PERIOD = Math.floorDiv(Math.floorDiv(
            Instant.parse("1000-01-01T00:00:00Z").getEpochSecond(), 86_400L), 30L);
    // The most searches made to find the earliest event's 30-day period, before a sorted search.
    private static final int MOST_PERIOD_SEARCHES = 64;
    // How documents counted beforehand by stream were counted.
    private static final String GROUPED_COUNT = "by the search grouped by stream and event type (by_type's)";
    /// The columns kept hidden on a verification dashboard, for its text pane and for tracing hits.
    static final List<String> IDS = List.of("StreamId", "EventId");
    /// Where a promoted verification dashboard's time range starts: the last 7 days, through the end of today.
    static final String PROMOTED_WINDOW = "day()-7d";
    /// The key of a check that is false when the Events give no count for it.
    static final String INDEPENDENT = "independent";
    /// How the documents check of the streams starts.
    static final String DOCUMENTS_CHECK = "documents for streams";
    // The documents check's key among the checks run, never kept as passed.
    private static final String DOCUMENTS = "documents";
    // What a time range check says between its field and its range.
    private static final String BETWEEN = " between ";
    /// The conditions a search takes, as a dashboard's.
    static final List<String> CONDITIONS = List.of("EQUALS", "NOT_EQUALS", "CONTAINS", "STARTS_WITH", "ENDS_WITH",
            "MATCHES_REGEX", "GREATER_THAN", "GREATER_THAN_OR_EQUAL_TO", "LESS_THAN", "LESS_THAN_OR_EQUAL_TO",
            "BETWEEN", "IN", "IS_NULL", "IS_NOT_NULL");
    /// The time between counts while the index catches up.
    static final Duration CATCH_UP = Duration.ofSeconds(5);

    private static final String QUERY_ID = "query-VERIFY";
    private static final String TABLE_ID = "table-VERIFY";
    private static final String TEXT_ID = "text-VERIFY";
    private static final String MODEL_VERSION = "7.2.0";
    private static final String TEXT_MODEL_VERSION = "7.8.0";
    private static final int PAGE = 100;
    // How Stroom's warning starts that it cut a long string in a search's results (its maxStringFieldLength).
    private static final String CUT_SHORT = "Truncating string to ";
    // The most of those warnings a check gives.
    private static final int CUT_SHORT_SHOWN = 3;
    /// The most streams a verification dashboard's query names, a StreamId term each.
    static final int MAX_STREAM_TERMS = 50;
    private static final DateTimeFormatter WINDOW = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'.000Z'")
            .withZone(ZoneOffset.UTC);
    // What a stepped record, a record not found and one whose step failed are kept as, by stream and record.
    private static final Object NOT_FOUND = new Object();

    private final IndexSearches indexSearches;
    private final PipelineStepping stepping;
    private final StreamReader streamReader;
    private final IndexingMemory memory;
    private final IndexTemplateAgreements agreements;
    private final Sleeper sleeper;
    // Tells each XSLT's stage; none in tests that make this themselves.
    private XsltStages xsltStages;
    // Counts an Elastic Index's long streams; none where Stroom has no Elasticsearch module.
    private ElasticEsql esql;

    /// @param indexSearches Searches the index as a dashboard does.
    /// @param stepping      Steps the indexing pipeline to trace hits.
    /// @param streamReader  Counts the events of a stream.
    /// @param memory        Keeps the checks that passed in the session.
    /// @param agreements    Digests the indexing pipeline's code.
    @Inject
    IndexChecks(final IndexSearches indexSearches,
                final PipelineStepping stepping,
                final StreamReader streamReader,
                final IndexingMemory memory,
                final IndexTemplateAgreements agreements) {
        this(indexSearches, stepping, streamReader, memory, agreements, IndexChecks::sleep);
    }

    /// As the injected constructor, with the wait while the index catches up given, for tests.
    IndexChecks(final IndexSearches indexSearches,
                final PipelineStepping stepping,
                final StreamReader streamReader,
                final IndexingMemory memory,
                final IndexTemplateAgreements agreements,
                final Sleeper sleeper) {
        this.indexSearches = indexSearches;
        this.stepping = stepping;
        this.streamReader = streamReader;
        this.memory = memory;
        this.agreements = agreements;
        this.sleeper = sleeper;
    }

    /// Tells each XSLT's stage (set by injection; none in tests that make this themselves, which trace the
    /// pipeline's first own XSLT): a hit is traced at the indexing XSLT, never an Events decorator before it.
    ///
    /// @param xsltStages The stage classification.
    @Inject
    void setXsltStages(final XsltStages xsltStages) {
        this.xsltStages = xsltStages;
    }

    /// @param esql Runs ES|QL on an Elastic Index's index, to count each long stream's documents whole; none where
    ///             Stroom has no Elasticsearch module.
    @com.google.inject.Inject(optional = true)
    void setEsql(final ElasticEsql esql) {
        this.esql = esql;
    }

    // --------------------------------------------------------------------------------
    // Searches that would mislead.
    // --------------------------------------------------------------------------------

    /// IS_NOT_NULL and IS_NULL on Elasticsearch searched as what they mean there
    /// ([MisleadingSearches#elasticsearchNullAs]): Stroom matches every document with either on Elasticsearch.
    /// IS_NOT_NULL on a string field is a non-empty value (MATCHES_REGEX '.+'), as EQUALS '*' finds an empty
    /// string too. Refused with advice, an agent sends IS_NOT_NULL again and again; told EQUALS '*' is any
    /// value, it sees that pass on empty strings, and drops checks of fields that are populated.
    ///
    /// @param backend  `elasticsearch` or `lucene`.
    /// @param searches The searches.
    /// @param types    The index's fields' types (Elasticsearch's own, e.g. keyword, long), by name; a field not
    ///                 in it is of a type not known.
    /// @return Them as they are searched.
    static List<SearchCheck> asSearched(final String backend,
                                        final List<SearchCheck> searches,
                                        final Map<String, String> types) {
        final List<SearchCheck> out = new ArrayList<>();
        for (final SearchCheck search : searches) {
            final Condition asked = Condition.valueOf(search.condition());
            final MisleadingSearches.NullSearch searched = MisleadingSearches.ELASTICSEARCH.equals(backend)
                    ? MisleadingSearches.elasticsearchNullAs(asked, NullSafe.map(types).get(search.field()))
                            .orElse(null)
                    : null;
            if (searched == null) {
                out.add(search);
                continue;
            }
            out.add(new SearchCheck(search.field(), searched.condition().name(), searched.value(),
                    search.expected(),
                    search.field() + " " + searched.condition().name() + " '" + searched.value() + "' ("
                    + searched.said() + "), for " + asked.name() + ": Stroom matches every document with "
                    + asked.name() + " on Elasticsearch"));
        }
        return out;
    }

    /// Searches whose answer would mislead: on Elasticsearch, Stroom finds nothing for STARTS_WITH and CONTAINS
    /// (7.13; later versions refuse them), nor for a wildcard on an ip field, nor on a field it doesn't list, and
    /// matches every document for IS_NULL and IS_NOT_NULL, without an error; on Lucene it finds nothing for
    /// STARTS_WITH and ENDS_WITH, for CONTAINS on a keyword field, nor for a range on a text field; IN takes values
    /// separated by commas.
    ///
    /// @param backend    `elasticsearch` or `lucene`.
    /// @param searches   The searches.
    /// @param ipFields   The index's ip fields (Elasticsearch).
    /// @param exact      The exact-match checks.
    /// @param luceneText The Lucene index's text fields and their analyzers.
    /// @param listed     The fields Stroom lists for an Elasticsearch index, or null (not checked).
    /// @param unindexed  The fields no search finds, with why.
    /// @param ecs        The ECS schema, or null.
    /// @throws ToolRefusal if any search would mislead, saying what to use instead.
    static void searchable(final String backend,
                           final List<SearchCheck> searches,
                           final Set<String> ipFields,
                           final List<Map<String, String>> exact,
                           final Map<String, String> luceneText,
                           final Set<String> listed,
                           final Map<String, String> unindexed,
                           final EcsSchema ecs) {
        final List<String> problems = new ArrayList<>(MisleadingSearches.problems(backend, List.of(), Set.of(),
                List.of(), Map.of(), unindexed));
        if (MisleadingSearches.ELASTICSEARCH.equals(backend) && !NullSafe.isEmptyCollection(listed)) {
            // A field Stroom doesn't list (message, as match_only_text before #5878) would otherwise find nothing on
            // every search, and the agent drop the check after three tries.
            final Set<String> names = new LinkedHashSet<>();
            searches.forEach(search -> names.add(search.field()));
            NullSafe.list(exact).forEach(check -> {
                if (NullSafe.isNonEmptyString(check.get("field"))) {
                    names.add(check.get("field"));
                }
            });
            names.stream().filter(name -> !listed.contains(name))
                    .forEach(name -> problems.add(IndexFields.unlisted(name, ecs)));
        }
        problems.addAll(MisleadingSearches.problems(backend,
                searches.stream()
                        .map(search -> new MisleadingSearches.Search(search.field(),
                                Condition.valueOf(search.condition()), search.value()))
                        .toList(),
                ipFields,
                NullSafe.list(exact).stream()
                        .map(check -> new MisleadingSearches.Exact(check.get("field"), check.get("value")))
                        .toList(),
                luceneText,
                Map.of()));
        if (!problems.isEmpty()) {
            throw new ToolRefusal(MisleadingSearches.REFUSAL + String.join("; ", problems));
        }
    }

    // --------------------------------------------------------------------------------
    // The verification dashboard.
    // --------------------------------------------------------------------------------

    /// A verification dashboard: a query on the index doc (the time field, from windowStart through the end of
    /// today, run on open); a table of the user's fields, newest first, with StreamId and EventId as hidden
    /// columns; and a text pane on the selected row's record, with stepping, and no extraction pipeline. Laid out
    /// as a dashboard made in Stroom's UI is (live): every layout node sized, and the config's own size,
    /// constraints, model version and time range set. Without them the search API still ran the dashboard, but the
    /// UI showed it empty: no query, no widgets.
    ///
    /// @param source      The index doc.
    /// @param fields      The table's columns.
    /// @param timeField   The index's time field, or null.
    /// @param windowStart Where the query's time range starts, or null for no initial query.
    /// @return The dashboard's settings.
    static DashboardConfig dashboardConfig(final DocRef source,
                                           final List<String> fields,
                                           final String timeField,
                                           final String windowStart) {
        return dashboardConfig(source, fields, timeField, windowStart, List.of());
    }

    /// As [#dashboardConfig(DocRef, List, String, String)], its query also selecting the streams verified (a StreamId
    /// term each, under OR; at most [#MAX_STREAM_TERMS], else none): an index fed by several feeds shows only those
    /// streams' events.
    ///
    /// @param source      The index doc.
    /// @param fields      The table's columns.
    /// @param timeField   The index's time field, or null.
    /// @param windowStart Where the query's time range starts, or null for no initial query.
    /// @param streamIds   The streams verified, or none.
    /// @return The dashboard's settings.
    static DashboardConfig dashboardConfig(final DocRef source,
                                           final List<String> fields,
                                           final String timeField,
                                           final String windowStart,
                                           final List<Long> streamIds) {
        final List<String> shown = new ArrayList<>(new LinkedHashSet<>(fields)).stream()
                .filter(field -> !IDS.contains(field))
                .toList();
        final List<Column> columns = new ArrayList<>();
        for (final String field : shown) {
            columns.add(field.equals(timeField)
                    ? column(field).copy().sort(newestFirst()).build()
                    : column(field));
        }
        if (timeField != null && !shown.contains(timeField)) {
            // Sorted on, though not shown.
            columns.add(column(timeField).copy().visible(false).sort(newestFirst()).build());
        }
        final Map<String, Column> ids = new LinkedHashMap<>();
        IDS.forEach(name -> ids.put(name, column(name).copy().visible(false).build()));
        columns.addAll(ids.values());
        final ExpressionOperator.Builder expression = ExpressionOperator.builder();
        final boolean initial = timeField != null && windowStart != null;
        if (initial) {
            expression.addTerm(term(timeField, Condition.BETWEEN, windowStart + ",day()+1d"));
        }
        if (!NullSafe.isEmptyCollection(streamIds) && streamIds.size() <= MAX_STREAM_TERMS) {
            expression.addOperator(byStream(streamIds));
        }
        final List<ComponentConfig> components = List.of(
                ComponentConfig.builder().type("query").id(QUERY_ID).name("Query")
                        .settings(QueryComponentSettings.builder()
                                .dataSource(source)
                                .expression(expression.build())
                                .automate(Automate.builder().open(initial).refresh(false).build())
                                .build())
                        .build(),
                ComponentConfig.builder().type("table").id(TABLE_ID).name("Table")
                        .settings(TableComponentSettings.builder()
                                .queryId(QUERY_ID)
                                .dataSourceRef(source)
                                .columns(columns)
                                .extractValues(false)
                                .maxResults(List.of(1000L))
                                .pageSize(PAGE)
                                .showDetail(false)
                                .modelVersion(MODEL_VERSION)
                                .build())
                        .build(),
                ComponentConfig.builder().type("text").id(TEXT_ID).name("Text")
                        .settings(TextComponentSettings.builder()
                                .tableId(TABLE_ID)
                                .showAsHtml(false)
                                .showStepping(true)
                                .streamIdField(new ColumnRef(ids.get("StreamId").getId(), "StreamId"))
                                .recordNoField(new ColumnRef(ids.get("EventId").getId(), "EventId"))
                                .modelVersion(TEXT_MODEL_VERSION)
                                .build())
                        .build());
        return DashboardConfig.builder()
                .components(components)
                .layout(SplitLayoutConfig.builder()
                        .preferredSize(new Size(200, 200))
                        .dimension(Dimension.Y)
                        .children(List.of(
                                pane(QUERY_ID, 200, 150),
                                SplitLayoutConfig.builder()
                                        .preferredSize(new Size(200, 700))
                                        .dimension(Dimension.X)
                                        .children(List.of(pane(TABLE_ID, 860, 700), pane(TEXT_ID, 480, 700)))
                                        .build()))
                        .build())
                .layoutConstraints(new LayoutConstraints(true, true))
                .preferredSize(new Size(0, 0))
                .designMode(false)
                .timeRange(new TimeRange("All time", Condition.BETWEEN, null, null))
                .modelVersion(MODEL_VERSION)
                .build();
    }

    /// A verification dashboard as promoted: searching the production index rather than the build's test index that
    /// stood in for it, every stream rather than those verified (each StreamId term dropped), and over the
    /// [#PROMOTED_WINDOW] rather than from the sample's earliest event (its time range term made relative, the query
    /// run on open). Its columns, layout and the rest are kept.
    ///
    /// @param config           The verification dashboard's settings.
    /// @param productionByTest Each test index doc's UUID, with the UUID of the production index doc it stood in for.
    /// @return The settings as promoted.
    static DashboardConfig promotedDashboard(final DashboardConfig config,
                                             final Map<String, String> productionByTest) {
        final List<ComponentConfig> components = new ArrayList<>();
        for (final ComponentConfig component : NullSafe.list(config.getComponents())) {
            if (component.getSettings() instanceof final QueryComponentSettings query) {
                final ExpressionOperator expression = withoutStreams(query.getExpression());
                final boolean timed = expression != null && NullSafe.list(expression.getChildren()).stream()
                        .anyMatch(item -> item instanceof final ExpressionTerm term
                                          && term.getCondition() == Condition.BETWEEN);
                components.add(component.copy().settings(query.copy()
                        .dataSource(production(query.getDataSource(), productionByTest))
                        .expression(expression)
                        .automate(Automate.builder().open(timed).refresh(false).build())
                        .build()).build());
            } else if (component.getSettings() instanceof final TableComponentSettings table) {
                components.add(component.copy().settings(table.copy()
                        .dataSourceRef(production(table.getDataSourceRef(), productionByTest))
                        .build()).build());
            } else {
                components.add(component);
            }
        }
        return config.copy().components(components).build();
    }

    // The production index doc a test index doc stood in for, or the doc itself.
    private static DocRef production(final DocRef source, final Map<String, String> productionByTest) {
        if (source == null || !productionByTest.containsKey(source.getUuid())) {
            return source;
        }
        return new DocRef(source.getType(), productionByTest.get(source.getUuid()));
    }

    // The query without its StreamId terms (nor an operator holding only those), its time range from
    // PROMOTED_WINDOW through the end of today.
    private static ExpressionOperator withoutStreams(final ExpressionOperator expression) {
        if (expression == null) {
            return null;
        }
        final List<ExpressionItem> kept = new ArrayList<>();
        for (final ExpressionItem item : NullSafe.list(expression.getChildren())) {
            if (item instanceof final ExpressionTerm term) {
                if (IDS.getFirst().equals(term.getField())) {
                    continue;
                }
                kept.add(term.getCondition() == Condition.BETWEEN
                        ? term.copy().value(PROMOTED_WINDOW + ",day()+1d").build()
                        : term);
            } else if (item instanceof final ExpressionOperator operator) {
                final ExpressionOperator inner = withoutStreams(operator);
                if (!NullSafe.list(inner.getChildren()).isEmpty()) {
                    kept.add(inner);
                }
            } else {
                kept.add(item);
            }
        }
        return expression.copy().children(kept).build();
    }

    /// @param name An index field.
    /// @return Its column, as a dashboard shows it.
    static Column column(final String name) {
        return IndexSearches.column(name);
    }

    /// The earliest time, rounded back to a 30-day boundary (days since the epoch), as the dashboard's start.
    ///
    /// @param times Times as a dashboard shows them; those that aren't times are passed over.
    /// @return The start, e.g. `2026-09-01T00:00:00.000Z`, or null if none is a time.
    static String windowStart(final Collection<String> times) {
        Instant earliest = null;
        for (final String time : times) {
            final Instant at = instant(time, true);
            if (at != null && (earliest == null || at.isBefore(earliest))) {
                earliest = at;
            }
        }
        if (earliest == null) {
            return null;
        }
        final long days = Math.floorDiv(earliest.getEpochSecond(), 86_400L);
        return WINDOW.format(Instant.ofEpochSecond((days - Math.floorMod(days, 30L)) * 86_400L));
    }

    /// Where the verification dashboard's time range starts: the streams' earliest event, rounded back to a 30-day
    /// boundary as [#windowStart(Collection)] rounds it. On an Elastic Index, by ES|QL's `MIN` of the time field
    /// where it can be used. Otherwise (Lucene, or ES|QL refused) by searches of the streams' documents before a
    /// 30-day boundary, each stopping at its first hit, narrowing down the 30 days the earliest event is in: a few
    /// searches however many documents the streams have, where a search sorted oldest first read every one of them to
    /// sort them (over 30 s for a million). Where one of those searches can't tell, the streams are searched oldest
    /// first.
    ///
    /// @param context   The call.
    /// @param dashboard The dashboard searched through, its table sorted oldest first on the time field.
    /// @param streamIds The streams.
    /// @param timeField The index's time field, or null.
    /// @param label     The index, as the user knows it.
    /// @return The start, e.g. `2026-09-01T00:00:00.000Z`, or null with no time field or no document with a time.
    String earliestWindow(final ToolCallContext context,
                          final Dashboard dashboard,
                          final List<Long> streamIds,
                          final String timeField,
                          final String label) {
        if (timeField == null) {
            return null;
        }
        final String doing = "Finding the earliest event of streams " + ToolText.repr(streamIds) + " in " + label;
        final List<String> byEsql = esqlEarliest(dashboard.source(), streamIds, timeField);
        if (byEsql != null) {
            return windowStart(byEsql);
        }
        final Probed probed = earliestPeriod(context, dashboard, streamIds, timeField, doing);
        if (probed.known()) {
            return probed.time() == null
                    ? null
                    : WINDOW.format(probed.time());
        }
        final Found sample = indexSearches.search(context, dashboard.probe(byStream(streamIds)), 1, doing);
        return windowStart(sample.rows().stream()
                .map(row -> row.get(timeField))
                .filter(Objects::nonNull)
                .toList());
    }

    // The streams' earliest time by ES|QL's MIN, as one time (none when no document has one); null where ES|QL can't
    // be used (a Lucene index, no Elasticsearch module, or the query refused).
    private List<String> esqlEarliest(final DocRef source, final List<Long> streamIds, final String timeField) {
        if (esql == null || source == null || !ElasticIndexDoc.TYPE.equals(source.getType())) {
            return null;
        }
        try {
            final ElasticEsql.Result result = esql.query(ElasticEsql.Request.builder()
                    .index(source)
                    .pipeline("| STATS earliest = MIN(`" + timeField.replace("`", "``") + "`)")
                    .filter(byStream(streamIds))
                    .limit(1)
                    .timeLimit(ESQL_TIME_LIMIT)
                    .build());
            final int column = result.columns().stream().map(ElasticEsql.Column::name).toList().indexOf("earliest");
            final List<String> times = new ArrayList<>();
            for (final List<Object> row : result.rows()) {
                final Object value = column < 0
                        ? null
                        : row.get(column);
                if (value instanceof final Number millis) {
                    times.add(Instant.ofEpochMilli(millis.longValue()).toString());
                } else if (value != null) {
                    times.add(String.valueOf(value));
                }
            }
            return times;
        } catch (final ToolTimeoutException e) {
            throw e;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Earliest event of streams {} not found by ES|QL: {}", streamIds,
                    e.getMessage()), e);
            return null;
        }
    }

    // The start of the 30-day period holding the streams' earliest time (null when no document has a time), by
    // searches each asking for one document before a boundary: one found moves the latest period known to hold a
    // document back to its own, none found moves the earliest period that might hold one forward, each step back
    // twice as far as the last, then halving. Not known when a search can't tell, or the times go back further than
    // OLDEST_PERIOD.
    private Probed earliestPeriod(final ToolCallContext context,
                                  final Dashboard dashboard,
                                  final List<Long> streamIds,
                                  final String timeField,
                                  final String doing) {
        final Probed first = anyBefore(context, dashboard, streamIds, timeField, FAR_FUTURE, doing);
        if (!first.known() || first.time() == null) {
            return first;
        }
        int searched = 1;
        // A document is known in a period at or before latest; none before the start of earliest.
        long latest = period(first.time());
        long earliest;
        long step = 1;
        while (true) {
            final long boundary = Math.max(latest + 1 - step, OLDEST_PERIOD);
            final Probed before = anyBefore(context, dashboard, streamIds, timeField, periodStart(boundary), doing);
            searched++;
            if (!before.known() || searched > MOST_PERIOD_SEARCHES) {
                return Probed.UNKNOWN;
            }
            if (before.time() == null) {
                earliest = boundary;
                break;
            }
            if (boundary == OLDEST_PERIOD || period(before.time()) >= boundary) {
                return Probed.UNKNOWN;
            }
            latest = period(before.time());
            step *= 2;
        }
        while (earliest < latest) {
            final long middle = earliest + (latest - earliest + 1) / 2;
            final Probed before = anyBefore(context, dashboard, streamIds, timeField, periodStart(middle), doing);
            searched++;
            if (!before.known() || searched > MOST_PERIOD_SEARCHES) {
                return Probed.UNKNOWN;
            }
            if (before.time() == null) {
                earliest = middle;
            } else if (period(before.time()) >= middle) {
                return Probed.UNKNOWN;
            } else {
                latest = period(before.time());
            }
        }
        return new Probed(true, periodStart(earliest));
    }

    // One document of the streams with a time before the one given, read unsorted, so the search stops at it: its
    // time; none, when Stroom finished finding none; not known otherwise.
    private Probed anyBefore(final ToolCallContext context,
                             final Dashboard dashboard,
                             final List<Long> streamIds,
                             final String timeField,
                             final Instant before,
                             final String doing) {
        final Probe probe = dashboard.unsorted()
                .probe(scoped(byStream(streamIds), term(timeField, Condition.LESS_THAN, WINDOW.format(before))))
                .withColumns(List.of(column(timeField)), 1);
        final Found found = indexSearches.search(context, probe, 1, doing);
        for (final Map<String, String> row : found.rows()) {
            final Instant at = instant(row.get(timeField), true);
            if (at != null && at.isBefore(before)) {
                return new Probed(true, at);
            }
        }
        return found.rows().isEmpty() && found.complete() && failing(found.errors()).isEmpty()
                ? Probed.NONE
                : Probed.UNKNOWN;
    }

    // The 30-day period an instant is in, counted from the epoch.
    private static long period(final Instant at) {
        return Math.floorDiv(Math.floorDiv(at.getEpochSecond(), 86_400L), 30L);
    }

    private static Instant periodStart(final long period) {
        return Instant.ofEpochSecond(period * 30L * 86_400L);
    }

    // --------------------------------------------------------------------------------
    // The test searches.
    // --------------------------------------------------------------------------------

    /// Runs the test searches through the verification dashboard, the way people will search: all documents for
    /// the indexed stream ids (count must match), an exact match per key field, a time range, and any other
    /// searches. Every check is of the sample's streams, and unsorted. The index may hold millions of other
    /// documents: a check of the whole index answered for them (a time range counted everyone's documents in it,
    /// an exact match passed on any stream's), and the dashboard's table, sorted newest first, made Stroom read
    /// every match to sort it. The user's dashboard stays sorted. With the indexing pipeline, each check's first
    /// hit is traced back to its record.
    ///
    /// @param context      The call, told what each search is as it runs.
    /// @param dashboard    The verification dashboard (saved or not).
    /// @param streamIds    The Events streams indexed.
    /// @param expected     The Events records in them.
    /// @param exact        Exact-match checks, each `{field, value}`.
    /// @param timeRange    `{field, from, to, expected}`, or null.
    /// @param retries      Retries while the index catches up.
    /// @param searches     Any other searches.
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @return `passed`, `checks`, and `unfinished` and `next` when the call's time ran out.
    /// @throws ToolTimeoutException if the call is cancelled.
    Map<String, Object> runTestSearches(final ToolCallContext context,
                                        final Dashboard dashboard,
                                        final List<Long> streamIds,
                                        final long expected,
                                        final List<Map<String, String>> exact,
                                        final Map<String, Object> timeRange,
                                        final int retries,
                                        final List<SearchCheck> searches,
                                        final String pipelineUuid) {
        return runTestSearches(context, dashboard, streamIds, expected, exact, timeRange, retries, searches,
                pipelineUuid, null, null);
    }

    /// As the other, with the documents expected known.
    ///
    /// @param context      The call.
    /// @param dashboard    The verification dashboard (saved or not).
    /// @param streamIds    The Events streams indexed.
    /// @param expected     The documents expected.
    /// @param exact        Exact-match checks, each `{field, value, expected?}`.
    /// @param timeRange    `{field, from, to, expected}`, or null.
    /// @param retries      Retries while the index catches up.
    /// @param searches     Any other searches.
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @param events       The Events read for the counts, or null when there is no plan to read them by.
    /// @return As the other gives.
    /// @throws ToolTimeoutException if the call is cancelled.
    Map<String, Object> runTestSearches(final ToolCallContext context,
                                        final Dashboard dashboard,
                                        final List<Long> streamIds,
                                        final long expected,
                                        final List<Map<String, String>> exact,
                                        final Map<String, Object> timeRange,
                                        final int retries,
                                        final List<SearchCheck> searches,
                                        final String pipelineUuid,
                                        final EventsExpectations.Sample events) {
        return runTestSearches(context, dashboard, streamIds, expected, exact, timeRange, retries, searches,
                pipelineUuid, events, null);
    }

    /// As [#runTestSearches(ToolCallContext, Dashboard, List, long, List, Map, int, List, String)], with each exact
    /// match and search counted from the Events as well ([EventsExpectations]): it passes only when the index finds as
    /// many documents as the Events hold, whatever count was asserted (an agent's asserted counts can be wrong, or
    /// taken from the index itself). A check of a field the Events can't give the count of is `independent: false`, and
    /// doesn't count towards `passed`.
    ///
    /// @param context      The call.
    /// @param dashboard    The verification dashboard (saved or not).
    /// @param streamIds    The Events streams indexed.
    /// @param expected     The Events records in them.
    /// @param exact        Exact-match checks, each `{field, value, expected?}`.
    /// @param timeRange    `{field, from, to, expected}`, or null.
    /// @param retries      Retries while the index catches up.
    /// @param searches     Any other searches.
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @param events       The Events read for the counts, or null when there is no plan to read them by.
    /// @param unproven     Why the documents expected can't be counted (drop_when over events too many to read), or
    ///                     null when `expected` is known: the documents are then counted, the check not counting
    ///                     towards passing.
    /// @return As the other gives.
    /// @throws ToolTimeoutException if the call is cancelled.
    Map<String, Object> runTestSearches(final ToolCallContext context,
                                        final Dashboard dashboard,
                                        final List<Long> streamIds,
                                        final long expected,
                                        final List<Map<String, String>> exact,
                                        final Map<String, Object> timeRange,
                                        final int retries,
                                        final List<SearchCheck> searches,
                                        final String pipelineUuid,
                                        final EventsExpectations.Sample events,
                                        final String unproven) {
        return runTestSearches(context, dashboard, streamIds, expected, exact, timeRange, retries, searches,
                pipelineUuid, events, unproven, List.of());
    }

    /// As the other, with the streams counted over their first events only: a stream longer than the events read
    /// under drop_when, whose documents with an EventId of at most the events read must be those drop_when keeps
    /// ([EventsExpectations.ExpectedDocuments#partial()]), and none past its last event. `expected` is then the
    /// documents of the other streams.
    ///
    /// @param context      The call.
    /// @param dashboard    The verification dashboard (saved or not).
    /// @param streamIds    The Events streams indexed.
    /// @param expected     The documents expected of the streams counted whole.
    /// @param exact        Exact-match checks, each `{field, value, expected?}`.
    /// @param timeRange    `{field, from, to, expected}`, or null.
    /// @param retries      Retries while the index catches up.
    /// @param searches     Any other searches.
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @param events       The Events read for the counts, or null when there is no plan to read them by.
    /// @param unproven     Why the documents expected can't be counted, or null when they can.
    /// @param partial      The streams counted over their first events only.
    /// @return As the other gives.
    /// @throws ToolTimeoutException if the call is cancelled.
    Map<String, Object> runTestSearches(final ToolCallContext context,
                                        final Dashboard dashboard,
                                        final List<Long> streamIds,
                                        final long expected,
                                        final List<Map<String, String>> exact,
                                        final Map<String, Object> timeRange,
                                        final int retries,
                                        final List<SearchCheck> searches,
                                        final String pipelineUuid,
                                        final EventsExpectations.Sample events,
                                        final String unproven,
                                        final List<EventsExpectations.ReadPart> partial) {
        return runTestSearches(context, dashboard, streamIds, expected, exact, timeRange, retries, searches,
                pipelineUuid, events, unproven, partial, null);
    }

    /// As the other, with each stream's documents already counted whole, as one search grouped by stream counted them
    /// for the by-type table ([TypePresence#byStream]): the documents check's first count takes them rather than
    /// searching each long stream again. A count that falls short is made again by Stroom while the index catches up.
    ///
    /// @param context      The call.
    /// @param dashboard    The verification dashboard (saved or not).
    /// @param streamIds    The Events streams indexed.
    /// @param expected     The documents expected of the streams counted whole.
    /// @param exact        Exact-match checks, each `{field, value, expected?}`.
    /// @param timeRange    `{field, from, to, expected}`, or null.
    /// @param retries      Retries while the index catches up.
    /// @param searches     Any other searches.
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @param events       The Events read for the counts, or null when there is no plan to read them by.
    /// @param unproven     Why the documents expected can't be counted, or null when they can.
    /// @param partial      The streams counted over their first events only.
    /// @param wholeCounts  Each stream's documents, counted by a search Stroom finished (a stream with none left
    ///                     out), or null to count them here.
    /// @return As the other gives.
    /// @throws ToolTimeoutException if the call is cancelled.
    Map<String, Object> runTestSearches(final ToolCallContext context,
                                        final Dashboard dashboard,
                                        final List<Long> streamIds,
                                        final long expected,
                                        final List<Map<String, String>> exact,
                                        final Map<String, Object> timeRange,
                                        final int retries,
                                        final List<SearchCheck> searches,
                                        final String pipelineUuid,
                                        final EventsExpectations.Sample events,
                                        final String unproven,
                                        final List<EventsExpectations.ReadPart> partial,
                                        final Map<Long, Long> wholeCounts) {
        final EventsExpectations.Sample counted = events != null && events.any()
                ? events
                : null;
        final CallProgress progress = CallProgress.of(context);
        final String label = NullSafe.nonBlankStringElse(dashboard.source().getName(), dashboard.name());
        final Dashboard unsorted = dashboard.unsorted();
        final ExpressionOperator byStream = byStream(streamIds);
        // Checks that passed earlier in the session, of these streams in this index as the same code wrote them,
        // aren't run again: otherwise, on a long stream, a call that outlasts the user's token leaves the next one
        // to start from the start. The documents are counted again, as the index may have been dropped or emptied
        // since, unless the call before ran out of time after they passed: then the next call carries on from them,
        // rather than spending its time on the same counts again.
        final Map<String, Map<String, Object>> passed = passedChecks(context, dashboard.source().getUuid(),
                streamIds, expected, pipelineUuid);
        final Map<String, Object> carried = carried(context, dashboard.source().getUuid(), streamIds, expected,
                pipelineUuid);
        final List<String> unfinished = new ArrayList<>();
        final List<Map.Entry<String, Supplier<Map<String, Object>>>> planned = new ArrayList<>();
        planned.add(Map.entry(DOCUMENTS, () -> unproven == null
                ? documents(context, unsorted, streamIds, expected, retries, label, progress,
                NullSafe.list(partial), wholeCounts)
                : documentsUnproven(context, unsorted, streamIds, unproven, label)));
        for (final Map<String, String> item : exact) {
            planned.add(Map.entry("exact " + item.get("field") + "=" + item.get("value"),
                    () -> exactMatch(context, unsorted, byStream, item, label, counted)));
        }
        if (timeRange != null) {
            planned.add(Map.entry("time " + ToolJson.dumpsSortedKeys(timeRange),
                    () -> inTimeRange(context, unsorted, byStream, timeRange, label, counted)));
        }
        for (final SearchCheck search : searches) {
            planned.add(Map.entry("search " + search.field() + " " + search.condition() + " " + search.value() + " "
                                  + (search.expected() == null
                    ? "None"
                    : search.expected()), () -> other(context, unsorted, byStream, search, label, counted)));
        }
        final List<Map<String, Object>> checks = new ArrayList<>();
        for (final Map.Entry<String, Supplier<Map<String, Object>>> check : planned) {
            final String key = check.getKey();
            if (passed.containsKey(key)) {
                final Map<String, Object> earlier = new LinkedHashMap<>(passed.get(key));
                earlier.put("checked", "earlier in this session");
                checks.add(earlier);
            } else if (DOCUMENTS.equals(key) && carried.get(DOCUMENTS) instanceof final Map<?, ?> kept) {
                // Counted in the last call, and traced there unless it still holds the rows to trace.
                final Map<String, Object> earlier = new LinkedHashMap<>();
                kept.forEach((name, value) -> earlier.put(String.valueOf(name), value));
                earlier.put("checked", "counted in this verification's last call, which ran out of time");
                checks.add(earlier);
            } else if (PipelineStepping.timeIsUp()) {
                unfinished.add(key);
            } else {
                final Map<String, Object> made = new LinkedHashMap<>(check.getValue().get());
                made.put("_key", key);
                checks.add(made);
                if (DOCUMENTS.equals(key) && Boolean.TRUE.equals(made.get("pass"))) {
                    // Counted, not yet traced: kept with its rows, so a call that runs out of time tracing it leaves
                    // the next only the trace.
                    carried.put(DOCUMENTS, new LinkedHashMap<>(made));
                }
            }
        }
        if (NullSafe.isNonBlankString(pipelineUuid)) {
            unfinished.addAll(traceChecks(context, pipelineUuid,
                    checks.stream().filter(check -> check.containsKey("_key")).toList(),
                    PipelineStepping::timeIsUp));
        }
        for (final Map<String, Object> check : checks) {
            check.remove("_rows");
            check.remove("_spec");
            final Object key = check.remove("_key");
            if (DOCUMENTS.equals(key)) {
                carryDocuments(carried, check, unfinished);
            } else if (key != null && Boolean.TRUE.equals(check.get("pass"))) {
                passed.put(String.valueOf(key), new LinkedHashMap<>(check));
            }
        }
        if (unfinished.isEmpty()) {
            // Never kept past a call that finished: the index may be dropped or emptied before the next.
            carried.remove(DOCUMENTS);
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        // A check the Events can't give the count of doesn't count either way (an expectation the index answered for
        // itself is no verification).
        result.put("passed", checks.stream()
                                     .filter(check -> !Boolean.FALSE.equals(check.get(INDEPENDENT)))
                                     .allMatch(check -> Boolean.TRUE.equals(check.get("pass")))
                             && unfinished.isEmpty());
        result.put("checks", checks);
        if (!unfinished.isEmpty()) {
            result.put("unfinished", unfinished);
            result.put("next", "Stopped before this session's time limit for a call ("
                               + PipelineStepping.timeLimit(context).map(limit -> limit.toSeconds() + " s")
                                       .orElse("none") + ") ran out, with " + unfinished.size() + " check(s) "
                               + "still to run: call verify_index again with the same arguments. The checks that "
                               + "passed, and the documents once counted, are kept, so only the rest run; each "
                               + "call has its own "
                               + "time, so there is nothing for the user to do.");
        }
        return result;
    }

    // The documents check, made in this call, kept for the next should this one run out of time: passed and traced,
    // whole; left untraced as time ran out, as counted (with its rows to trace); failed, not at all.
    private static void carryDocuments(final Map<String, Object> carried,
                                       final Map<String, Object> check,
                                       final List<String> unfinished) {
        if (Boolean.TRUE.equals(check.get("pass"))) {
            carried.put(DOCUMENTS, new LinkedHashMap<>(check));
        } else if (!unfinished.contains(DOCUMENTS)) {
            carried.remove(DOCUMENTS);
        }
    }

    /// The checks that passed earlier in this session (never another session's, nor another user's), of these
    /// streams in this index as the indexing pipeline's current XSLT wrote them: a store the run adds its own passes
    /// to; one kept nowhere when there is no pipeline, and so no code, to go by.
    ///
    /// @param context      The call, whose session the store is kept for.
    /// @param indexUuid    The index doc.
    /// @param streamIds    The streams verified.
    /// @param expected     The documents expected.
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @return The checks that passed, by check key.
    Map<String, Map<String, Object>> passedChecks(final ToolCallContext context,
                                                  final String indexUuid,
                                                  final List<Long> streamIds,
                                                  final long expected,
                                                  final String pipelineUuid) {
        return verificationKey(context, indexUuid, streamIds, expected, pipelineUuid)
                .map(memory::passedChecks)
                .orElseGet(HashMap::new);
    }

    /// What a call of this verification that ran out of time finished (of these streams in this index as the
    /// indexing pipeline's current XSLT wrote them, in this session), for the next call to carry on from: the
    /// documents check once it passed, and the documents counted by stream and event type. Never a count Stroom
    /// hadn't finished. Kept only until a call of the verification finishes ([#finished]); nowhere without a
    /// pipeline.
    ///
    /// @param context      The call, whose session the store is kept for.
    /// @param indexUuid    The index doc.
    /// @param streamIds    The streams verified.
    /// @param expected     The documents expected.
    /// @param pipelineUuid The indexing pipeline, or null.
    /// @return What it finished, by part: a store the call adds to.
    Map<String, Object> carried(final ToolCallContext context,
                                final String indexUuid,
                                final List<Long> streamIds,
                                final long expected,
                                final String pipelineUuid) {
        return verificationKey(context, indexUuid, streamIds, expected, pipelineUuid)
                .map(memory::carried)
                .orElseGet(HashMap::new);
    }

    /// Forgets what this verification carried between calls ([#carried]), as a call of it has finished: calling it
    /// again counts the documents again.
    ///
    /// @param context      The call.
    /// @param indexUuid    The index doc.
    /// @param streamIds    The streams verified.
    /// @param expected     The documents expected.
    /// @param pipelineUuid The indexing pipeline, or null.
    void finished(final ToolCallContext context,
                  final String indexUuid,
                  final List<Long> streamIds,
                  final long expected,
                  final String pipelineUuid) {
        verificationKey(context, indexUuid, streamIds, expected, pipelineUuid).ifPresent(memory::forgetCarried);
    }

    // The session, the index, the streams, the documents expected, the pipeline and its indexing XSLT's digest; none
    // without a pipeline, as there is no code to go by.
    private Optional<String> verificationKey(final ToolCallContext context,
                                             final String indexUuid,
                                             final List<Long> streamIds,
                                             final long expected,
                                             final String pipelineUuid) {
        if (NullSafe.isBlankString(pipelineUuid)) {
            return Optional.empty();
        }
        try {
            final String code = agreements.indexingXsltDigest(pipelineUuid);
            final String session = context.session().kind() + " " + context.session().id();
            return Optional.of(session + "\n" + indexUuid + "\n" + new TreeSet<>(streamIds) + "\n" + expected
                               + "\n" + pipelineUuid + "\n" + code);
        } catch (final RuntimeException e) {
            // Kept for convenience: without it, every check runs.
            LOGGER.debug(() -> LogUtil.message("Passed checks not kept: {}", e.getMessage()));
            return Optional.empty();
        }
    }

    /// @param check A check, as a verification gives it.
    /// @return True if it passed and counts as one that could fail on its own: its count from the Events, and
    ///         neither the documents of the streams nor a time range (which pass on any index holding the documents).
    static boolean independentPass(final Map<?, ?> check) {
        final String name = String.valueOf(check.get("check"));
        return Boolean.TRUE.equals(check.get("pass")) && !Boolean.FALSE.equals(check.get(INDEPENDENT))
               && !name.startsWith("documents ") && !name.contains(BETWEEN);
    }

    private Map<String, Object> documents(final ToolCallContext context,
                                          final Dashboard dashboard,
                                          final List<Long> streamIds,
                                          final long expected,
                                          final int retries,
                                          final String label,
                                          final CallProgress progress,
                                          final List<EventsExpectations.ReadPart> partial,
                                          final Map<Long, Long> wholeCounts) {
        final Map<Long, Long> sizes = streamEvents(streamIds);
        Map<String, Object> complete = Map.of();
        Object last = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            // The counts made beforehand are the first count only: one that falls short is made again.
            complete = completeness(context, dashboard, streamIds, sizes, expected, label, partial, attempt == 0
                    ? wholeCounts
                    : null);
            // Waited for only while the index catches up: not when Stroom couldn't finish counting (waiting doesn't
            // make it count faster), nor once two counts in a row found the same.
            final boolean unproven = complete.containsKey("unproven")
                                     || NullSafe.list((List<?>) complete.get("parts")).stream()
                                             .anyMatch(part -> ((Map<?, ?>) part).containsKey("unproven"));
            if (Boolean.TRUE.equals(complete.get("pass")) || attempt == retries || unproven
                || Objects.equals(complete.get("progress"), last) || PipelineStepping.timeIsUp()) {
                break;
            }
            last = complete.get("progress");
            progress.say("Waiting for " + label + " to catch up: " + complete.get("progress") + " (try "
                         + (attempt + 1) + " of " + (retries + 1) + ")");
            sleeper.sleep(CATCH_UP);
        }
        final Found found = search(context, dashboard, byStream(streamIds), PAGE,
                "Reading the documents of streams " + ToolText.repr(streamIds) + " in " + label);
        final Map<String, Object> out = new LinkedHashMap<>(complete);
        out.remove("progress");
        final List<Object> errors = new ArrayList<>(NullSafe.list((List<?>) complete.get("errors")));
        errors.addAll(found.errors());
        putErrors(out, errors);
        out.put("sample", found.rows().subList(0, Math.min(3, found.rows().size())));
        out.put("_rows", found.rows());
        out.put("_spec", Map.of());
        return out;
    }

    // The streams' documents counted with none expected, as the Events can't say how many there should be: said, and
    // not counted towards passing.
    private Map<String, Object> documentsUnproven(final ToolCallContext context,
                                                  final Dashboard dashboard,
                                                  final List<Long> streamIds,
                                                  final String unproven,
                                                  final String label) {
        final Counted counted = count(context, dashboard, of(streamIds),
                "Counting the documents of streams " + ToolText.repr(streamIds) + " in " + label);
        final Found found = search(context, dashboard, byStream(streamIds), PAGE,
                "Reading the documents of streams " + ToolText.repr(streamIds) + " in " + label);
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("check", DOCUMENTS_CHECK + " " + ToolText.repr(streamIds));
        out.put("returned", counted.count());
        out.put("pass", false);
        out.put(INDEPENDENT, false);
        out.put("unproven", unproven);
        final List<Object> errors = new ArrayList<>(counted.errors());
        errors.addAll(found.errors());
        putErrors(out, errors);
        out.put("sample", found.rows().subList(0, Math.min(3, found.rows().size())));
        out.put("_rows", found.rows());
        out.put("_spec", Map.of());
        return out;
    }

    private Map<String, Object> exactMatch(final ToolCallContext context,
                                           final Dashboard dashboard,
                                           final ExpressionOperator byStream,
                                           final Map<String, String> item,
                                           final String label,
                                           final EventsExpectations.Sample events) {
        final String field = item.get("field");
        final String value = NullSafe.string(item.get("value"));
        final EventsExpectations.Expectation expectation = events == null
                ? null
                : events.expect(field, "EQUALS", value);
        if (expectation != null && expectation.count() != null) {
            return countedCheck(context, dashboard, events, expectation, field, "EQUALS", value,
                    asserted(item.get("expected")), true, label);
        }
        final Found res = search(context, dashboard, scoped(byStream, term(field, Condition.EQUALS, value)), PAGE,
                "Searching " + label + ": " + field + " = " + value);
        // A value as a dashboard shows a field of several values ("retry, timeout"): the index holds each value on its
        // own, so EQUALS finds nothing.
        final boolean several = res.rows().isEmpty() && java.util.Arrays.stream(value.split(",", -1))
                .filter(part -> !part.strip().isEmpty())
                .count() > 1;
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", field + " = " + value);
        check.put("returned", res.rows().size());
        check.put("pass", !res.rows().isEmpty());
        putErrors(check, res.errors());
        check.put("sample", res.rows().subList(0, Math.min(2, res.rows().size())));
        if (several) {
            check.put("why", "if " + field + " holds several values (a dashboard shows them separated by commas), "
                             + "the index holds each on its own: search one of them, e.g. '"
                             + ToolText.strip(value.split(",", -1)[0], " []") + "'");
        }
        notIndependent(check, expectation);
        check.put("_rows", res.rows());
        check.put("_spec", spec(field, "EQUALS", value));
        return check;
    }

    // A check whose count the Events give: the index's count of the same events must be it. An asserted count that
    // disagrees is the assertion's error, not the index's.
    private Map<String, Object> countedCheck(final ToolCallContext context,
                                             final Dashboard dashboard,
                                             final EventsExpectations.Sample events,
                                             final EventsExpectations.Expectation expectation,
                                             final String field,
                                             final String condition,
                                             final String value,
                                             final Long asserted,
                                             final boolean needsAny,
                                             final String label) {
        final ExpressionOperator expression = scoped(events.scope(), term(field, Condition.valueOf(condition),
                value));
        final String doing = ("Searching " + label + ": " + field + " " + condition + " " + value).stripTrailing();
        final Found res = search(context, dashboard, expression, PAGE, doing);
        long n = res.rows().size();
        boolean countedAll = true;
        final List<Object> errors = new ArrayList<>(res.errors());
        if (n >= PAGE) {
            // A page is full: the number is counted, not the rows of the first page.
            final Counted counted = count(context, dashboard, expression, doing);
            countedAll = counted.complete();
            errors.addAll(counted.errors());
            n = counted.count() == null
                    ? n
                    : counted.count();
        }
        final long wanted = expectation.count();
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", ("EQUALS".equals(condition) && needsAny
                ? field + " = " + value
                : field + " " + condition + " " + value).stripTrailing());
        check.put("expected", wanted);
        check.put("expected_from", "the Events: " + expectation.source() + ", in " + events.said());
        check.put("returned", n);
        check.put("pass", countedAll && n == wanted && failing(errors).isEmpty() && (!needsAny || wanted > 0));
        putErrors(check, errors);
        check.put("sample", res.rows().subList(0, Math.min(2, res.rows().size())));
        if (asserted != null && asserted != wanted) {
            check.put("assertion", "the expected " + asserted + " given was wrong: the Events hold " + wanted
                                   + ". The index is checked against the Events, not the count given: don't "
                                   + "give counts, the tool counts them");
        }
        if (needsAny && wanted == 0) {
            final String held = events.held(field);
            check.put("why", "'" + value + "' is in none of the Events read (" + expectation.source() + "): an "
                             + "exact check needs a value they hold, from stepped documents" + (held == null
                    ? ""
                    : "; " + held));
        } else if (countedAll && n != wanted) {
            check.put("why", "the index finds " + n + " of the events read, but the Events hold " + wanted + " with "
                             + "this " + field + ": the index doesn't hold what the Events do (not reindexed since "
                             + "a change, or written otherwise than the plan says)");
        }
        if (!countedAll) {
            check.put("unproven", cutOff(n));
        }
        check.put("_rows", res.rows());
        check.put("_spec", spec(field, condition, value));
        return check;
    }

    // A check the Events give no count for: said, and not counted towards passing.
    private static void notIndependent(final Map<String, Object> check,
                                       final EventsExpectations.Expectation expectation) {
        if (expectation == null) {
            return;
        }
        check.put(INDEPENDENT, false);
        check.put("not_independent", expectation.why() + ": its count can't be checked against the Events, so it "
                                     + "doesn't count towards passing");
    }

    // A count given with a check, or null for none (or one that isn't a whole number).
    private static Long asserted(final Object value) {
        if (value instanceof final Number number) {
            return number.longValue();
        }
        final String text = value == null
                ? ""
                : String.valueOf(value).strip();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    // A time range: the documents the Events read hold in it, over the same events, the count given otherwise only
    // compared, as one the Events can't give (or a range holding none of them) proves nothing.
    private Map<String, Object> inTimeRange(final ToolCallContext context,
                                            final Dashboard dashboard,
                                            final ExpressionOperator byStream,
                                            final Map<String, Object> timeRange,
                                            final String label,
                                            final EventsExpectations.Sample events) {
        final String field = String.valueOf(timeRange.get("field"));
        final String from = String.valueOf(timeRange.get("from"));
        final String to = String.valueOf(timeRange.get("to"));
        final EventsExpectations.Expectation expectation = events == null
                ? null
                : events.inTime(field, from, to);
        final boolean fromEvents = expectation != null && expectation.count() != null;
        final ExpressionOperator between = scoped(fromEvents
                ? events.scope()
                : byStream, term(field, Condition.BETWEEN, from + "," + to));
        final String doing = "Searching " + label + ": " + field + BETWEEN + from + " and " + to;
        final Counted counted = count(context, dashboard, between, doing);
        final long n = counted.count() != null
                ? counted.count()
                : search(context, dashboard, between, PAGE, doing).rows().size();
        final Long asserted = asserted(timeRange.get("expected"));
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", field + BETWEEN + from + " and " + to);
        if (fromEvents) {
            final long wanted = expectation.count();
            check.put("expected", wanted);
            check.put("expected_from", "the Events: " + expectation.source() + ", in " + events.said());
            check.put("returned", n);
            check.put("pass", counted.complete() && n == wanted && failing(counted.errors()).isEmpty());
            if (asserted != null && asserted != wanted) {
                check.put("assertion", "the expected " + asserted + " given was wrong: the Events hold " + wanted
                                       + ". Leave expected out: the tool counts it");
            }
            if (counted.complete() && n != wanted) {
                check.put("why", "the index finds " + n + " of the events read in this range, but the Events hold "
                                 + wanted + ": the index's times aren't the Events' (a time zone, or the time "
                                 + "field read from another path)");
            }
            if (wanted == 0) {
                check.put(INDEPENDENT, false);
                check.put("not_independent", "the range holds none of the events read, so it proves nothing: "
                                             + "give one that holds some of them");
            }
        } else {
            check.put("expected", asserted);
            check.put("returned", n);
            check.put("pass", counted.complete() && (asserted == null || asserted == n));
            check.put(INDEPENDENT, false);
            check.put("not_independent", (expectation == null
                    ? "no events were read to count it from"
                    : expectation.why()) + ": its count can't be checked against the Events, so it doesn't count "
                                         + "towards passing");
        }
        putErrors(check, counted.errors());
        if (!counted.complete()) {
            check.put("unproven", cutOff(n));
        }
        return check;
    }

    private Map<String, Object> other(final ToolCallContext context,
                                      final Dashboard dashboard,
                                      final ExpressionOperator byStream,
                                      final SearchCheck search,
                                      final String label,
                                      final EventsExpectations.Sample events) {
        final EventsExpectations.Expectation expectation = events == null
                ? null
                : events.expect(search.field(), search.condition(), search.value());
        if (expectation != null && expectation.count() != null) {
            final Map<String, Object> check = countedCheck(context, dashboard, events, expectation, search.field(),
                    search.condition(), search.value(), search.expected(), false, label);
            if (search.searchedAs() != null) {
                check.put("searched_as", search.searchedAs());
            }
            return check;
        }
        final ExpressionOperator expression = scoped(byStream, term(search.field(),
                Condition.valueOf(search.condition()), search.value()));
        final String doing = ("Searching " + label + ": " + search.field() + " " + search.condition() + " "
                              + search.value()).stripTrailing();
        final Found res = search(context, dashboard, expression, PAGE, doing);
        long n = res.rows().size();
        boolean countedAll = true;
        if (search.expected() != null && n >= PAGE) {
            // A page is full: the number is counted, not the rows of the first page.
            final Counted counted = count(context, dashboard, expression, doing);
            countedAll = counted.complete();
            n = counted.count() == null
                    ? n
                    : counted.count();
        }
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", (search.field() + " " + search.condition() + " " + search.value()).stripTrailing());
        check.put("expected", search.expected());
        check.put("returned", n);
        check.put("pass", (search.expected() == null
                ? n >= 1
                : n == search.expected()) && countedAll && failing(res.errors()).isEmpty());
        putErrors(check, res.errors());
        check.put("sample", res.rows().subList(0, Math.min(2, res.rows().size())));
        if (!countedAll) {
            check.put("unproven", cutOff(n));
        }
        if (search.searchedAs() != null) {
            check.put("searched_as", search.searchedAs());
        }
        notIndependent(check, expectation);
        check.put("_rows", res.rows());
        check.put("_spec", spec(search.field(), search.condition(), search.value()));
        return check;
    }

    /// Whether every document of the streams is in the index. A stream of more than [#FULL_COUNT] events is counted
    /// whole on its own: by Elasticsearch with ES|QL (one query for them all) where it can be used, else through
    /// Stroom, unproven where Stroom can't finish in time (counted by its ends, an index missing all but them passed).
    /// The others are counted together.
    ///
    /// @param context   The call.
    /// @param dashboard The verification dashboard.
    /// @param streamIds The streams.
    /// @param sizes     Each stream's events, or null for one whose count isn't known.
    /// @param expected  The documents expected in all.
    /// @param label     The index, as the user knows it.
    /// @return The check: `check`, `expected`, `returned` or `parts`, `pass`, `errors`, `progress`, `unproven`.
    Map<String, Object> completeness(final ToolCallContext context,
                                     final Dashboard dashboard,
                                     final List<Long> streamIds,
                                     final Map<Long, Long> sizes,
                                     final long expected,
                                     final String label) {
        return completeness(context, dashboard, streamIds, sizes, expected, label, List.of());
    }

    /// As the other, with the streams counted over their first events only (drop_when over a stream longer than
    /// the events read): each one's documents with an EventId of at most the events read must be those drop_when
    /// keeps of them, and none past its last event where its size is known. `expected` is the documents of the
    /// other streams.
    ///
    /// @param context   The call.
    /// @param dashboard The verification dashboard.
    /// @param streamIds The streams.
    /// @param sizes     Each stream's events, or null for one whose count isn't known.
    /// @param expected  The documents expected of the streams not in `partial`.
    /// @param label     The index, as the user knows it.
    /// @param partial   The streams counted over their first events only.
    /// @return As the other gives.
    Map<String, Object> completeness(final ToolCallContext context,
                                     final Dashboard dashboard,
                                     final List<Long> streamIds,
                                     final Map<Long, Long> sizes,
                                     final long expected,
                                     final String label,
                                     final List<EventsExpectations.ReadPart> partial) {
        return completeness(context, dashboard, streamIds, sizes, expected, label, partial, null);
    }

    /// As the other, with each stream's documents already counted whole by one search grouped by stream
    /// ([TypePresence#byStream]): those counts are taken for the streams counted whole (a stream missing from them
    /// has none), rather than a search of each long stream, about 3 s for each 100,000 documents on Lucene.
    ///
    /// @param context     The call.
    /// @param dashboard   The verification dashboard.
    /// @param streamIds   The streams.
    /// @param sizes       Each stream's events, or null for one whose count isn't known.
    /// @param expected    The documents expected of the streams not in `partial`.
    /// @param label       The index, as the user knows it.
    /// @param partial     The streams counted over their first events only.
    /// @param wholeCounts Each stream's documents, counted by a search Stroom finished, or null to count them here.
    /// @return As the other gives.
    Map<String, Object> completeness(final ToolCallContext context,
                                     final Dashboard dashboard,
                                     final List<Long> streamIds,
                                     final Map<Long, Long> sizes,
                                     final long expected,
                                     final String label,
                                     final List<EventsExpectations.ReadPart> partial,
                                     final Map<Long, Long> wholeCounts) {
        final Set<Long> readOnly = new LinkedHashSet<>();
        partial.forEach(part -> readOnly.add(part.streamId()));
        final Map<Long, Long> large = new LinkedHashMap<>();
        sizes.forEach((stream, n) -> {
            if (n != null && n > FULL_COUNT && !readOnly.contains(stream)) {
                large.put(stream, n);
            }
        });
        final List<Long> rest = streamIds.stream()
                .filter(stream -> !large.containsKey(stream) && !readOnly.contains(stream))
                .toList();
        final List<Map<String, Object>> parts = new ArrayList<>();
        final List<Object> errors = new ArrayList<>();
        if (!rest.isEmpty()) {
            final long want = expected - large.values().stream().mapToLong(Long::longValue).sum();
            parts.add(wholeCounts == null
                    ? countedPart(context, dashboard, rest, List.of(), null, want, errors,
                    "Counting the documents of streams " + ToolText.repr(rest) + " in " + label)
                    : groupedPart(rest, null, want, wholeCounts));
        }
        // A long stream counted whole, on its own: counted by its ends, an index missing all between them passed.
        final Map<Long, Long> byElasticsearch = large.isEmpty() || wholeCounts != null
                ? null
                : esqlCounts(dashboard, large.keySet());
        large.forEach((stream, n) -> {
            if (wholeCounts != null) {
                parts.add(groupedPart(List.of(stream), EVERY_EVENT, n, wholeCounts));
            } else if (byElasticsearch != null) {
                parts.add(esqlPart(stream, n, byElasticsearch.getOrDefault(stream, 0L)));
            } else {
                parts.add(countedPart(context, dashboard, List.of(stream), List.of(), EVERY_EVENT, n, errors,
                        "Counting stream " + stream + "'s documents in " + label));
            }
        });
        for (final EventsExpectations.ReadPart part : partial) {
            parts.add(countedPart(context, dashboard, List.of(part.streamId()), List.of(
                            term("EventId", Condition.LESS_THAN_OR_EQUAL_TO, String.valueOf(part.read()))),
                    "events 1 to " + part.read() + " (those read; drop_when keeps " + part.kept() + ")",
                    part.kept(), errors, "Counting stream " + part.streamId() + "'s events 1 to " + part.read()
                                         + " in " + label));
            if (part.size() != null) {
                parts.add(pastLast(context, dashboard, part.streamId(), part.size(), errors, label));
            }
        }
        final boolean passed = parts.stream().allMatch(part -> Boolean.TRUE.equals(part.get("pass")));
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", DOCUMENTS_CHECK + " " + ToolText.repr(streamIds));
        check.put("expected", expected);
        if (large.isEmpty() && partial.isEmpty()) {
            final Map<String, Object> only = parts.getFirst();
            check.put("returned", only.get("returned"));
            check.put("pass", passed);
            putErrors(check, errors);
            unprovenCounts(check, parts);
            check.put("progress", (only.get("returned") == null
                    ? 0
                    : only.get("returned")) + " of " + expected + " documents indexed so far");
            return check;
        }
        final long held = parts.stream()
                .mapToLong(part -> part.get("returned") instanceof final Number number
                        ? number.longValue()
                        : 0L)
                .sum();
        check.put("pass", passed);
        putErrors(check, errors);
        unprovenCounts(check, parts);
        final List<String> how = new ArrayList<>();
        if (!large.isEmpty()) {
            how.add("streams of more than " + ToolText.thousands(FULL_COUNT) + " events each counted whole"
                    + (byElasticsearch == null
                    ? ""
                    : " by Elasticsearch (ES|QL)")
                    + (wholeCounts == null
                    ? ""
                    : " " + GROUPED_COUNT));
        }
        if (!partial.isEmpty()) {
            how.add("a stream longer than the events read under drop_when by the events read (EventId up to them) "
                    + "and none past its last");
        }
        how.add("the others counted whole");
        check.put("how", String.join("; ", how));
        check.put("parts", parts);
        check.put("progress", parts.stream().filter(part -> Boolean.TRUE.equals(part.get("pass"))).count() + " of "
                              + parts.size() + " counts as expected, " + held + " documents found");
        return check;
    }

    // Where every count either passed or is one Stroom hadn't finished in time (and hadn't already found too many),
    // and at least one is unfinished: the documents are unproven, neither passing nor failing, and so don't count
    // towards passing. A count that found other than expected still fails the check.
    private static void unprovenCounts(final Map<String, Object> check, final List<Map<String, Object>> parts) {
        final List<Map<String, Object>> unfinished = parts.stream()
                .filter(part -> part.containsKey("unproven"))
                .toList();
        final boolean othersPassed = parts.stream()
                .filter(part -> !part.containsKey("unproven"))
                .allMatch(part -> Boolean.TRUE.equals(part.get("pass")));
        if (unfinished.isEmpty() || !othersPassed) {
            return;
        }
        check.put(INDEPENDENT, false);
        check.put("unproven", unfinished.getFirst().get("unproven"));
        check.put("not_independent", "Stroom hadn't finished counting the documents in time: unproven, so neither "
                                     + "a pass nor a failure");
    }

    // Each long stream's documents, counted by Elasticsearch with ES|QL in one query; null where ES|QL can't be used
    // (a Lucene index, no Elasticsearch module, or a query refused), so Stroom counts each.
    private Map<Long, Long> esqlCounts(final Dashboard dashboard, final Collection<Long> streams) {
        if (esql == null || dashboard.source() == null
            || !ElasticIndexDoc.TYPE.equals(dashboard.source().getType())) {
            return null;
        }
        try {
            final ElasticEsql.Result result = esql.query(ElasticEsql.Request.builder()
                    .index(dashboard.source())
                    .pipeline("| STATS n = COUNT(*) BY StreamId")
                    .filter(byStream(List.copyOf(streams)))
                    .limit(streams.size())
                    .timeLimit(ESQL_TIME_LIMIT)
                    .build());
            final List<String> names = result.columns().stream().map(ElasticEsql.Column::name).toList();
            final int count = names.indexOf("n");
            final int stream = names.indexOf("StreamId");
            final Map<Long, Long> counts = new HashMap<>();
            for (final List<Object> row : result.rows()) {
                if (row.get(stream) instanceof final Number id && row.get(count) instanceof final Number n) {
                    counts.put(id.longValue(), n.longValue());
                }
            }
            return counts;
        } catch (final ToolTimeoutException e) {
            throw e;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Streams {} not counted by ES|QL: {}", streams, e.getMessage()), e);
            return null;
        }
    }

    private static Map<String, Object> esqlPart(final long stream, final long want, final long held) {
        final Map<String, Object> part = new LinkedHashMap<>();
        part.put("streams", List.of(stream));
        part.put("of", EVERY_EVENT + ", counted by Elasticsearch");
        part.put("expected", want);
        part.put("returned", held);
        part.put("pass", held == want);
        return part;
    }

    // A part of the documents check taken from the documents counted beforehand by stream (a stream missing from them
    // has none).
    private static Map<String, Object> groupedPart(final List<Long> streams,
                                                   final String of,
                                                   final long want,
                                                   final Map<Long, Long> wholeCounts) {
        final long held = streams.stream().mapToLong(stream -> wholeCounts.getOrDefault(stream, 0L)).sum();
        final Map<String, Object> part = new LinkedHashMap<>();
        part.put("streams", streams);
        if (of != null) {
            part.put("of", of);
        }
        part.put("counted", GROUPED_COUNT);
        part.put("expected", want);
        part.put("returned", held);
        part.put("pass", held == want);
        return part;
    }

    // One count of the documents check: the streams, any EventId terms, what of them it counts (null for the
    // streams whole), and the documents expected.
    private Map<String, Object> countedPart(final ToolCallContext context,
                                            final Dashboard dashboard,
                                            final List<Long> streams,
                                            final List<ExpressionTerm> terms,
                                            final String of,
                                            final long want,
                                            final List<Object> errors,
                                            final String doing) {
        final Counted counted = count(context, dashboard, of(streams, terms), doing);
        errors.addAll(counted.errors());
        final Map<String, Object> part = new LinkedHashMap<>();
        part.put("streams", streams);
        if (of != null) {
            part.put("of", of);
        }
        part.put("expected", want);
        part.put("returned", counted.count());
        part.put("pass", counted.complete() && Objects.equals(counted.count(), want));
        // Unfinished, the count is unproven, not a failure, unless it has already found more than expected.
        final boolean tooMany = counted.count() != null && counted.count() > want;
        if (!counted.complete() && !tooMany) {
            part.put("unproven", cutOff(counted.count()));
        }
        return part;
    }

    // The count of a stream's documents past its last event: none.
    private Map<String, Object> pastLast(final ToolCallContext context,
                                         final Dashboard dashboard,
                                         final long stream,
                                         final long size,
                                         final List<Object> errors,
                                         final String label) {
        return countedPart(context, dashboard, List.of(stream), List.of(term("EventId",
                        Condition.GREATER_THAN, String.valueOf(size))), "none past event " + size, 0L, errors,
                "Counting stream " + stream + "'s documents past event " + size + " in " + label);
    }

    /// Events in each stream, for a segmented one (an Events stream: a record each), as Stroom's data viewer says;
    /// null for a raw stream, whose count is of parts, or one it can't read.
    ///
    /// @param streamIds The streams.
    /// @return Each stream's events, or null.
    Map<Long, Long> streamEvents(final List<Long> streamIds) {
        final Map<Long, Long> sizes = new LinkedHashMap<>();
        for (final long streamId : streamIds) {
            try {
                final Fetched first = streamReader.fetch(streamId, 0, null);
                sizes.put(streamId, first.segmented()
                        ? first.totalItems()
                        : null);
            } catch (final RuntimeException e) {
                sizes.put(streamId, null);
            }
        }
        return sizes;
    }

    /// @param n The documents counted so far, or null.
    /// @return What a count Stroom hadn't finished in time says.
    static String cutOff(final Long n) {
        return "Stroom had not finished counting after " + IndexSearches.SEARCH_WAIT.toSeconds() + " s: at least "
               + (n == null
                ? 0
                : n) + " so far, not missing documents. Call again to check once more.";
    }

    // --------------------------------------------------------------------------------
    // Tracing hits to their records.
    // --------------------------------------------------------------------------------

    /// Each check's hit traced back to its record ([#traced]), every hit of a stream stepped in one stepping
    /// session. Stroom's stepping captures the whole stream in a session, and each hit stepped in a session of its
    /// own captured it again (e.g. verifying a long stream took over five minutes, 'Tracing the first hit' said
    /// check after check, and outlasted the user's token). The hit with the lowest EventId is the one traced: the
    /// record nearest the start of its stream.
    ///
    /// @param context      The call, told each record traced.
    /// @param pipelineUuid The indexing pipeline.
    /// @param checks       The checks, each with its `_rows` and `_spec`: given `trace`, and `pass` with it.
    /// @param outOfTime    True once the call's time is up.
    /// @return The checks left untraced as time ran out, by key.
    /// @throws ToolTimeoutException if the call is cancelled.
    List<String> traceChecks(final ToolCallContext context,
                             final String pipelineUuid,
                             final List<Map<String, Object>> checks,
                             final BooleanSupplier outOfTime) {
        final List<Map.Entry<Map<String, Object>, Map<String, String>>> chosen = new ArrayList<>();
        for (final Map<String, Object> check : checks) {
            Map<String, String> first = null;
            for (final Map<String, String> row : rows(check)) {
                final long[] ids = hitIds(row);
                if (ids != null && (first == null || ids[1] < hitIds(first)[1])) {
                    first = row;
                }
            }
            if (first != null) {
                chosen.add(Map.entry(check, first));
            }
        }
        if (chosen.isEmpty()) {
            return List.of();
        }
        final Map<String, Object> stepped = new HashMap<>();
        String element = null;
        try {
            stepping.checkCanStep();
            final SteppedPipeline pipeline = stepping.load(pipelineUuid);
            pipeline.refuseMistyped();
            element = indexingElement(pipeline, pipelineUuid);
            stepAll(context, pipeline, chosen, element, stepped, outOfTime);
        } catch (final ToolRefusal e) {
            // Each hit's trace says why, as each step failing did.
            chosen.forEach(entry -> {
                final long[] ids = hitIds(entry.getValue());
                stepped.put(ids[0] + ":" + (ids[1] - 1), e);
            });
        }
        final String own = element;
        final List<String> untraced = new ArrayList<>();
        for (final Map.Entry<Map<String, Object>, Map<String, String>> entry : chosen) {
            final Map<String, Object> check = entry.getKey();
            final long[] ids = hitIds(entry.getValue());
            final String key = ids[0] + ":" + (ids[1] - 1);
            if (!stepped.containsKey(key)) {
                final Map<String, Object> trace = new LinkedHashMap<>();
                trace.put("traced", null);
                trace.put("stream", ids[0]);
                trace.put("event", ids[1]);
                trace.put("why", "not traced: no time left");
                check.put("trace", trace);
                check.put("pass", false);
                untraced.add(String.valueOf(Objects.requireNonNullElse(check.get("_key"), check.get("check"))));
            } else if (stepped.get(key) instanceof final RuntimeException failed) {
                final Map<String, Object> trace = new LinkedHashMap<>();
                trace.put("traced", false);
                trace.put("stream", ids[0]);
                trace.put("event", ids[1]);
                trace.put("why", "stepping record index " + (ids[1] - 1) + " of stream " + ids[0] + " failed: "
                                 + NullSafe.nonBlankStringElse(failed.getMessage(), failed.getClass().getSimpleName()));
                check.put("trace", trace);
                check.put("pass", false);
            } else {
                final Object held = stepped.get(key);
                final Map<String, Object> trace = traced(entry.getValue(), spec(check),
                        (stream, record) -> held == NOT_FOUND
                                ? null
                                : (Stepped) held, own);
                check.put("trace", trace);
                check.put("pass", Boolean.TRUE.equals(check.get("pass")) && Boolean.TRUE.equals(trace.get("traced")));
            }
        }
        return untraced;
    }

    // Every chosen hit's record stepped, a stepping session per stream.
    private void stepAll(final ToolCallContext context,
                         final SteppedPipeline pipeline,
                         final List<Map.Entry<Map<String, Object>, Map<String, String>>> chosen,
                         final String element,
                         final Map<String, Object> stepped,
                         final BooleanSupplier outOfTime) {
        final Map<Long, Set<Long>> wanted = new LinkedHashMap<>();
        for (final Map.Entry<Map<String, Object>, Map<String, String>> entry : chosen) {
            final long[] ids = hitIds(entry.getValue());
            wanted.computeIfAbsent(ids[0], stream -> new TreeSet<>()).add(ids[1] - 1);
        }
        final long total = wanted.values().stream().mapToLong(Set::size).sum();
        final CallProgress progress = CallProgress.of(context);
        int n = 0;
        for (final Map.Entry<Long, Set<Long>> stream : wanted.entrySet()) {
            try (final Walk walk = stepping.open(pipeline, stream.getKey(), null)) {
                for (final long record : stream.getValue()) {
                    if (outOfTime.getAsBoolean()) {
                        break;
                    }
                    n++;
                    progress.say("Tracing hits back to their records: record " + record + " of stream "
                                 + stream.getKey() + " (" + n + " of " + total + ")");
                    final String key = stream.getKey() + ":" + record;
                    try {
                        final SteppingResult result = walk.refresh(new StepLocation(stream.getKey(), 0L, record));
                        stepped.put(key, PipelineStepping.isFound(result)
                                ? new Stepped(NullSafe.get(result.getFoundLocation(), StepLocation::getRecordIndex),
                                SteppingWalks.output(result, element))
                                : NOT_FOUND);
                    } catch (final ToolTimeoutException e) {
                        if (Thread.currentThread().isInterrupted()) {
                            throw e;
                        }
                        // The step outlasted the call's time: the rest are left untraced.
                        return;
                    } catch (final RuntimeException e) {
                        stepped.put(key, e);
                    }
                }
            }
        }
    }

    /// A hit back to its record: the indexing pipeline stepped at the hit's StreamId and EventId (the record's
    /// number in its stream, from 1: record index EventId - 1), and the document it writes there read. The hit is
    /// traced when that document holds the value searched for, and is the hit's: its EventId the hit's, or, when
    /// stepping numbers it otherwise, the only document the record gives, holding what the hit's other columns
    /// show. Stepping one record may not number it as processing did: Stroom's IdEnrichmentFilter counts the
    /// Events it reads, so every record stepped alone is numbered 1 (otherwise EventId 1 is traced, every other
    /// hit fails, and the agent may tell the user the tracer is off by one).
    ///
    /// @param row     The hit, by column.
    /// @param check   What was searched: `field`, `condition`, `value` (none for the documents check).
    /// @param step    Steps the record at a stream's record index, giving null when Stroom finds none.
    /// @param element The element running the pipeline's own XSLT, where its documents are written.
    /// @return `{traced, stream, event, stepped_event_id?, matched_on?, why?}`.
    static Map<String, Object> traced(final Map<String, String> row,
                                      final Map<String, String> check,
                                      final Stepper step,
                                      final String element) {
        final long[] ids = hitIds(row);
        final Map<String, Object> out = new LinkedHashMap<>();
        if (ids == null) {
            out.put("traced", false);
            out.put("why", "the hit has no StreamId and EventId to go back with");
            return out;
        }
        final long stream = ids[0];
        final long event = ids[1];
        final Stepped stepped = step.step(stream, event - 1);
        final String at = "record index " + (event - 1) + " of stream " + stream + " (the hit's EventId " + event
                          + ", counted from 1)";
        out.put("traced", false);
        out.put("stream", stream);
        out.put("event", event);
        if (stepped == null) {
            out.put("why", "Stroom found no record at " + at);
            return out;
        }
        if (stepped.record() != null && stepped.record() != event - 1) {
            out.put("why", "asked to step " + at + ", Stroom stepped record index " + stepped.record());
            return out;
        }
        final String output = NullSafe.string(stepped.output());
        final List<Map<String, List<String>>> documents = output.isEmpty()
                ? List.of()
                : IndexFieldDocs.indexDocuments(List.of(output));
        Map<String, List<String>> document = documents.stream()
                .filter(doc -> eventIds(doc).contains(String.valueOf(event)))
                .findFirst()
                .orElse(null);
        if (document == null && documents.size() == 1) {
            document = documents.getFirst();
            final String numbered = eventIds(document).isEmpty()
                    ? null
                    : eventIds(document).getFirst();
            out.put("stepped_event_id", numbered);
            // Matched on what the hit shows instead: each column the document also has, compared as the values
            // are.
            final List<String> agreed = new ArrayList<>();
            for (final Map.Entry<String, String> column : row.entrySet()) {
                final List<String> values = document.get(column.getKey());
                if (IDS.contains(column.getKey()) || NullSafe.isEmptyString(column.getValue())
                    || NullSafe.isEmptyCollection(values)) {
                    continue;
                }
                final List<Boolean> same = values.stream().map(value -> sameValue(column.getValue(), value))
                        .toList();
                if (same.stream().allMatch(Boolean.FALSE::equals)) {
                    out.put("why", "stepping " + at + " gives one document, numbered EventId " + ToolText.str(numbered)
                                   + " by stepping, and it isn't the hit's: its " + column.getKey() + " is "
                                   + ToolText.list(values) + ", where the hit has " + column.getValue());
                    return out;
                }
                if (same.contains(Boolean.TRUE)) {
                    agreed.add(column.getKey());
                }
            }
            if (agreed.isEmpty()) {
                final Set<String> others = new TreeSet<>(row.keySet());
                others.removeAll(IDS);
                out.put("why", "stepping " + at + " gives one document, numbered EventId " + ToolText.str(numbered)
                               + " by stepping, and none of the hit's columns (" + ToolText.list(others) + ") has "
                               + "a value to match it on");
                return out;
            }
            out.put("matched_on", agreed);
        }
        if (document == null) {
            out.put("why", "stepping " + at + " with element " + ToolText.str(element) + " gives "
                           + (documents.isEmpty()
                    ? "no document"
                    : documents.size() + " documents, EventIds " + ToolText.list(documents.stream()
                            .flatMap(doc -> eventIds(doc).stream()).toList()) + ", none " + event));
            return out;
        }
        final String field = check.get("field");
        final String value = NullSafe.string(check.get("value"));
        // A pattern (wildcard, or a CIDR range on an ip field) only needs the hit's record; a plain value must be
        // there.
        final List<String> held = document.get(field);
        final boolean holds = !"EQUALS".equals(NullSafe.nonBlankStringElse(check.get("condition"), "EQUALS"))
                              || value.contains("*") || value.contains("?") || value.contains("/")
                              || field == null || held == null
                              || held.stream().anyMatch(v -> v.toLowerCase(Locale.ROOT)
                .contains(value.toLowerCase(Locale.ROOT)));
        out.put("traced", holds);
        if (!holds) {
            out.put("why", "the document stepping " + at + " gives has " + field + " = " + ToolText.list(held)
                           + ", not " + value);
        }
        return out;
    }

    /// Whether a value a dashboard shows is one a document was written with: as times, as numbers, else as text
    /// (either holding the other: a text field shows its words). Null when they can't be compared (one a time, the
    /// other not): a dashboard formats some values its own way.
    ///
    /// @param shown   The value a dashboard shows.
    /// @param written A value the document was written with.
    /// @return True, false, or null when they can't be compared.
    static Boolean sameValue(final String shown, final String written) {
        final Boolean same = whole(shown, written);
        // A field of several values, which a dashboard shows separated by commas ("80, 443"): the written value is the
        // hit's when it is one of them (as a whole, numbers and times couldn't be compared).
        final List<String> parts = java.util.Arrays.stream(shown.split(",", -1))
                .map(part -> ToolText.strip(part, " []"))
                .filter(part -> !part.isEmpty())
                .toList();
        if (!Boolean.TRUE.equals(same) && parts.size() > 1) {
            final List<Boolean> each = parts.stream().map(part -> whole(part, written)).toList();
            if (each.contains(Boolean.TRUE)) {
                return true;
            }
            if (same == null && each.stream().allMatch(Boolean.FALSE::equals)) {
                return false;
            }
        }
        return same;
    }

    private static Boolean whole(final String shown, final String written) {
        final Instant shownTime = instant(shown, false);
        final Instant writtenTime = instant(written, false);
        if (shownTime != null && writtenTime != null) {
            return shownTime.equals(writtenTime);
        }
        final Double shownNumber = number(shown);
        final Double writtenNumber = number(written);
        if (shownNumber != null && writtenNumber != null) {
            return shownNumber.equals(writtenNumber);
        }
        if (shownTime != null || writtenTime != null || shownNumber != null || writtenNumber != null) {
            return null;
        }
        final String a = shown.toLowerCase(Locale.ROOT);
        final String b = written.toLowerCase(Locale.ROOT);
        return b.contains(a) || a.contains(b);
    }

    /// @param row A hit, by column.
    /// @return Its StreamId and EventId, or null if it hasn't both as numbers.
    static long[] hitIds(final Map<String, String> row) {
        if (row == null) {
            return null;
        }
        try {
            return new long[]{(long) Double.parseDouble(row.get("StreamId")),
                    (long) Double.parseDouble(row.get("EventId"))};
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param pipeline     The indexing pipeline.
    /// @param pipelineUuid Its UUID.
    /// @return The element running the pipeline's own indexing XSLT ([XsltStages]: where its documents are
    /// written, never an Events decorator before it), else its first own XSLT; null for none.
    String indexingElement(final SteppedPipeline pipeline, final String pipelineUuid) {
        final String first = ownXsltElement(pipeline, pipelineUuid);
        if (xsltStages == null || first == null) {
            return first;
        }
        try {
            final Optional<StagedXslt> indexing = XsltStages.of(xsltStages.classify(pipeline.merged()),
                    Stage.INDEXING).stream().filter(xslt -> !xslt.inherited()).findFirst();
            return indexing.map(StagedXslt::element).orElse(first);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The stages of {} weren't told: {}", pipelineUuid, e.getMessage()),
                    e);
            return first;
        }
    }

    /// @param pipeline     The indexing pipeline.
    /// @param pipelineUuid Its UUID.
    /// @return The element running the pipeline's first own XSLT, or null.
    static String ownXsltElement(final SteppedPipeline pipeline, final String pipelineUuid) {
        return pipeline.merged().translationDocs(pipelineUuid).stream()
                .filter(doc -> XsltDoc.TYPE.equals(doc.doc().getType()) && !doc.inheritedFromTemplate())
                .map(TranslationDoc::element)
                .findFirst()
                .orElse(null);
    }

    // --------------------------------------------------------------------------------
    // Searching.
    // --------------------------------------------------------------------------------

    /// The errors of a check's searches that fail it: all but Stroom's warning that it cut a long string in the
    /// results (its maxStringFieldLength), which says how a value is shown, not that the search went wrong.
    ///
    /// @param errors Stroom's errors and warnings.
    /// @return Those that fail the check.
    static List<Object> failing(final List<?> errors) {
        return NullSafe.list(errors).stream()
                .filter(error -> !cutShort(error))
                .map(Object.class::cast)
                .toList();
    }

    /// Puts a check's errors, and Stroom's warnings that it cut a long string in the results as notes apart from
    /// them, the first few of those.
    ///
    /// @param check  The check.
    /// @param errors Stroom's errors and warnings.
    static void putErrors(final Map<String, Object> check, final List<?> errors) {
        check.put("errors", new ArrayList<>(failing(errors)));
        final List<Object> cut = NullSafe.list(errors).stream()
                .filter(IndexChecks::cutShort)
                .map(Object.class::cast)
                .toList();
        if (cut.isEmpty()) {
            return;
        }
        final List<Object> notes = new ArrayList<>(cut.subList(0, Math.min(CUT_SHORT_SHOWN, cut.size())));
        if (cut.size() > CUT_SHORT_SHOWN) {
            notes.add("... " + (cut.size() - CUT_SHORT_SHOWN) + " more");
        }
        notes.add("Stroom cuts a string past its most characters in search results: how the value is shown, not "
                  + "an error of the index or the search");
        check.put("notes", notes);
    }

    private static boolean cutShort(final Object error) {
        return error instanceof final String text && text.startsWith(CUT_SHORT);
    }

    private Found search(final ToolCallContext context,
                         final Dashboard dashboard,
                         final ExpressionOperator expression,
                         final int length,
                         final String doing) {
        return indexSearches.search(context, dashboard.probe(expression), length, doing);
    }

    private Counted count(final ToolCallContext context,
                          final Dashboard dashboard,
                          final ExpressionOperator expression,
                          final String doing) {
        return indexSearches.count(context, dashboard.probe(expression), doing);
    }

    /// @param streamIds Streams.
    /// @return An expression for their documents: StreamId EQUALS each, ORed.
    static ExpressionOperator byStream(final List<Long> streamIds) {
        final ExpressionOperator.Builder streams = ExpressionOperator.builder().op(Op.OR);
        streamIds.forEach(id -> streams.addTerm(term("StreamId", Condition.EQUALS, String.valueOf(id))));
        return streams.build();
    }

    private static ExpressionOperator of(final List<Long> streamIds) {
        return of(streamIds, List.of());
    }

    private static ExpressionOperator of(final List<Long> streamIds, final List<ExpressionTerm> terms) {
        final ExpressionOperator.Builder and = ExpressionOperator.builder().addOperator(byStream(streamIds));
        terms.forEach(and::addTerm);
        return and.build();
    }

    private static ExpressionOperator scoped(final ExpressionOperator byStream, final ExpressionItem term) {
        return ExpressionOperator.builder().addOperator(byStream).addItem(term).build();
    }

    /// @param field     A field.
    /// @param condition A condition.
    /// @param value     A value.
    /// @return The term.
    static ExpressionTerm term(final String field, final Condition condition, final String value) {
        return ExpressionTerm.builder().field(field).condition(condition).value(value).build();
    }

    private static Map<String, String> spec(final String field, final String condition, final String value) {
        final Map<String, String> spec = new LinkedHashMap<>();
        spec.put("field", field);
        spec.put("condition", condition);
        spec.put("value", value);
        return spec;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> spec(final Map<String, Object> check) {
        return check.get("_spec") instanceof final Map<?, ?> spec
                ? (Map<String, String>) spec
                : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, String>> rows(final Map<String, Object> check) {
        return check.get("_rows") instanceof final List<?> rows
                ? (List<Map<String, String>>) rows
                : List.of();
    }

    private static List<String> eventIds(final Map<String, List<String>> document) {
        return NullSafe.list(document.get("EventId")).stream().map(id -> id.split("\\.", -1)[0]).toList();
    }

    private static Sort newestFirst() {
        return new Sort(0, SortDirection.DESCENDING);
    }

    private static TabLayoutConfig pane(final String componentId, final int width, final int height) {
        return TabLayoutConfig.builder()
                .preferredSize(new Size(width, height))
                .tabs(List.of(new TabConfig(componentId, true)))
                .selected(0)
                .build();
    }

    /// @param text A time, as a range's end or the Events hold it.
    /// @return It, as ISO 8601 with an offset, or without one read as UTC; null when it isn't such a time.
    static Instant instantOf(final String text) {
        return instant(text, true);
    }

    // An ISO 8601 time with an offset ('Z' for UTC); one without an offset (a date and time, or a date) only when
    // naiveAsUtc (window_start), read as UTC.
    private static Instant instant(final String text, final boolean naiveAsUtc) {
        if (text == null) {
            return null;
        }
        final String value = text.strip();
        try {
            return OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant();
        } catch (final DateTimeParseException e) {
            if (!naiveAsUtc) {
                return null;
            }
        }
        try {
            return LocalDateTime.parse(value, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(ZoneOffset.UTC);
        } catch (final DateTimeParseException e) {
            try {
                return LocalDate.parse(value).atStartOfDay().toInstant(ZoneOffset.UTC);
            } catch (final DateTimeParseException notADate) {
                return null;
            }
        }
    }

    // A decimal number (with any exponent, `inf` or `nan`), or null: no hexadecimal, and no `d` or `f` suffix.
    private static Double number(final String text) {
        final String value = text.strip();
        if (value.isEmpty() || value.matches(".*[dDfFxX].*") && !value.toLowerCase(Locale.ROOT).contains("inf")) {
            return null;
        }
        try {
            return Double.parseDouble(value.replace("inf", "Infinity").replace("nan", "NaN"));
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    private static void sleep(final Duration wait) {
        PipelineStepping.timeIsUp();
        try {
            Thread.sleep(wait.toMillis());
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ToolTimeoutException();
        }
    }

    /// What the user is shown of a verification dashboard before it is made or changed.
    ///
    /// @param fields    The table's columns.
    /// @param timeField The index's time field, or null.
    /// @param window    Where the query's time range starts, or null.
    /// @return The design, as the confirmation's details.
    static Map<String, Object> design(final List<String> fields,
                                      final String timeField,
                                      final String window) {
        return design(fields, timeField, window, List.of());
    }

    /// As [#design(List, String, String)], with the streams its query selects.
    ///
    /// @param fields    The table's columns.
    /// @param timeField The index's time field, or null.
    /// @param window    Where the query's time range starts, or null.
    /// @param streamIds The streams its query selects, or none.
    /// @return The design, for the user's form.
    static Map<String, Object> design(final List<String> fields,
                                      final String timeField,
                                      final String window,
                                      final List<Long> streamIds) {
        final Map<String, Object> design = new LinkedHashMap<>(designOf(fields, timeField, window));
        if (!NullSafe.isEmptyCollection(streamIds) && streamIds.size() <= MAX_STREAM_TERMS) {
            design.put("streams", "StreamId one of " + ToolText.repr(streamIds) + " (the streams verified)");
        }
        return design;
    }

    private static Map<String, Object> designOf(final List<String> fields,
                                                final String timeField,
                                                final String window) {
        final Map<String, Object> design = new LinkedHashMap<>();
        // Every column, never cut (a list cut with "…" hides what the user approves), on one line separated by commas.
        design.put("columns (newest first)", Consent.Listed.inline(fields));
        final List<String> hidden = new ArrayList<>(IDS);
        if (timeField != null && !fields.contains(timeField)) {
            hidden.add(timeField);
        }
        design.put("hidden", hidden);
        design.put("initial query", window != null
                ? timeField + " from " + window + " through today"
                : "none");
        design.put("text pane", "the selected row's record, with stepping; no extraction pipeline");
        return design;
    }


    // --------------------------------------------------------------------------------


    /// Waits while the index catches up.
    @FunctionalInterface
    interface Sleeper {

        /// @param wait How long.
        void sleep(Duration wait);
    }

    /// Steps one record for a trace.
    @FunctionalInterface
    interface Stepper {

        /// @param stream The stream.
        /// @param record The record's index in it, from 0.
        /// @return The step, or null if Stroom found no record there.
        Stepped step(long stream, long record);
    }

    /// One record stepped.
    ///
    /// @param record The record index Stroom stepped, or null if it doesn't say.
    /// @param output The output of the element running the pipeline's own XSLT.
    record Stepped(Long record, String output) {

    }

    /// One search, as a person would make it on a dashboard.
    ///
    /// @param field      The index's field.
    /// @param condition  One of [#CONDITIONS].
    /// @param value      BETWEEN: 'from,to'; IN: values separated by commas; EQUALS takes * wildcards.
    /// @param expected   Rows it must return; null: at least one; 0: none (e.g. another case).
    /// @param searchedAs How it was searched in place of what was asked, or null.
    record SearchCheck(String field, String condition, String value, Long expected, String searchedAs) {

        /// @param given A search as JSON: `{field, condition?, value?, expected?}`.
        /// @return It.
        /// @throws ToolRefusal if it has no field, or a condition a dashboard doesn't take.
        static SearchCheck of(final Object given) {
            if (!(given instanceof final Map<?, ?> map) || !(map.get("field") instanceof final String field)
                || field.isEmpty()) {
                throw new ToolRefusal("Each search needs its field: {\"field\": ..., \"condition\": ..., "
                                      + "\"value\": ..., \"expected\": ...}");
            }
            final String condition = map.get("condition") == null
                    ? "EQUALS"
                    : String.valueOf(map.get("condition")).strip().toUpperCase(Locale.ROOT);
            if (!CONDITIONS.contains(condition)) {
                throw new ToolRefusal("search " + field + ": condition '" + map.get("condition") + "' is not one a "
                                      + "dashboard takes: " + String.join(", ", CONDITIONS));
            }
            final Object expected = map.get("expected");
            final Long count;
            if (expected == null) {
                count = null;
            } else if (expected instanceof final Number number) {
                count = number.longValue();
            } else {
                try {
                    count = Long.parseLong(String.valueOf(expected).strip());
                } catch (final NumberFormatException e) {
                    throw new ToolRefusal("search " + field + ": expected is a whole number of rows, not '"
                                          + expected + "'");
                }
            }
            return new SearchCheck(field, condition, map.get("value") == null
                    ? ""
                    : String.valueOf(map.get("value")), count, null);
        }
    }

    // What a search for a document before a time found: whether it could tell, and the time found (the earliest
    // period's start), or null for none.
    private record Probed(boolean known, Instant time) {

        private static final Probed NONE = new Probed(true, null);
        private static final Probed UNKNOWN = new Probed(false, null);
    }

    /// A verification dashboard, as its searches read it: the index its query is on, and its table.
    ///
    /// @param uuid       The dashboard's UUID (a new one for an unsaved dashboard).
    /// @param name       Its name.
    /// @param source     The index doc its query is on.
    /// @param columns    Its table's columns.
    /// @param maxResults The most rows its table keeps.
    record Dashboard(String uuid, String name, DocRef source, List<Column> columns, int maxResults) {

        /// @param uuid   The dashboard's UUID.
        /// @param name   Its name.
        /// @param config Its settings.
        /// @return It, as its searches read it.
        static Dashboard of(final String uuid, final String name, final DashboardConfig config) {
            DocRef source = null;
            List<Column> columns = List.of();
            int maxResults = 1000;
            for (final ComponentConfig component : NullSafe.list(config.getComponents())) {
                if (component.getSettings() instanceof final QueryComponentSettings query && source == null) {
                    source = query.getDataSource();
                } else if (component.getSettings() instanceof final TableComponentSettings table) {
                    columns = NullSafe.list(table.getColumns());
                    if (!NullSafe.isEmptyCollection(table.getMaxResults())) {
                        maxResults = table.getMaxResults().getFirst().intValue();
                    }
                }
            }
            return new Dashboard(uuid, name, source, columns, maxResults);
        }

        /// @param name   Its name.
        /// @param config Its settings.
        /// @return An unsaved dashboard, under a new UUID.
        static Dashboard unsaved(final String name, final DashboardConfig config) {
            return of(UUID.randomUUID().toString(), name, config);
        }

        /// @return It with its table unsorted, for checks: Stroom sorts a table itself, reading every match to do
        /// it, while an unsorted search stops once its page is full.
        Dashboard unsorted() {
            return new Dashboard(uuid, name, source, columns.stream()
                    .map(column -> column.getSort() == null
                            ? column
                            : column.copy().sort(null).build())
                    .toList(), maxResults);
        }

        /// @return It with its table sorted oldest first (on its time column), for finding the earliest event.
        Dashboard oldestFirst() {
            return new Dashboard(uuid, name, source, columns.stream()
                    .map(column -> column.getSort() == null
                            ? column
                            : column.copy().sort(new Sort(column.getSort().getOrder(), SortDirection.ASCENDING))
                                    .build())
                    .toList(), maxResults);
        }

        /// @param expression The query's expression.
        /// @return The search it makes.
        Probe probe(final ExpressionOperator expression) {
            return new Probe(source, name, expression, columns, maxResults);
        }
    }
}
