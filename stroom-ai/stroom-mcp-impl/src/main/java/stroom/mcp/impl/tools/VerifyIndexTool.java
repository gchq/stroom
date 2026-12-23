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

import stroom.ai.api.ElasticIgnoredFields;
import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexTemplates;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.tools.query.MisleadingSearches;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.shared.AiToolCategory;
import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.query.api.Column;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/// `verify_index` - verifies indexed events through Stroom, not by querying the backend: a workspace dashboard on the
/// index doc, made in the build once the user confirms its columns, then the test searches of the sample's streams
/// ([IndexChecks]), each hit traced back to its record with the indexing pipeline; a pass is recorded as verified for
/// the build's pipelines writing to the index.
class VerifyIndexTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(VerifyIndexTool.class);

    /// The result's key for the streams verified of each feed of a build of several.
    static final String BY_FEED = "feeds_verified";
    static final String BUILD_ARG = "build";
    static final String INDEX_UUID_ARG = "index_uuid";
    static final String BACKEND_ARG = "backend";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String EXPECTED_ARG = "expected_documents";
    static final String FIELDS_ARG = "fields";
    static final String FIELDS_REASON_ARG = "fields_reason";
    // The columns the user chose for each index's dashboard, by index doc name, in the build record's indexing
    // choices.
    static final String DASHBOARD_COLUMNS = "dashboard_columns";
    static final String EXACT_ARG = "exact";
    static final String TIME_RANGE_ARG = "time_range";
    static final String DASHBOARD_NAME_ARG = "dashboard_name";
    static final String RETRIES_ARG = "retries";
    static final String SEARCHES_ARG = "searches";
    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String CHECKS_ARG = "checks";
    /// What a verification stopped by its client says.
    static final String CANCELLED = "Verification was stopped: the call was cancelled.";
    /// The role subfolder the dashboard is made in.
    static final String ROLE = "Indexing";
    /// The key of a failed verification's checks that didn't pass ([#failedChecks]).
    static final String FAILED = "failed";

    private static final int DEFAULT_RETRIES = 6;
    // The most errors of a failed check given among the failed ones.
    private static final int FAILED_ERRORS_SHOWN = 3;
    private static final int MAX_RETRIES = 20;

    private final IndexChecks checks;
    private final IndexFields indexFields;
    private final IndexSearches indexSearches;
    private final IndexPlans plans;
    private final DocumentAccess documentAccess;
    private final WriteGuard guard;
    private final Consent consent;
    private final BuildPlan plan;
    private final BuildRecords records;
    private final PipelineShapes pipelineShapes;
    private final EventsExpectations expectations;
    private Provider<BuildTestIndexes> testIndexesProvider;
    // What a verification covered of each feed of a build of several; none in tests that make the tool themselves.
    private Provider<FeedCoverage> coverageProvider;
    // Tells Events made before their pipeline's code last changed; none in tests that make the tool themselves.
    private Provider<EventsFreshness> freshnessProvider;
    // Reads the fields Elasticsearch dropped from an index's documents; none in tests that make the tool themselves.
    private ElasticIgnoredFields ignoredFields;
    // Reads the index template that applies to an index; none in tests that make the tool themselves.
    private ElasticIndexTemplates indexTemplates;
    // Says whether an index name stands for anything on its cluster; none where Stroom has no Elasticsearch module.
    private ElasticIndexPresence indexPresence;

    @Inject
    VerifyIndexTool(final IndexChecks checks,
                    final IndexFields indexFields,
                    final IndexSearches indexSearches,
                    final IndexPlans plans,
                    final DocumentAccess documentAccess,
                    final WriteGuard guard,
                    final Consent consent,
                    final BuildPlan plan,
                    final BuildRecords records,
                    final PipelineShapes pipelineShapes,
                    final EventsExpectations expectations) {
        super(ToolName.VERIFY_INDEX);
        this.checks = checks;
        this.indexFields = indexFields;
        this.indexSearches = indexSearches;
        this.plans = plans;
        this.documentAccess = documentAccess;
        this.guard = guard;
        this.consent = consent;
        this.plan = plan;
        this.records = records;
        this.pipelineShapes = pipelineShapes;
        this.expectations = expectations;
    }

    /// @param testIndexes The build's test indexes, searched in place of the production indexes they stand in for.
    @Inject
    void setTestIndexes(final Provider<BuildTestIndexes> testIndexes) {
        this.testIndexesProvider = testIndexes;
    }

    /// @param freshness Tells Events made before their pipeline's code last changed.
    @Inject
    void setFreshness(final Provider<EventsFreshness> freshness) {
        this.freshnessProvider = freshness;
    }

    /// @param ignoredFields Reads the fields Elasticsearch dropped from an index's documents; none where Stroom has
    ///                      no Elasticsearch module.
    @com.google.inject.Inject(optional = true)
    void setIgnoredFields(final ElasticIgnoredFields ignoredFields) {
        this.ignoredFields = ignoredFields;
    }

    /// @param indexTemplates Reads the index template that applies to an Elastic Index doc's index; none where Stroom
    ///                       has no Elasticsearch module.
    @com.google.inject.Inject(optional = true)
    void setIndexTemplates(final ElasticIndexTemplates indexTemplates) {
        this.indexTemplates = indexTemplates;
    }

    /// @param indexPresence Says whether an index name stands for anything on its cluster; none where Stroom has no
    ///                      Elasticsearch module.
    @com.google.inject.Inject(optional = true)
    void setIndexPresence(final ElasticIndexPresence indexPresence) {
        this.indexPresence = indexPresence;
    }

    /// @param coverage Counts the streams verified of each feed of a build of several.
    @Inject
    void setCoverage(final Provider<FeedCoverage> coverage) {
        this.coverageProvider = coverage;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.INDEXING;
    }

    @Override
    public boolean isReadOnly() {
        // It makes (or changes) the build's verification dashboard, and records the build's pipelines as verified.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user confirms the dashboard's columns in a form before it is made or changed.
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It searches the index many times, and steps the indexing pipeline to trace hits.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .unlockedBy(AppPermission.STEPPING_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.USE, DocumentPermission.EDIT)
                .note("Searched as the user, who needs Use on the index doc; the dashboard is made in the build "
                      + "folder as the user (Create there). Tracing hits back to their records steps the indexing "
                      + "pipeline, which needs the Stepping permission.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        final ObjectSchema exact = ObjectSchema.builder()
                .addStringProperty("field", "The index's field.")
                .addStringProperty("value", "A value from stepped documents.")
                .addIntegerProperty("expected", "Leave out: the tool counts the documents from the Events.")
                .required("field", "value")
                .build();
        final ObjectSchema search = ObjectSchema.builder()
                .addStringProperty("field", "The index's field.")
                .addStringProperty("condition", "One of " + String.join(", ", IndexChecks.CONDITIONS)
                                                + " (default EQUALS).")
                .addStringProperty("value", "BETWEEN: 'from,to'; IN: values separated by commas; EQUALS takes * "
                                            + "wildcards.")
                .addIntegerProperty("expected", "Leave out where the tool counts it from the Events (EQUALS, "
                                                + "NOT_EQUALS, IN and number ranges on a field the plan reads from "
                                                + "the Events). Otherwise rows it must return; none: at least one; "
                                                + "0: none.")
                .required("field")
                .build();
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.VERIFY_INDEX.id())
                             + "Verify indexed events through Stroom, not by querying the backend: a workspace "
                             + "dashboard on the index doc, then the test searches: the sample stream ids, an exact "
                             + "match on each key field, a time range and any further searches, each of the "
                             + "sample's streams only (the rest of the index never answers for them); with the "
                             + "indexing pipeline, each hit traced back to the record it came from. Each exact "
                             + "match and search is counted from the Events themselves, by the Events path the "
                             + "plan kept with the indexing XSLT reads the field from (the streams' first 1,000 "
                             + "events each), and passes only when the index finds as many: never give expected "
                             + "counts of your own, nor ones read from the index. A check the Events can't count "
                             + "(a computed or analysed field, CONTAINS) is independent: false and doesn't count "
                             + "towards passing. findings names core fields of the convention empty in most "
                             + "events: tell the user. Passes when every check returns what it should. A stream "
                             + "of more than 10,000 events is checked by its first and last 1,000 and none past "
                             + "its last, not counted whole; a count Stroom hadn't finished in time is unproven, "
                             + "not a failure: call again. The dashboard "
                             + "(created once per build, for an index the build made, after the user confirms its "
                             + "columns) has a query on the time field from the sample's earliest event (rounded "
                             + "back to a 30-day boundary) through the end of today, a table of the user's fields "
                             + "newest first, and a text pane on the selected row's record with stepping. An index "
                             + "from elsewhere is searched without saving a dashboard, unless pipeline_uuid is the "
                             + "build's own pipeline writing to it: the dashboard is then the build's, promoted with "
                             + "that pipeline. checks=false, when the user asks to skip verification, makes the "
                             + "dashboard and gives its link, with no searches.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(BUILD_ARG, CreateFeedTool.BUILD_DESCRIPTION)
                        .addStringProperty(INDEX_UUID_ARG, "The index doc that was indexed into.")
                        .addStringProperty(BACKEND_ARG, "lucene or elasticsearch.")
                        .addProperty(STREAM_IDS_ARG, nonEmptyStreamIdsSchema("Events streams that were indexed."))
                        .addIntegerProperty(EXPECTED_ARG, "Events records in those streams.")
                        .addProperty(FIELDS_ARG, stringArraySchema("The dashboard table's columns you suggest: the "
                                                                   + "index's field names (e.g. user.name), not "
                                                                   + "Events paths. Checked against the index and "
                                                                   + "put to the user in the dashboard's form with "
                                                                   + "the index's other fields to tick: don't ask "
                                                                   + "them yourself. Left out: from the plan (time, "
                                                                   + "event code and action, user, host, message). "
                                                                   + "StreamId and EventId are hidden columns."))
                        .addStringProperty(FIELDS_REASON_ARG, "One line on why these columns, said in the form.")
                        .addProperty(EXACT_ARG, ArraySchema.builder()
                                .items(exact)
                                .description("Exact-match checks, each {'field': ..., 'value': ...} using values "
                                             + "from stepped documents; each must return at least one row.")
                                .build())
                        .addProperty(TIME_RANGE_ARG, ObjectSchema.builder()
                                .description("{'field': ..., 'from': ISO, 'to': ISO, 'expected': n}")
                                .build())
                        .addIntegerProperty(RETRIES_ARG, "Retries while the index catches up (0 to " + MAX_RETRIES
                                                         + "; default " + DEFAULT_RETRIES + ").")
                        .addProperty(SEARCHES_ARG, ArraySchema.builder()
                                .items(search)
                                .description("More searches, as people will make them: numeric ranges "
                                             + "(GREATER_THAN, BETWEEN), IN, wildcards (EQUALS 'adm*'), CONTAINS on "
                                             + "text, and a value in another case that must find nothing (expected "
                                             + "0). Use values from stepped documents.")
                                .build())
                        .addStringProperty(PIPELINE_UUID_ARG, "The indexing pipeline: each check's first hit is "
                                                              + "traced back to its record by stepping it at the "
                                                              + "hit's StreamId and EventId (record index EventId - "
                                                              + "1); a trace that fails says what it compared "
                                                              + "(trace.why).")
                        .addBooleanProperty(CHECKS_ARG, "False only when the user asks to skip verification: the "
                                                        + "build's -VERIFY dashboard is made (or its columns "
                                                        + "changed) as the user confirms, and its link returned, "
                                                        + "with no test searches. Nothing is marked verified, so "
                                                        + "promotion still waits for a verification that passes.")
                        .required(BUILD_ARG, INDEX_UUID_ARG, BACKEND_ARG, STREAM_IDS_ARG, EXPECTED_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            final Map<String, Object> result = verify(call, context);
            return UserActionEntries.withActions(JsonResults.of(result), result);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final ToolTimeoutException e) {
            return JsonResults.refused(Thread.currentThread().isInterrupted()
                    ? CANCELLED
                    : PipelineStepping.outOfTime(context, "verifying") + " Call again: each call has its own "
                      + "time, so there is nothing for the user to do.");
        } catch (final RuntimeException e) {
            return JsonResults.refused(StreamSummaries.reason(e));
        }
    }

    // The user's step opening the build's verification dashboard.
    private static Map<String, Object> openDashboard(final ToolCallContext context, final DocRef dashboardRef) {
        return UserActionEntries.openDocument(context.links(), dashboardRef, "check the indexed events");
    }

    private Map<String, Object> verify(final ToolCall call, final ToolCallContext context) {
        final String build = required(call, BUILD_ARG);
        final String askedUuid = required(call, INDEX_UUID_ARG);
        final String backend = backend(call);
        // A production index the build's pipeline indexed in place of: the build's test index is what it wrote to.
        final Optional<DocRef> testIndex = testIndexesProvider == null
                ? Optional.empty()
                : testIndexesProvider.get().searchedFor(build, askedUuid);
        final String indexUuid = testIndex.map(DocRef::getUuid).orElse(askedUuid);
        final List<Long> streamIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
        if (streamIds.isEmpty()) {
            throw new ToolRefusal("Give stream_ids: the Events streams that were indexed.");
        }
        // A pass is recorded for the indexing pipeline: never over Events their translation's code no longer writes.
        if (freshnessProvider != null) {
            freshnessProvider.get().oldSaid(streamIds, "index the new Events (create_processor_filter on the "
                                                       + "indexing pipeline) and verify_index over them")
                    .ifPresent(old -> {
                        throw new ToolRefusal("Nothing verified: " + old);
                    });
        }
        final long expected = whole(call, EXPECTED_ARG, null, null);
        final int retries = (int) whole(call, RETRIES_ARG, (long) DEFAULT_RETRIES, (long) MAX_RETRIES);
        final List<Map<String, String>> exact = exact(call);
        final Map<String, Object> timeRange = timeRange(call);
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        final List<IndexChecks.SearchCheck> given = ToolArgs.oneOrMore(call, SEARCHES_ARG).stream()
                .map(IndexChecks.SearchCheck::of)
                .toList();

        final String docType = IndexingHelpers.INDEX_TYPE.get(backend);
        final DocRef asked = new DocRef(docType, indexUuid);
        final Index index = read(asked);
        refuseIfAbsent(index, pipelineUuid);
        final DocRef source = new DocRef(docType, indexUuid, index.name());
        // The fields' types, as IS_NOT_NULL is searched for a non-empty value on an Elasticsearch string field.
        final Map<String, String> typed = index.elastic() == null
                ? Map.of()
                : indexFields.elasticTypes(index.elastic());
        final List<IndexChecks.SearchCheck> searches = IndexChecks.asSearched(backend, given, typed);
        IndexChecks.searchable(backend, searches, Set.of(), List.of(), Map.of(), null, Map.of(), null);
        checkSearches(backend, searches, exact, typed, source);
        final List<String> searched = new ArrayList<>();
        searches.forEach(search -> searched.add(search.field()));
        exact.forEach(item -> {
            if (NullSafe.isNonEmptyString(item.get("field"))) {
                searched.add(item.get("field"));
            }
        });
        if (timeRange != null && timeRange.get("field") != null) {
            searched.add(String.valueOf(timeRange.get("field")));
        }
        final Map<String, String> unindexed = indexFields.unsearchable(source,
                new ArrayList<>(new LinkedHashSet<>(searched)), pipelineUuid);
        if (!unindexed.isEmpty()) {
            IndexChecks.searchable(backend, List.of(), Set.of(), List.of(), Map.of(), null, unindexed, null);
        }

        final List<String> suggested = ToolArgs.strings(call, FIELDS_ARG).stream()
                .filter(field -> !IndexChecks.IDS.contains(field))
                .toList();
        final String timeField = index.timeField();
        // The agent's columns checked against the index's real fields (corrected or dropped, and said), else a
        // default: put to the user in the dashboard's own form, never the agent's ask_user.
        final List<String> listed = indexFields.fieldNames(source);
        final FieldPlan indexPlan = keptPlan(pipelineUuid);
        final DashboardColumns.Checked checked = DashboardColumns.check(suggested, listed, indexPlan == null
                ? List.of()
                : indexPlan.leafFields());
        final List<WriteGuard.BuildDoc> contents = guard.folderContents(build);
        // The build's index, or one from elsewhere that the build's own indexing pipeline writes to (a new version
        // writing through the existing index doc): the dashboard is the build's, and promoted with it (otherwise a new
        // version's verification leaves no dashboard to promote). A test index is searched through an unsaved
        // dashboard: a saved one would be promoted searching the test index, which stays in the workspace.
        final boolean ours = testIndex.isEmpty()
                             && (contents.stream().anyMatch(doc -> doc.uuid().equals(indexUuid))
                                 || contents.stream().anyMatch(doc -> PipelineDoc.TYPE.equals(doc.type())
                                                                      && doc.uuid().equals(pipelineUuid)));
        // The build's verification dashboard of this index, whatever it was named, changed rather than another made
        // (e.g. "<base> -VERIFY", named by the agent, then "<base> V1-VERIFY", by the index doc's name).
        final Optional<WriteGuard.BuildDoc> existing = verificationDashboard(contents, indexUuid,
                dashboardName(index.name()));
        final String name = existing.map(WriteGuard.BuildDoc::name).orElse(dashboardName(index.name()));
        final List<String> chosenBefore = recordedColumns(build, index.name());
        final List<String> fields;
        if (!checked.columns().isEmpty()) {
            fields = checked.columns();
        } else if (existing.isPresent()) {
            fields = shownColumns(dashboardDoc(existing.get().docRef()).getDashboardConfig());
        } else if (!chosenBefore.isEmpty()) {
            fields = chosenBefore;
        } else {
            fields = DashboardColumns.defaults(indexPlan, timeField, listed);
        }
        indexFields.refuseColumnsNotInIndex(source, fields, pipelineUuid);
        // The window starts at the sample's earliest event: found by searching its streams first, oldest first, saving
        // nothing. Otherwise the dashboard's own table, newest first, reads the 100 newest, and the window hides a
        // third of the sample's events.
        final IndexChecks.Dashboard probe = IndexChecks.Dashboard.unsaved(name,
                IndexChecks.dashboardConfig(source, fields, timeField, null)).oldestFirst();
        final Found sample = indexSearches.search(context, probe.probe(IndexChecks.byStream(streamIds)), 1,
                "Finding the earliest event of streams " + ToolText.repr(streamIds) + " in "
                + NullSafe.nonBlankStringElse(index.indexName(), index.name()));
        final String window = timeField == null
                ? null
                : IndexChecks.windowStart(sample.rows().stream()
                        .map(row -> row.get(timeField))
                        .filter(time -> time != null)
                        .toList());
        final Map<String, Object> design = IndexChecks.design(fields, timeField, window, streamIds);
        final String reason = stringArg(call, FIELDS_REASON_ARG);
        if (reason != null && !checked.columns().isEmpty()) {
            design.put("why these columns", reason);
        }
        final Map<String, Object> dashboard = new LinkedHashMap<>();
        final IndexChecks.Dashboard searchedWith;
        if (!ours) {
            // Another build's (or production's) index, not written by this build: searched through an unsaved
            // dashboard.
            dashboard.put("uuid", probe.uuid());
            dashboard.put("name", name);
            dashboard.put("saved", false);
            searchedWith = IndexChecks.Dashboard.of(probe.uuid(), name,
                    IndexChecks.dashboardConfig(source, fields, timeField, window, streamIds));
        } else if (existing.isPresent()) {
            final List<String> columns = change(call, context, existing.get(), source, fields, timeField, window,
                    streamIds, design, name, others(fields, indexPlan, listed), checked.said());
            rememberColumns(build, index.name(), columns);
            dashboard.put("columns", columns);
            final DashboardDoc doc = dashboardDoc(existing.get().docRef());
            dashboard.put("uuid", doc.getUuid());
            dashboard.put("name", name);
            dashboard.put("saved", true);
            searchedWith = IndexChecks.Dashboard.of(doc.getUuid(), name, doc.getDashboardConfig());
        } else {
            final ColumnOptions offered = new ColumnOptions(fields, others(fields, indexPlan, listed));
            consent.require(call, context.formTitled("Verification dashboard"), offered.on(
                    Consent.Request.confirmation(ToolName.VERIFY_INDEX.id(), "Create the verification dashboard '"
                                                                       + name + "' on index '" + index.name() + "'",
                            withCorrections(design, checked.said()))));
            final List<String> columns = offered.ticked(consent, context);
            rememberColumns(build, index.name(), columns);
            dashboard.put("columns", columns);
            final DashboardConfig config = IndexChecks.dashboardConfig(source, columns, timeField, window,
                    streamIds);
            final DashboardDoc made = guard.createFilled(DashboardDoc.TYPE, name, build, ref -> write(
                    dashboardDoc(ref).copy().dashboardConfig(config).build()), false, ROLE);
            dashboard.put("uuid", made.getUuid());
            dashboard.put("name", name);
            dashboard.put("saved", true);
            searchedWith = IndexChecks.Dashboard.of(made.getUuid(), name, config);
        }
        final DocRef dashboardRef = new DocRef(DashboardDoc.TYPE, String.valueOf(dashboard.get("uuid")), name);
        if (!JsonValues.truthy(checksArg(call))) {
            // Told to skip verification and give the dashboard, the agent must not go through making a dashboard of its
            // own (asking the user which kind), leaving the -VERIFY one never finished.
            if (!Boolean.TRUE.equals(dashboard.get("saved"))) {
                throw new ToolRefusal("Index '" + index.name() + "' isn't the build's, nor written by its pipeline "
                                      + "(pipeline_uuid), so no dashboard is saved for it: there is nothing to give "
                                      + "without the checks");
            }
            final Map<String, Object> shown = new LinkedHashMap<>(dashboard);
            shown.put("link", context.links().documentTarget(dashboardRef));
            shown.putAll(design);
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("dashboard", shown);
            UserActionEntries.withEntries(result, List.of(openDashboard(context, dashboardRef)));
            result.put("checks_skipped", "as the user asked");
            result.put("hint", "Give the user the dashboard's link. Verification was skipped at their request: "
                               + "nothing is marked verified, so promotion waits for verify_index with the checks "
                               + "to pass.");
            return result;
        }
        final Optional<FieldPlan> keptPlan = keptPlan(contents, pipelineUuid, docType, indexUuid, index.indexName());
        final Map<String, Object> searchedResult = PipelineStepping.withinTimeLimit(context, () -> {
            final EventsExpectations.Sample events = keptPlan.map(kept -> expectations.read(kept, streamIds))
                    .orElse(null);
            final Map<String, Object> found = checks.runTestSearches(context, searchedWith, streamIds, expected,
                    exact, timeRange, retries, searches, pipelineUuid, events);
            expectationsSaid(found, events, typed.isEmpty()
                    ? null
                    : typed.keySet());
            if (NullSafe.isNonBlankString(pipelineUuid)) {
                lacking(found, pipelineUuid, source, streamIds, index);
            }
            if (index.elastic() != null) {
                dropped(found, source, streamIds, keptPlan.orElse(null));
            }
            return found;
        });
        // The link to give the user (so they needn't ask for it); an unsaved dashboard has none.
        final Map<String, Object> shown = new LinkedHashMap<>(dashboard);
        if (Boolean.TRUE.equals(dashboard.get("saved"))) {
            shown.put("link", context.links().documentTarget(dashboardRef));
        }
        shown.putAll(design);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("dashboard", shown);
        if (Boolean.TRUE.equals(dashboard.get("saved"))) {
            // Among the user's steps (so the dashboard made is offered to open).
            UserActionEntries.withEntries(result, List.of(openDashboard(context, dashboardRef)));
        }
        ignoredName(call, name).ifPresent(note -> result.put("dashboard_name_ignored", note));
        result.putAll(searchedResult);
        if (coverageProvider != null) {
            // A build of several feeds: the streams verified of each, so a feed missing from them is seen.
            coverageProvider.get().ofBuild(build, streamIds, Map.of()).ifPresent(found -> result.put(BY_FEED,
                    found));
        }
        if (Boolean.FALSE.equals(searchedResult.get("passed"))) {
            final List<Map<String, Object>> failed = failedChecks(JsonValues.maps(searchedResult.get("checks")));
            if (!failed.isEmpty()) {
                result.put(FAILED, failed);
            }
        }
        testIndex.ifPresent(test -> result.put("test_index", "Searched the build's test index " + test.getName()
                                                             + ": the build's pipeline indexes into it in place of "
                                                             + "the production index, which the build leaves as "
                                                             + "it is (promotion adds the build's fields to it). "
                                                             + "No dashboard is saved for a test index."));
        if (Boolean.TRUE.equals(searchedResult.get("passed"))) {
            final List<String> recorded = recordVerified(contents, docType, indexUuid, index.indexName(), streamIds);
            if (!recorded.isEmpty()) {
                result.put("verified", recorded);
                return plan.withNext(context, build, result);
            }
        }
        return result;
    }

    /// The checks of a verification that didn't pass, as a large result's stub in Stroom AI's chat gives them in full
    /// ([stroom.ai.impl.tools.LargeResults#ACT_ON]): each without its sample rows and trace (in the saved result), its
    /// errors the first few. Otherwise, with ten checks of a failed verification past the chat's inline limit, the stub
    /// shows the dashboard and the first check, which passed, and the agent reads 130 lines of the saved result to find
    /// the failures.
    ///
    /// @param checks The verification's checks.
    /// @return Those that didn't pass, in their order.
    static List<Map<String, Object>> failedChecks(final List<Map<String, Object>> checks) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final Map<String, Object> check : checks) {
            if (!Boolean.FALSE.equals(check.get("pass"))) {
                continue;
            }
            final Map<String, Object> failed = new LinkedHashMap<>(check);
            failed.remove("sample");
            failed.remove("trace");
            if (failed.get("errors") instanceof final List<?> errors && errors.size() > FAILED_ERRORS_SHOWN) {
                final List<Object> shown = new ArrayList<>(errors.subList(0, FAILED_ERRORS_SHOWN));
                shown.add("... " + (errors.size() - FAILED_ERRORS_SHOWN) + " more (in checks)");
                failed.put("errors", shown);
            }
            out.add(failed);
        }
        return out;
    }

    /// @param indexDocName The index doc's name.
    /// @return The name of its verification dashboard: the index doc's name with `-VERIFY`, always (never a name the
    /// agent made up, dropping part of the index doc's, beside the one the tool made).
    static String dashboardName(final String indexDocName) {
        return indexDocName + "-VERIFY";
    }

    /// The build's verification dashboard of an index: the one named as [#dashboardName] names it, else a
    /// `-VERIFY` dashboard whose query is on the index (one made under another name earlier).
    ///
    /// @param contents  The build's documents.
    /// @param indexUuid The index doc.
    /// @param name      The dashboard's name, as [#dashboardName] gives it.
    /// @return The dashboard, if the build has one.
    Optional<WriteGuard.BuildDoc> verificationDashboard(final List<WriteGuard.BuildDoc> contents,
                                                        final String indexUuid,
                                                        final String name) {
        final List<WriteGuard.BuildDoc> dashboards = contents.stream()
                .filter(doc -> DashboardDoc.TYPE.equals(doc.type()))
                .toList();
        final Optional<WriteGuard.BuildDoc> named = dashboards.stream()
                .filter(doc -> doc.name().equals(name))
                .findFirst();
        if (named.isPresent()) {
            return named;
        }
        return dashboards.stream()
                .filter(doc -> doc.name().endsWith("-VERIFY"))
                .filter(doc -> documentAccess.read(doc.docRef(), DashboardDoc.class)
                        .map(DashboardDoc::getDashboardConfig)
                        .filter(config -> queries(config, indexUuid))
                        .isPresent())
                .findFirst();
    }

    // A dashboard_name given that isn't the dashboard's: said, as the name always comes from the index doc.
    private Optional<String> ignoredName(final ToolCall call, final String name) {
        final String given = stringArg(call, DASHBOARD_NAME_ARG);
        if (NullSafe.isBlankString(given) || given.strip().equals(name)) {
            return Optional.empty();
        }
        return Optional.of("'" + given.strip() + "' not used: the verification dashboard is named after the index "
                           + "doc, and the build's one for this index is reused ('" + name + "')");
    }

    // Whether a dashboard's query searches the index.
    private static boolean queries(final DashboardConfig config, final String indexUuid) {
        for (final ComponentConfig component : NullSafe.list(config.getComponents())) {
            if (component.getSettings() instanceof final QueryComponentSettings query
                && query.getDataSource() != null && indexUuid.equals(query.getDataSource().getUuid())) {
                return true;
            }
        }
        return false;
    }

    // Which fields are addresses (Elasticsearch), or text (Lucene): a search that would mislead on them is
    // refused.
    private void checkSearches(final String backend,
                               final List<IndexChecks.SearchCheck> searches,
                               final List<Map<String, String>> exact,
                               final Map<String, String> typed,
                               final DocRef source) {
        if (MisleadingSearches.ELASTICSEARCH.equals(backend)) {
            final Set<String> ips = new LinkedHashSet<>();
            typed.forEach((field, type) -> {
                if ("ip".equals(type) || "ipv4_address".equals(type)) {
                    ips.add(field);
                }
            });
            IndexChecks.searchable(backend, searches, ips, exact, Map.of(), typed.keySet(), Map.of(), plans.ecs());
        } else if (searches.stream().anyMatch(search -> "CONTAINS".equals(search.condition())
                                                        || isRange(search.condition()))) {
            IndexChecks.searchable(backend, searches, Set.of(), List.of(), indexFields.luceneText(source), null,
                    Map.of(), null);
        }
    }

    // An existing dashboard: laid out again if made before dashboards were laid out as Stroom's UI needs, and its
    // columns changed once the user confirms.
    private List<String> change(final ToolCall call,
                                final ToolCallContext context,
                                final WriteGuard.BuildDoc existing,
                                final DocRef source,
                                final List<String> fields,
                                final String timeField,
                                final String window,
                                final List<Long> streamIds,
                                final Map<String, Object> design,
                                final String name,
                                final List<String> others,
                                final List<String> corrections) {
        DashboardDoc doc = dashboardDoc(existing.docRef());
        final List<String> shown = shownColumns(doc.getDashboardConfig());
        if (doc.getDashboardConfig() == null || doc.getDashboardConfig().getLayoutConstraints() == null) {
            // Made before dashboards were laid out as Stroom's UI needs (it showed them empty): laid out again, its
            // columns kept, so it shows what it searches.
            doc = write(doc.copy().dashboardConfig(IndexChecks.dashboardConfig(source, shown, timeField, window,
                    streamIds)).build());
        }
        if (shown.equals(fields)) {
            return shown;
        }
        final ColumnOptions offered = new ColumnOptions(fields, others);
        consent.require(call, context.formTitled("Dashboard columns"), offered.on(Consent.Request.confirmation(
                ToolName.VERIFY_INDEX.id(), "Change the columns of dashboard '" + name + "'",
                withCorrections(design, corrections))));
        final List<String> columns = offered.ticked(consent, context);
        write(doc.copy().dashboardConfig(IndexChecks.dashboardConfig(source, columns, timeField, window,
                streamIds)).build());
        return columns;
    }

    // The index plan kept with the indexing XSLT of the pipeline, or null.
    private FieldPlan keptPlan(final String pipelineUuid) {
        if (NullSafe.isBlankString(pipelineUuid)) {
            return null;
        }
        try {
            return plans.kept(pipelineUuid).orElse(null);
        } catch (final RuntimeException e) {
            // Without it, the defaults are taken by name.
            LOGGER.debug(() -> LogUtil.message("No plan kept for {}: {}", pipelineUuid, e.getMessage()));
            return null;
        }
    }

    // The fields offered beside the columns: none for a form that would only grow (a dashboard of a pattern of
    // indices, say, whose fields aren't listed).
    private static List<String> others(final List<String> columns, final FieldPlan plan, final List<String> listed) {
        return DashboardColumns.others(columns, plan, listed);
    }

    // The design, with what the columns suggested were corrected to or why they were dropped.
    private static Map<String, Object> withCorrections(final Map<String, Object> design, final List<String> said) {
        if (said.isEmpty()) {
            return design;
        }
        final Map<String, Object> out = new LinkedHashMap<>(design);
        out.put("columns corrected", Consent.Listed.inline(said));
        return out;
    }

    // The columns the user chose for the index's dashboard in this build, offered again on a re-run.
    private List<String> recordedColumns(final String build, final String indexName) {
        try {
            return records.indexingChoices(build).get(DASHBOARD_COLUMNS) instanceof final Map<?, ?> byIndex
                   && byIndex.get(indexName) instanceof final List<?> columns
                    ? columns.stream().map(String::valueOf).toList()
                    : List.of();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Columns of {} not read in build {}: {}", indexName, build,
                    e.getMessage()));
            return List.of();
        }
    }

    private void rememberColumns(final String build, final String indexName, final List<String> columns) {
        try {
            final Map<String, Object> byIndex = new LinkedHashMap<>();
            if (records.indexingChoices(build).get(DASHBOARD_COLUMNS) instanceof final Map<?, ?> earlier) {
                earlier.forEach((key, value) -> byIndex.put(String.valueOf(key), value));
            }
            byIndex.put(indexName, List.copyOf(columns));
            records.rememberIndexingChoice(build, DASHBOARD_COLUMNS, byIndex);
        } catch (final RuntimeException e) {
            // A convenience: the dashboard has them.
            LOGGER.debug(() -> LogUtil.message("Columns of {} not kept in build {}: {}", indexName, build,
                    e.getMessage()));
        }
    }

    // Where the checks' counts came from, and the core fields most events hold no value for (e.g. event.action empty in
    // 2,233 of 2,457 documents, which would otherwise go unsaid), or that the index doesn't list (an Elasticsearch
    // index's fields as Stroom lists them; null when not known): a finding for the user, a failure only for the time
    // field, which every document needs.
    @SuppressWarnings("unchecked")
    private void expectationsSaid(final Map<String, Object> found,
                                  final EventsExpectations.Sample events,
                                  final Set<String> listed) {
        if (events == null || !events.any()) {
            found.put("expected_counts", "given, not counted from the Events: no plan is kept with the indexing "
                                         + "XSLT (pipeline_uuid names the indexing pipeline), or no events were read"
                                         + (events == null || events.unread().isEmpty()
                    ? ""
                    : " (" + String.join("; ", events.unread()) + ")"));
            return;
        }
        found.put("expected_counts", "from the Events: " + events.said()
                                     + (events.unread().isEmpty()
                ? ""
                : "; not read: " + String.join("; ", events.unread())));
        final List<Map<String, Object>> empty = events.mostlyEmpty(plans.ecs(), listed);
        if (empty.isEmpty()) {
            return;
        }
        found.put("findings", Map.of("core_fields_mostly_empty", empty, "next", "Tell the user which core fields "
                                     + "most events (or all: not_in_index, never searchable) leave empty, and the "
                                     + "Events path each is read from: the translation may not write it for most "
                                     + "kinds of event, or the plan reads it from the wrong path. Ask whether to "
                                     + "map it from another path, or leave it as it is."));
        empty.stream().filter(finding -> Boolean.TRUE.equals(finding.get("required"))).forEach(finding -> {
            final Map<String, Object> check = new LinkedHashMap<>();
            check.put("check", "the time field " + finding.get("field") + " has a value");
            check.put("pass", false);
            check.put("empty_in", finding.get("empty_in"));
            check.put("source", finding.get("source"));
            ((List<Map<String, Object>>) found.get("checks")).add(check);
            found.put("passed", false);
        });
    }

    // The plan kept with the indexing XSLT: the pipeline's given, else the build's own pipeline writing to the
    // index. None for a discovery plan, which reads raw data, not Events.
    private Optional<FieldPlan> keptPlan(final List<WriteGuard.BuildDoc> contents,
                                         final String pipelineUuid,
                                         final String docType,
                                         final String indexUuid,
                                         final String indexName) {
        final List<String> candidates = new ArrayList<>();
        if (NullSafe.isNonBlankString(pipelineUuid)) {
            candidates.add(pipelineUuid);
        } else {
            for (final WriteGuard.BuildDoc doc : contents) {
                if (!PipelineDoc.TYPE.equals(doc.type())) {
                    continue;
                }
                try {
                    if (IndexDocs.writesTo(pipelineShapes.merged(doc.uuid()).properties(), docType, indexUuid,
                            indexName)) {
                        candidates.add(doc.uuid());
                    }
                } catch (final RuntimeException e) {
                    // One Stroom can't load writes nowhere.
                }
            }
        }
        return candidates.stream()
                .map(plans::kept)
                .flatMap(Optional::stream)
                .filter(kept -> kept.discovery() == null)
                .findFirst();
    }

    // Every field the pipeline writes for these Events must be in the index (an index that lacks one is an error to put
    // to the user, not something its documentation leaves out unsaid).
    @SuppressWarnings("unchecked")
    private void lacking(final Map<String, Object> found,
                         final String pipelineUuid,
                         final DocRef source,
                         final List<Long> streamIds,
                         final Index index) {
        final Map<String, List<String>> lacking = indexFields.writtenNotIndexed(pipelineUuid, source, streamIds);
        if (lacking.isEmpty()) {
            return;
        }
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", "every field the pipeline writes for these Events is in the index");
        check.put("missing", lacking);
        check.put("pass", false);
        check.put("next", index.elastic() == null
                ? IndexFields.missingFieldsSaid(lacking, NullSafe.nonBlankStringElse(index.indexName(), index.name()))
                : lackingSaid(lacking, NullSafe.nonBlankStringElse(index.indexName(), index.name()),
                        heldUnindexed(ignoredFields, source, streamIds), appliedMapping(source, pipelineUuid)));
        ((List<Map<String, Object>>) found.get("checks")).add(check);
        found.put("passed", false);
    }

    /// What the agent tells the user of the fields the pipeline writes for these Events that an Elasticsearch index
    /// doesn't list, each by whether any indexed document holds it and how the index's template maps a field it
    /// doesn't name:
    /// - held by documents but left unindexed (their `_ignored`): reindex, as before;
    /// - under dynamic true (the field's nearest object's setting, else the root's), held by none: Elasticsearch
    ///   would have mapped it from the first document holding a value, so the indexing XSLT doesn't write it, and
    ///   reindexing or waiting won't add it;
    /// - under dynamic false, runtime or strict: the template doesn't map it, so documents keep it in _source only
    ///   (or are rejected), however the XSLT writes it: add it to the template, then reindex;
    /// - where the documents or the template can't be read: reindex or check again, as before.
    ///
    /// @param lacking       The fields the index lacks, by the pipeline writing them.
    /// @param indexName     The index's name.
    /// @param heldUnindexed The fields the streams' documents hold that Elasticsearch left unindexed; null where that
    ///                      isn't known.
    /// @param mapping       The mapping of the index template that applies to the index; null where it isn't known.
    /// @return The advice.
    static String lackingSaid(final Map<String, List<String>> lacking,
                              final String indexName,
                              final Set<String> heldUnindexed,
                              final TemplateMappings.Mapping mapping) {
        final Map<String, List<String>> unwritten = new LinkedHashMap<>();
        final Map<String, List<String>> unmapped = new LinkedHashMap<>();
        final Map<String, List<String>> rest = new LinkedHashMap<>();
        lacking.forEach((pipeline, fields) -> fields.forEach(field -> {
            final Map<String, List<String>> to;
            if (heldUnindexed == null || mapping == null || heldUnindexed.contains(field)) {
                to = rest;
            } else {
                to = switch (mapping.dynamicFor(field)) {
                    case "true" -> unwritten;
                    case "false", "runtime", "strict" -> unmapped;
                    default -> rest;
                };
            }
            to.computeIfAbsent(pipeline, key -> new ArrayList<>()).add(field);
        }));
        final List<String> said = new ArrayList<>();
        if (!unwritten.isEmpty()) {
            said.add(IndexingHelpers.notInDocumentsSaid(unwritten, indexName));
        }
        if (!unmapped.isEmpty()) {
            said.add(IndexingHelpers.notMappedSaid(unmapped, indexName));
        }
        if (!rest.isEmpty()) {
            said.add(IndexFields.missingFieldsSaid(rest, indexName));
        }
        return String.join(" ", said);
    }

    // The mapping of the index template that applies to the index: the one on the cluster, else the one agreed with
    // the user for the indexing pipeline; null where neither can be read whole.
    private TemplateMappings.Mapping appliedMapping(final DocRef source, final String pipelineUuid) {
        final TemplateMappings.Mapping onCluster = clusterMapping(indexTemplates, source);
        if (onCluster != null) {
            return onCluster;
        }
        try {
            return documentAccess.read(new DocRef(PipelineDoc.TYPE, pipelineUuid), PipelineDoc.class)
                    .flatMap(pipeline -> KeptMapping.readAgreedTemplate(pipeline.getDescription()))
                    .map(VerifyIndexTool::agreedMapping)
                    .orElse(null);
        } catch (final ToolTimeoutException e) {
            throw e;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param reader The reader of the templates on the cluster, or null where Stroom has none.
    /// @param index  The Elastic Index doc.
    /// @return The mapping of the index template that applies to its index, with its component templates; null where
    ///         it, or a component it is composed of, can't be read.
    static TemplateMappings.Mapping clusterMapping(final ElasticIndexTemplates reader, final DocRef index) {
        if (reader == null || index == null) {
            return null;
        }
        try {
            final ElasticIndexTemplates.IndexTemplates read = reader.read(index);
            final ElasticIndexTemplates.IndexTemplate template = read == null
                    ? null
                    : read.indexTemplate();
            if (template == null || template.status() != ElasticIndexTemplates.Status.OK
                || NullSafe.isBlankString(template.body())) {
                return null;
            }
            final Map<String, Map<String, Object>> components = new LinkedHashMap<>();
            for (final ElasticIndexTemplates.ComponentTemplate component : read.componentTemplates()) {
                if (component.status() == ElasticIndexTemplates.Status.OK && component.body() != null
                    && JsonValues.map(ToolJson.loads(component.body())) instanceof final Map<String, Object> body) {
                    components.put(component.name(), body);
                }
            }
            return composedMapping(JsonValues.map(ToolJson.loads(template.body())), components);
        } catch (final ToolTimeoutException e) {
            throw e;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param agreed The index template agreed with the user, as kept with the indexing pipeline.
    /// @return Its mapping, with the component templates kept with it; null where it can't be read whole.
    static TemplateMappings.Mapping agreedMapping(final Map<String, Object> agreed) {
        try {
            final IndexTemplates.NamedTemplate parsed = IndexTemplates.parseTemplate(String.valueOf(
                    agreed.get("dev_tools")));
            final Map<String, Map<String, Object>> components = IndexTemplates.parseComponentTemplates(
                    JsonValues.strings(agreed.get(TemplateReviews.COMPONENT_REQUESTS)));
            return parsed == null
                    ? null
                    : composedMapping(parsed.body(), components);
        } catch (final IllegalArgumentException e) {
            return null;
        }
    }

    // A template's mapping composed with its components; null where it has none or a component isn't given (whose
    // dynamic settings aren't known).
    private static TemplateMappings.Mapping composedMapping(final Map<String, Object> body,
                                                            final Map<String, Map<String, Object>> components) {
        if (body == null) {
            return null;
        }
        final Map<String, Object> put = body.get("index_template") instanceof final Map<?, ?> inner
                ? JsonValues.map(inner)
                : body;
        final TemplateMappings.Composed composed = TemplateMappings.compose(put, components);
        if (!composed.missing().isEmpty()) {
            return null;
        }
        return TemplateMappings.readMapping(JsonValues.mapAt(JsonValues.mapAt(composed.body(), "template"),
                "mappings"));
    }

    /// The fields the streams' documents hold that Elasticsearch left unindexed (their `_ignored`).
    ///
    /// @param reader    The reader, or null where Stroom has none.
    /// @param index     The Elastic Index doc.
    /// @param streamIds The streams.
    /// @return Their names; null where they can't be read.
    static Set<String> heldUnindexed(final ElasticIgnoredFields reader,
                                     final DocRef index,
                                     final List<Long> streamIds) {
        if (reader == null || index == null) {
            return null;
        }
        try {
            final ElasticIgnoredFields.Result result = reader.read(ElasticIgnoredFields.Request.ofStreams(index,
                    streamIds));
            if (result.more()) {
                // Past the most names given: one not among them may still be held.
                return null;
            }
            final Set<String> names = new LinkedHashSet<>();
            result.fields().forEach(field -> names.add(field.name()));
            return names;
        } catch (final ToolTimeoutException e) {
            throw e;
        } catch (final RuntimeException e) {
            // Not known: the advice covers both.
            return null;
        }
    }

    // The fields Elasticsearch dropped from the streams' documents (their _ignored): a finding, failing only for a
    // field the plan names dropped in every document.
    @SuppressWarnings("unchecked")
    private void dropped(final Map<String, Object> found,
                         final DocRef source,
                         final List<Long> streamIds,
                         final FieldPlan keptPlan) {
        DroppedFields.read(ignoredFields, source, streamIds, keptPlan).ifPresent(dropped -> {
            found.put(DroppedFields.KEY, dropped);
            DroppedFields.failedCheck(dropped).ifPresent(check -> {
                ((List<Map<String, Object>>) found.get("checks")).add(check);
                found.put("passed", false);
            });
        });
    }

    // The plan's 'indexed' step is done for the build's pipelines that write to this index, while the streams
    // searched are still the build's current Events (an Events reprocess makes new ones, which the index lacks).
    private List<String> recordVerified(final List<WriteGuard.BuildDoc> contents,
                                        final String docType,
                                        final String indexUuid,
                                        final String indexName,
                                        final List<Long> streamIds) {
        final Map<String, Object> indexed = Map.of(BuildRecords.INDEXED_STREAMS,
                List.copyOf(new TreeSet<>(streamIds)));
        final List<String> recorded = new ArrayList<>();
        for (final WriteGuard.BuildDoc doc : contents) {
            if (!PipelineDoc.TYPE.equals(doc.type())) {
                continue;
            }
            final MergedPipeline merged;
            try {
                merged = pipelineShapes.merged(doc.uuid());
            } catch (final RuntimeException e) {
                // One Stroom can't load: not recorded as verified, the others still are.
                continue;
            }
            if (IndexDocs.writesTo(merged.properties(), docType, indexUuid, indexName)
                && records.recordPassed(new DocRef(PipelineDoc.TYPE, doc.uuid(), doc.name()), BuildRecords.VERIFIED,
                    null, indexed).filter("recorded"::equals).isPresent()) {
                recorded.add(doc.name());
            }
        }
        return recorded;
    }

    private Index read(final DocRef ref) {
        if (LuceneIndexDoc.TYPE.equals(ref.getType())) {
            return documentAccess.read(ref, LuceneIndexDoc.class)
                    .map(doc -> new Index(doc.getName(), null, doc.getTimeField(), null))
                    .orElseThrow(() -> unreadable(ref));
        }
        return documentAccess.read(ref, ElasticIndexDoc.class)
                .map(doc -> new Index(doc.getName(), doc.getIndexName(), doc.getTimeField(), doc))
                .orElseThrow(() -> unreadable(ref));
    }

    // Refuses an Elasticsearch index that doesn't exist on its cluster: nothing has been indexed into it, as
    // Elasticsearch makes an index with its first document (otherwise verify_index offered, and called,
    // before anything is indexed fails its search with Elasticsearch's own "no such index"). Not known (the cluster
    // can't be reached, say) goes on to the searches, which say what is wrong.
    private void refuseIfAbsent(final Index index, final String pipelineUuid) {
        final DocRef cluster = NullSafe.get(index.elastic(), ElasticIndexDoc::getClusterRef);
        if (indexPresence == null || cluster == null || NullSafe.isBlankString(index.indexName())) {
            return;
        }
        final Presence presence;
        try {
            presence = indexPresence.check(cluster, ExistingIndexes.lookedUp(index.indexName()));
        } catch (final RuntimeException e) {
            return;
        }
        if (presence.state() != State.ABSENT) {
            return;
        }
        final String writes = pipelineIndexName(pipelineUuid);
        final String other = writes == null || IndexingHelpers.writesToIndex(writes, index.indexName())
                ? ""
                : " The indexing pipeline writes to '" + writes + "', not to '" + index.indexName() + "', the index "
                  + "Elastic Index '" + index.name() + "' names.";
        throw new ToolRefusal("Nothing verified: index '" + index.indexName() + "' (Elastic Index '" + index.name()
                              + "') doesn't exist on cluster " + NullSafe.nonBlankStringElse(cluster.getName(),
                cluster.getUuid()) + ", so nothing has been indexed into it: Elasticsearch makes an index with "
                              + "its first document." + other + " Why none was indexed is in the indexing "
                              + "pipeline's Error streams (summarise_streams kind=errors).");
    }

    // The index name an Elasticsearch indexing pipeline writes to, or null when none is given or it can't be read.
    private String pipelineIndexName(final String pipelineUuid) {
        if (pipelineUuid == null) {
            return null;
        }
        try {
            return new IndexTemplateAgreements(pipelineShapes, documentAccess).elasticDestination(pipelineUuid)
                    .map(destination -> destination.get("index name"))
                    .map(String::valueOf)
                    .orElse(null);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    private static ToolRefusal unreadable(final DocRef ref) {
        return new ToolRefusal(ref.getType() + " " + ref.getUuid() + " can't be read: it doesn't exist, or you "
                               + "don't have permission to view it");
    }

    private DashboardDoc dashboardDoc(final DocRef ref) {
        return documentAccess.read(ref, DashboardDoc.class)
                .orElseThrow(() -> new ToolRefusal("Dashboard " + ref.getUuid() + " can't be read"));
    }

    @SuppressWarnings("unchecked")
    private DashboardDoc write(final DashboardDoc doc) {
        final DocumentActionHandler<DashboardDoc> handler = documentAccess.handler(DashboardDoc.TYPE)
                .orElseThrow(() -> new ToolRefusal("Stroom has no Dashboard store"));
        return handler.writeDocument(doc);
    }

    private static List<String> shownColumns(final DashboardConfig config) {
        if (config == null) {
            return List.of();
        }
        for (final ComponentConfig component : NullSafe.list(config.getComponents())) {
            if (component.getSettings() instanceof final TableComponentSettings table) {
                return NullSafe.list(table.getColumns()).stream()
                        .filter(column -> !Boolean.FALSE.equals(column.isVisible()))
                        .map(Column::getName)
                        .toList();
            }
        }
        return List.of();
    }

    private String backend(final ToolCall call) {
        final String backend = required(call, BACKEND_ARG);
        if (!IndexingHelpers.INDEX_TYPE.containsKey(backend)) {
            throw new ToolRefusal("backend is lucene or elasticsearch, not '" + backend + "'");
        }
        return backend;
    }

    private static List<Map<String, String>> exact(final ToolCall call) {
        final List<Map<String, String>> exact = new ArrayList<>();
        for (final Object item : ToolArgs.oneOrMore(call, EXACT_ARG)) {
            if (!(item instanceof final Map<?, ?> map) || map.get("field") == null) {
                throw new ToolRefusal("exact are checks, each {'field': ..., 'value': ...}");
            }
            final Map<String, String> check = new LinkedHashMap<>();
            check.put("field", String.valueOf(map.get("field")));
            check.put("value", map.get("value") == null
                    ? ""
                    : String.valueOf(map.get("value")));
            if (map.get("expected") != null) {
                // Compared with the Events' count, which decides.
                check.put("expected", String.valueOf(map.get("expected")));
            }
            exact.add(check);
        }
        return exact;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> timeRange(final ToolCall call) {
        final Object value = ToolArgs.object(call, TIME_RANGE_ARG);
        if (value == null) {
            return null;
        }
        if (!(value instanceof final Map<?, ?> map) || map.get("field") == null || map.get("from") == null
            || map.get("to") == null) {
            throw new ToolRefusal("time_range is {'field': ..., 'from': ISO, 'to': ISO, 'expected': n}");
        }
        return new LinkedHashMap<>((Map<String, Object>) map);
    }

    private long whole(final ToolCall call, final String name, final Long otherwise, final Long most) {
        final Object value = ToolArgs.raw(call, name);
        if (value == null || (value instanceof final String text && text.isBlank())) {
            if (otherwise == null) {
                throw new ToolRefusal("Give " + name);
            }
            return otherwise;
        }
        final long number;
        try {
            number = value instanceof final Number given
                    ? given.longValue()
                    : Long.parseLong(String.valueOf(value).strip());
        } catch (final NumberFormatException e) {
            throw new ToolRefusal(name + " must be a whole number, not '" + value + "'");
        }
        if (number < 0 || (most != null && number > most)) {
            throw new ToolRefusal(name + " must be a whole number from 0" + (most == null
                    ? ""
                    : " to " + most) + ", not '" + value + "'");
        }
        return number;
    }

    private static Object checksArg(final ToolCall call) {
        final Object value = ToolArgs.raw(call, CHECKS_ARG);
        if (value == null) {
            return true;
        }
        return value instanceof final String text
                ? Boolean.parseBoolean(text.strip())
                : value;
    }

    private static boolean isRange(final String condition) {
        return List.of(Condition.BETWEEN, Condition.GREATER_THAN, Condition.GREATER_THAN_OR_EQUAL_TO,
                Condition.LESS_THAN, Condition.LESS_THAN_OR_EQUAL_TO).contains(Condition.valueOf(condition));
    }

    private String required(final ToolCall call, final String name) {
        final String value = stringArg(call, name);
        if (value == null) {
            throw new ToolRefusal("Give " + name);
        }
        return value;
    }


    // --------------------------------------------------------------------------------


    private record Index(String name, String indexName, String timeField, ElasticIndexDoc elastic) {

    }


    // --------------------------------------------------------------------------------


    // The columns put to the user as ticks in the dashboard's form: those proposed ticked, the index's other useful
    // fields unticked, to add.
    private record ColumnOptions(List<String> proposed, List<String> others) {

        Consent.Request on(final Consent.Request request) {
            Consent.Request out = request;
            final List<String> all = all();
            for (int i = 0; i < all.size(); i++) {
                out = out.withOption(key(i), all.get(i), i < proposed.size());
            }
            return out;
        }

        List<String> ticked(final Consent consent, final ToolCallContext context) {
            final List<String> all = all();
            final List<String> ticked = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) {
                if (consent.option(context, key(i), i < proposed.size())) {
                    ticked.add(all.get(i));
                }
            }
            return ticked;
        }

        private List<String> all() {
            final List<String> all = new ArrayList<>(proposed);
            all.addAll(others);
            return all;
        }

        private static String key(final int i) {
            return "column_" + (i + 1);
        }
    }
}
