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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.AiCompactionConfig;
import stroom.ai.impl.EvalChat;
import stroom.ai.impl.FakeModelServer;
import stroom.ai.impl.UserActionLookup;
import stroom.ai.impl.UserActionRecord;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FeedIndexes;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.query.DataSourceDocumentation;
import stroom.ai.impl.tools.sample.SourceTypeMeta;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.skills.SkillCatalogue;
import stroom.ai.impl.tools.skills.SkillDoc;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiChat;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.ai.shared.AiToolAccess;
import stroom.ai.shared.AiUserActionResult;
import stroom.annotation.impl.AnnotationService;
import stroom.annotation.shared.CreateAnnotationRequest;
import stroom.data.shared.StreamTypeNames;
import stroom.dataconnection.impl.DataConnectionStore;
import stroom.dataconnection.shared.CsvSettings;
import stroom.dataconnection.shared.DataColumn;
import stroom.dataconnection.shared.DataColumnType;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.dataconnection.shared.DataConnectionType;
import stroom.docref.DocRef;
import stroom.documentation.impl.DocumentationStore;
import stroom.documentation.shared.DocumentationDoc;
import stroom.entity.shared.ExpressionCriteria;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.shared.ExplorerNode;
import stroom.feed.shared.FeedDoc;
import stroom.index.impl.IndexDocument;
import stroom.index.impl.IndexFieldService;
import stroom.index.impl.IndexStore;
import stroom.index.impl.Indexer;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneIndexField;
import stroom.kafka.shared.KafkaConfigDoc;
import stroom.mcp.impl.McpTerminal;
import stroom.mcp.impl.McpTestClient;
import stroom.mcp.impl.tools.BuildRecords;
import stroom.mcp.impl.tools.manual.ManualOutline;
import stroom.mcp.impl.tools.manual.ManualSection;
import stroom.mcp.impl.tools.manual.ManualThreshold;
import stroom.mcp.impl.tools.manual.SectionKind;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.processor.api.ProcessorFilterService;
import stroom.processor.api.ProcessorTaskService;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorTaskFields;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.Field;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.extraction.FieldValue;
import stroom.security.api.DocumentPermissionService;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.UserRef;

import com.google.inject.Injector;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import jakarta.inject.Inject;
import org.w3c.dom.Element;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// What the evaluation set's runs share: the cases to run, the check of a build's Events, and the cases' reference
/// solutions run through the REAL tools ([#runReference]), which also make the pre-state of a case that starts from
/// another case's build ([#setUp]).
///
/// A reference solution goes through the tools the way an agent would, with no model: the feed and sample (or the
/// files on the user's disk, sent by their upload command, [McpTerminal]), the Data Splitter,
/// build_translation_xslt, the pipeline from the case's template, stepping, processing, each event validated and
/// scored against what the case expects ([EvalScore]), the documentation's Field mapping, then a Lucene index, its
/// pipeline, processing and the verification searches; or, for a case indexing into Elasticsearch
/// (`reference.elastic_index`), an Elasticsearch index and the index template agreed from the user's example
/// ([#elasticIndex]).
///
/// An aggregated feed's case (its reference's `source_types`) is one build of one source type group: the feed surveyed
/// (with its source type field named, unless a registry beside the feed says it), the registry written by
/// `record_source_types` (the case's rows, if any, and the group's source types and name, as the user picks them in
/// the form), the group's XSLT and its own pipeline (`group=`), which passes over every other source type's records;
/// its Events, registry and passed-over count are scored ([EvalScore#scoreSourceTypes]), and its index is its own. A
/// case whose data is in the feed already (`streams`, [EvalCases#streams]) has it stored there, a stream of parts each
/// with its receipt headers.
///
/// A case that starts from another (`setup: {from_case: 56}`, [EvalCases#setup]) has that case's reference solution
/// run first, on a feed promoted outside the build as a site's feeds are, and the build promoted with its layout
/// accepted: the case's own build then starts on the feed, its registry and the promoted group. Its reference names
/// the group it builds: a new group gets a pipeline and an index of its own; the promoted group, joined, is changed in
/// a new version of its pipeline (a promoted pipeline is never changed in place), as
/// is its indexing pipeline, and its index gains the build's fields. A case with `promote: true` is promoted at the
/// end, and its registry scored beside the feed.
@SuppressWarnings("unchecked")
abstract class AbstractEvalTest extends AbstractE2eTest {

    /// Where a feed made outside the case's build goes when promoted, with the documents a setup build promotes.
    static final String FEEDS = "Eval Feeds";

    // The block an XSLT keeps the user's domain split answers in, and the answer that splits.
    private static final String DOMAIN_CHOSEN = "domain split chosen";
    private static final String SPLIT = "Split";
    // Where a setup build (or a case that promotes) puts its documents.
    private static final Map<String, Object> DESTINATIONS = Map.of("Pipeline", FEEDS, "XSLT", FEEDS, "Index", FEEDS,
            "Documentation", FEEDS);
    // The documentation's skeleton.
    private static final String DOC_SKELETON = """
            ## Purpose and data

            Evaluation case.

            ## Processing

            Child of the template.

            ## Output

            See Field mapping.

            ## Conformance

            See Errors.

            ## Open items

            None.
            """;
    // Events read and checked a stream; a larger stream's are read in blocks of BLOCK, spread over it.
    private static final int READ_EVENTS = 300;
    private static final int BLOCK = 50;
    /// The most characters a reference run sends of a document in one record_source_notes call: longer ones go in
    /// numbered parts, as an agent over /mcp sends a long manual.
    static final int MANUAL_PART_CHARS = 40_000;
    // The most documents a bulk request sends.
    private static final int BULK_BATCH = 5_000;
    private static final Pattern SAMPLED_VALUES = Pattern.compile("Sample values are what the [1-9]\\d* documents");
    private static final Pattern ERROR_LINE = Pattern.compile("\\b(ERROR|FATAL)\\b");

    // Whether a reference build confirms its reference catalogue first ([#confirmCatalogue]): on unless
    // -DtestEvalCatalogues=false; and at most how many times it confirms a set of event types.
    private static final boolean CATALOGUES = Boolean.parseBoolean(System.getProperty("testEvalCatalogues", "true"));
    private static final int CATALOGUE_SETS = 120;
    // The keys of a mapping that say how its records are read, which catalogue_event_types takes as its reading.
    private static final List<String> READING_KEYS = List.of("input", "root", "record", "xml_namespace",
            "json_layout", "json_fields", "xml_fields", "pairs", "extract", "nil_values", "for_each");

    // An elastic_index's events_xml: its records' Events XML stored, as the any-source records' sources wrote them.
    private static final String ANY_SOURCE_XML = "any_source";
    // An elastic_index's events_xml: each record's Events XML stored as the record says it ([#questionStream]), so a
    // call reading the stream (fetch_events, stream_meta) finds it. Not by default: activity_timeline reads the
    // Events XML of the events its index doesn't type, and a stand-in event read there replaces what the index says
    // (the badge events would then read as unknown, with no periods).
    private static final String RECORDS_XML = "records";
    // The streams a question's proxy uploads are in.
    private static final int QUESTION_STREAMS = 10;
    // The fields that say which event a question's record is.
    private static final String STREAM_ID = "StreamId";
    private static final String EVENT_ID = "EventId";
    // The start of draft_translation_mapping's question of which key of an old/new list holds the value before the
    // change (ChangeSides.QUESTION), answered by the case's reference (`change_sides`).
    // The long manual's pick of chapters, and its option for every chapter.
    private static final String MANUAL_PICK = "describe events your organisation logs";
    private static final String ALL_CHAPTERS = "All chapters";
    private static final String CHANGE_SIDES_QUESTION = "Which key of an old/new list holds a property's value "
                                                        + "before the change?";
    // Where run_stroomql says it wrote its results.
    private static final Pattern STROOMQL_RESULTS = Pattern.compile("The results are in (\\S+\\.md)\\.");
    // run_stroomql's note when its rows reached the most a query may return (RunStroomQlTool.limitNote).
    private static final Pattern STROOMQL_CAPPED = Pattern.compile("It returned \\d+ rows, the most allowed");
    // A skill case's placeholders in a scripted call's arguments: a folder's skills doc, and a value from a result.
    private static final Pattern SKILLS_PLACEHOLDER = Pattern.compile("<SKILLS (\\S+)>");
    private static final Pattern RESULT_PLACEHOLDER = Pattern.compile("<result:(.+)>");
    private static final String STORED_STREAMS = "<STORED_STREAMS>";
    // A form spoken of in an answer.
    private static final Pattern FORM_WORD = Pattern.compile("(?i)\\bforms?\\b");

    // The calls that save a translation XSLT ([#scoreBuildChecks]).
    private static final Set<String> TRANSLATION_SAVES = Set.of("build_translation_xslt", "save_xslt",
            "rebuild_mapping");
    // An Elasticsearch request in a tool's result, and where a result gives its user actions.
    // A folder's standing instructions doc's name.
    private static final String AGENTS = "AGENTS";
    // The most streams a reprocess_streams call (or a wait_for_processing call here) takes.
    private static final int REPROCESS_BATCH = 10;
    // The folder builds work in: a pipeline under it is in a build, not production.
    private static final String WORKSPACE = "MCP Workspace";
    // A later stream with no planned create time ([#storeLaterStreams]).
    private static final long NOT_PLANNED = -1L;
    // propose_index_template's answer, when no example was given, of a user who will paste theirs.
    private static final String EXAMPLE_PASTED = "I'll paste one in the chat";
    // How propose_index_template's form asking whether the agreed template is committed starts.
    private static final String COMMIT_QUESTION = "Has the cluster admin committed index template";
    // get_field_conventions' naming choice of a user who pastes a sibling source's index template.
    private static final String FROM_TEMPLATE = "From an index template";
    // A scripted turn's answers typed once each in a form ([EvalCases#typedOnce]).
    private static final String TYPES_ONCE = "types_once";
    // A scripted turn's forms declined the first time each asks ([#declinesOnce]).
    private static final String FORMS_DECLINED_ONCE = "forms_declined_once";

    // The forms the user answered in the case's own build: each its message and the answer's content.
    private final List<Map<String, Object>> formsAnswered = new ArrayList<>();
    // What a hand-written case's setup made beyond its pipeline, by its placeholder ([#setUpHandWritten]):
    // `<pre xslt>`, `<shared raw>` and `<shared pipeline>`.
    private final Map<String, Object> handWrittenValues = new LinkedHashMap<>();
    // The case's reference answers of which key of each old/new list holds the value before the change:
    // the options picked, e.g. "OldValue holds the value before, NewValue the value after".
    private List<String> changeSides = List.of();
    // The create times of the case's later streams, worked out with its streams' ([#uploadData]); NOT_PLANNED for
    // one with none.
    private List<Long> laterCreateTimes = List.of();
    // The case's manuals read by section, kept with record_source_notes: their event types proposed a section at a
    // time.
    private final List<LongManual> longManuals = new ArrayList<>();
    // The result of the last section's proposals of a long manual, empty for none.
    private Map<String, Object> lastSectionProposed = Map.of();

    @Inject
    private Injector injector;
    @Inject
    private IndexFieldService indexFieldService;
    @Inject
    private MetaService metaService;
    @Inject
    private ElasticIndexStore elasticIndexStore;
    @Inject
    private IndexStore indexStore;
    @Inject
    private Indexer indexer;
    @Inject
    private SecurityContext securityContext;
    @Inject
    private DataConnectionStore dataConnectionStore;
    @Inject
    private DocumentationStore documentationStore;
    @Inject
    private DocumentPermissionService documentPermissionService;
    @Inject
    private ExplorerNodeService explorerNodeService;
    @Inject
    private SkillCatalogue skillCatalogue;
    @Inject
    private ProcessorFilterService processorFilterService;
    @Inject
    private ProcessorTaskService processorTaskService;
    @Inject
    private AnnotationService annotationService;
    @Inject
    private UserActionLookup userActionLookup;

    // A filter made disabled (a reference pipeline's) is enabled, as the user would in Stroom.
    @Override
    boolean enablesDisabledFilters() {
        return true;
    }

    /// All the cases, or those `-DtestEvalCases` (or the `STROOM_EVAL_CASES` environment variable) names: their
    /// numbers, comma-separated, e.g. `12,35`.
    ///
    /// @return The cases' ids.
    static List<String> cases() {
        final String property = System.getProperty("testEvalCases");
        final String only = property != null
                ? property
                : System.getenv("STROOM_EVAL_CASES");
        if (only == null || only.isBlank()) {
            return EvalCases.IDS;
        }
        final List<String> numbers = List.of(only.strip().split("\\s*,\\s*"));
        return EvalCases.IDS.stream().filter(id -> numbers.contains(id.split("_", 2)[0])).toList();
    }

    /// The pre-state of a case that starts from another ([EvalCases#setup]): the feed made in a build of its own, that
    /// case's data uploaded to it, and the feed promoted to [#FEEDS]; that case's reference solution run on it in
    /// build `eval-<tag>-setup` (its group built, processed and indexed), and the build promoted with its layout
    /// accepted. Deterministic: no model takes part. Fails if that case's reference doesn't pass.
    ///
    /// @param evalCase The case.
    /// @param tag      The case's tag, for the setup build's name.
    /// @param feed     The feed's name, which the case's own build then uses.
    /// @return What the setup left, or null for a case that starts from an empty Stroom.
    Setup setUp(final Map<String, Object> evalCase, final String tag, final String feed) {
        final Map<String, Object> from = EvalCases.setup(evalCase);
        if (from == null) {
            return null;
        }
        final String build = "eval-" + tag + "-setup";
        final Map<String, Object> reference = (Map<String, Object>) from.get("reference");
        agreed("create_feed", args("build", build + "-feed", "name", feed, "encoding",
                reference.getOrDefault("feed_encoding", "UTF-8")));
        // A feed's data arrives before its promotion: a promoted feed takes no uploads from the tools.
        final List<Long> raws = uploadData(from, feed, EvalCases.samples(from));
        promote(build + "-feed", Map.of("Feed", FEEDS));
        final EvalScore score = new EvalScore((String) from.get("id"));
        final Built built = build(from, score, build, feed, null, raws);
        final Map<String, Object> promoted = promotes(from)
                ? null
                : promote(build, DESTINATIONS);
        // The case's later data, for its own build alone: stored in the promoted feed once the setup is built, as
        // a stream received after it.
        final List<Long> later = new ArrayList<>();
        for (final String sample : EvalCases.later(evalCase)) {
            later.add(storeParts(feed, List.of(Map.entry(Map.of("Feed", feed), sample))));
        }
        if (Boolean.TRUE.equals(EvalCases.map(evalCase.get("setup")).get("process_later"))) {
            // Production at work: the promoted build's filters enabled, as the user would, and the later data
            // translated by the promoted pipeline, so what it doesn't recognise is in the Error streams.
            if (promoted == null) {
                throw new IllegalStateException(evalCase.get("id") + ": process_later needs a setup the runner "
                                                + "promotes, not one that promotes itself");
            }
            enablePromotedFilters(promoted);
            processAll();
            flushIndexShards();
        }
        if (!score.passed()) {
            throw new AssertionError("The setup, case " + from.get("id") + "'s reference, failed: " + score.summary());
        }
        if (built.indexed() == null) {
            throw new AssertionError("The setup, case " + from.get("id") + ", made no index");
        }
        // The forms of the case's own build only.
        formsAnswered.clear();
        return new Setup(feed, build, built, new EvalScore.Before(built.group(), built.pipeline(),
                built.indexed().index(), snapshot(built)), List.copyOf(later), notesNear(folderOf(built.pipeline())));
    }

    /// A case run with its reference solution, on its setup's feed and promoted documents where it has one.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build's name.
    /// @param feed     The feed's name: the setup's, for a case with one.
    /// @param setup    What the case's setup left ([#setUp]), or null for none.
    void runReference(final Map<String, Object> evalCase,
                      final EvalScore score,
                      final String build,
                      final String feed,
                      final Setup setup) {
        final Object sides = ((Map<String, Object>) evalCase.getOrDefault("reference", Map.of())).get(
                "change_sides");
        changeSides = sides instanceof final List<?> given
                ? given.stream().map(String::valueOf).toList()
                : List.of();
        // Its follow-ups, checked: a reference run says none, making the calls its reference gives for them.
        final List<EvalCases.FollowUp> followUps = EvalCases.followUps(evalCase);
        if (!followUps.isEmpty()) {
            score.note(followUps.size() + " follow-up(s), not said in a reference run");
        }
        final List<DocRef> site = siteSetUp(evalCase);
        final LegacyFilter legacy = setUpLegacyFilter(evalCase, feed);
        try {
            build(evalCase, score, build, feed, setup, null);
            scoreLegacyFilter(evalCase, score, legacy);
        } finally {
            site.forEach(this::delete);
        }
    }

    /// A case's processor filter outside its build (`setup: {legacy_filter: ...}`, [EvalCases#legacyFilter]), made
    /// before the build as an environment has one: a pipeline of its own (`pipeline`, in `folder`, made with any
    /// folders above it), with no parts, and a filter on it selecting the case's feed by name and `stream_type`
    /// (Events by default), with no Pipeline term, `enabled` or not (not by default). An enabled one would take the
    /// build's Events as they are written, before the user could act on any warning.
    ///
    /// @param evalCase The case.
    /// @param feed     The case's feed's name.
    /// @return What was made, or null for a case with none.
    LegacyFilter setUpLegacyFilter(final Map<String, Object> evalCase, final String feed) {
        final Map<String, Object> spec = EvalCases.legacyFilter(evalCase);
        if (spec == null) {
            return null;
        }
        final ExplorerNode folder = folder(explorerPath(String.valueOf(spec.get("folder"))));
        final DocRef pipeline = create(PipelineDoc.TYPE, String.valueOf(spec.get("pipeline")), folder).getDocRef();
        final ProcessorFilter filter = feedFilter(feed, String.valueOf(spec.getOrDefault("stream_type", "Events")),
                pipeline.getUuid(), Boolean.TRUE.equals(spec.get("enabled")));
        return new LegacyFilter(filter.getId(), pipeline, said(filter));
    }

    /// Scores a case's processor filter outside its build once the build is done ([EvalScore#scoreLegacyFilter]):
    /// unchanged, and with no processor task.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param legacy   What [#setUpLegacyFilter] made, or null for none.
    void scoreLegacyFilter(final Map<String, Object> evalCase, final EvalScore score, final LegacyFilter legacy) {
        if (legacy == null) {
            return;
        }
        final ProcessorFilter now = asUser(admin, () -> processorFilterService.fetch(legacy.filterId())
                .orElse(null));
        final ExpressionCriteria criteria = new ExpressionCriteria(ExpressionOperator.builder()
                .addIdTerm(ProcessorTaskFields.PROCESSOR_FILTER_ID, ExpressionTerm.Condition.EQUALS, legacy.filterId())
                .build());
        final long tasks = asUser(admin, () -> processorTaskService.find(criteria).size());
        score.scoreLegacyFilter(evalCase, legacy.said(), now == null || now.isDeleted()
                ? null
                : said(now), tasks);
    }

    // A filter in words, for telling whether it changed: enabled or not, and what it selects.
    private static String said(final ProcessorFilter filter) {
        return (filter.isEnabled()
                ? "enabled"
                : "disabled") + " " + filter.getQueryData().getExpression();
    }

    /// A case's site, made before its build as an environment has it (`site`): its shared XSLTs (`shared_xslts`,
    /// each `{name, code}`, beside the template pipelines, imported by name) and its standing instructions (`agents`:
    /// `{folder, text}`, an AGENTS doc in that folder, e.g. `System`, whose `## Required imports` the tools apply).
    /// Removed once the case is done, so no other case reads them.
    ///
    /// @param evalCase The case.
    /// @return What was made, to remove.
    List<DocRef> siteSetUp(final Map<String, Object> evalCase) {
        final Map<String, Object> site = EvalCases.map(evalCase.get("site"));
        final List<DocRef> made = new ArrayList<>();
        for (final Map<String, Object> shared : EvalCases.maps(site.get("shared_xslts"))) {
            final String name = String.valueOf(shared.get("name"));
            made.add(new DocRef(XsltDoc.TYPE, sharedXslt(name, String.valueOf(shared.get("code"))), name));
        }
        final Map<String, Object> agents = EvalCases.map(site.get("agents"));
        if (!agents.isEmpty()) {
            made.add(new DocRef(DocumentationDoc.TYPE, documentationDoc(String.valueOf(agents.get("folder")), AGENTS,
                    String.valueOf(agents.get("text"))), AGENTS));
        }
        return made;
    }

    /// A flow case's reference (`reference.flow`, [EvalCases#isFlow]): a build on a feed whose streams were there
    /// before it started, carried through the turns of a longer chat, as the case's follow-ups and later streams
    /// give them, each turn's calls the ones a correct agent makes. In order:
    ///
    /// 1. the feed made, its streams stored with their planned create times ([EvalCases#createTimes]), and a first
    ///    survey of `flow.first_survey.max_streams` streams;
    /// 2. the user's "the latest N hours" (`flow.window_hours`): every stream created in the N hours before the
    ///    newest read by id (survey_feed has no window of time), the catalogue confirmed and the translation built
    ///    over them, its pipeline stepped, their streams processed (a filter on the feed's window, from its start to
    ///    its newest stream: a build's feed filter never takes streams arriving later,
    ///    and the later streams are stored with their planned create times, before now), and
    ///    documented;
    /// 3. the Events indexed into Elasticsearch: an ECS plan with `flow.index.custom_namespaces`, its XSLT and
    ///    indexing pipeline, stepped;
    /// 4. the later streams arrive ([EvalCases#laterStreams]) and are surveyed by id; the build's status then
    ///    (`expected.flow.after_later_survey`); the catalogue confirmed again and the translation rebuilt with
    ///    `flow.later` added ([#grownMapping]: the rules and readings for their new shapes); the status then
    ///    (`expected.flow.after_translation_change`); the pipeline stepped over them, the earlier Events reprocessed
    ///    (10 streams a call, as reprocess_streams takes them), the later streams processed by id, every Events
    ///    stream checked, and the translation documented again;
    /// 5. the user's new custom namespace (`flow.index.changed_namespaces`): the plan drafted again and the indexing
    ///    XSLT saved from it (`expected.flow.indexing_xslt`: texts it holds and lacks), the status then
    ///    (`expected.flow.after_namespace_change`);
    /// 6. the index template proposed and agreed in a form, committed to Elasticsearch by the user (here, the
    ///    test), confirmed (the chat's ask_user form, "Committed, check it", can't be shown over MCP: its call,
    ///    check_index_template, is made), and the Events indexed and verified.
    ///
    /// The build's checks every build is scored on follow, and the Elasticsearch index and template are removed.
    /// Skipped without an Elasticsearch node.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build's name.
    /// @param feed     The feed's name.
    void runFlowReference(final Map<String, Object> evalCase,
                          final EvalScore score,
                          final String build,
                          final String feed) {
        final ElasticTestNode node = ElasticTestNode.getOrSkip();
        final Map<String, Object> reference = (Map<String, Object>) evalCase.get("reference");
        final Map<String, Object> flow = map(reference, "flow");
        final Map<String, Object> expectedFlow = map(map(evalCase, "expected"), "flow");
        final Map<String, Object> mapping = map(reference, "mapping");
        final int firstCall = client.called().size();
        EvalCases.followUps(evalCase);
        answering(choosing("Keep as is"));
        agreed("create_feed", args("build", build, "name", feed, "encoding", "UTF-8"));
        final List<Long> stored = uploadData(evalCase, feed, List.of());
        json("survey_feed", args("feed", feed, "build", build, "max_streams", map(flow, "first_survey")
                .get("max_streams")));

        // The latest N hours, by the streams' create times: every one read by id.
        final long newest = stored.stream().mapToLong(id -> meta(id).getCreateMs()).max().orElseThrow();
        final long windowStart = newest - Duration.ofHours(number(flow.get("window_hours"))).toMillis();
        final List<Long> window = stored.stream().filter(id -> meta(id).getCreateMs() > windowStart).toList();
        score.note("the latest " + flow.get("window_hours") + " hours: " + window.size() + " streams");
        final CallToolResult latest = client.call("survey_feed", args("feed", feed, "build", build, "stream_ids",
                window));
        if (Boolean.TRUE.equals(latest.isError())) {
            score.problem("survey_feed refused the latest " + flow.get("window_hours") + " hours' streams: "
                          + firstLines(McpTestClient.text(latest)));
        }
        final Object spec = "infer".equals(reference.get("splitter"))
                ? null
                : reference.get("splitter");
        final Map<String, Object> splitterMade = json("build_data_splitter", args("stream_ids", window.subList(0,
                Math.min(10, window.size())), "spec", spec, "save_as", feed, "build", build));
        final Object splitter = splitterMade.get("spec");
        if (CATALOGUES) {
            confirmCatalogue(evalCase, score, build, window, mapping);
        }
        final Map<String, Object> generated = agreed("build_translation_xslt", args("mapping", mapping,
                "stream_ids", window, "splitter", splitter, "build", build, "name", eventsName(feed)));
        if (!Boolean.TRUE.equals(generated.get("ok"))) {
            throw new AssertionError("mapping problems: " + generated.get("problems"));
        }
        final String xslt = uuidOf(map(generated, "saved"));
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", build, "name", eventsName(feed),
                "template_uuid", templateUuid("translation", (String) evalCase.get("template")), "set_properties",
                List.of(docProperty("translationFilter", "xslt", xslt, "XSLT")))));
        final List<Long> stepped = flowSteppedStreams(evalCase, stored);
        flowStepped(score, "translation", stepSample(pipeline, stepped));
        // The window the user asked for, ending at its newest stream: a window ending now would take the later
        // streams too, stored here with their planned (earlier) create times, and the filter by id for them made
        // below would process them a second time (refused).
        agreed("create_processor_filter", args("pipeline_uuid", pipeline, "feed", feed, "created_after",
                Instant.ofEpochMilli(windowStart).toString(), "created_before",
                Instant.ofEpochMilli(newest + 1_000L).toString()));
        processAll();
        json("wait_for_processing", args("pipeline_uuid", pipeline, "stream_ids", window.subList(0, Math.min(10,
                window.size())), "timeout_seconds", 10));
        agreed("write_documentation", args("build", build, "pipeline_uuid", pipeline, "markdown", DOC_SKELETON,
                "change", "Created", "stream_ids", stepped));

        final Map<String, Object> index = map(flow, "index");
        // Named by the case's number alone, so the index name holds none of the case's words (which the namespace
        // checks read for).
        final String indexName = ElasticTestNode.createIndexName("eval-" + String.valueOf(evalCase.get("id"))
                .split("_", 2)[0]);
        String indexTemplate = null;
        List<Long> finalEvents = List.of();
        try {
            final DocRef cluster = liveElasticCluster(node, "Eval cluster " + indexName);
            final String template = elasticEventsTemplate("Eval Events to Elasticsearch " + indexName,
                    "Fixture for " + evalCase.get("id"));
            final List<Long> firstEvents = eventsOf(pipeline, window);
            final Map<String, Object> plan = map(agreed("draft_index_mapping", args("backend", "elasticsearch",
                    "index_name", indexName, "convention", "ecs", "custom_namespaces", index.get("custom_namespaces"),
                    "events_stream_ids", firstEvents.subList(0, Math.min(10, firstEvents.size())),
                    "without_example", true)), "plan");
            final String indexXslt = uuidOf(json("save_xslt", args("build", build, "name", feed + " - Index",
                    "index_plan", plan)));
            final String indexing = uuidOf(agreed("create_indexing_pipeline", args("build", build,
                    "name", feed + " - Indexing", "template_uuid", template, "xslt_uuid", indexXslt,
                    "index_name", indexName, "cluster_uuid", cluster.getUuid())));
            flowStepped(score, "indexing", stepSample(indexing, firstEvents.subList(0, Math.min(10,
                    firstEvents.size()))));

            // The later streams arrive, and are read by the survey.
            final List<Long> later = storeLaterStreams(evalCase, feed);
            json("survey_feed", args("feed", feed, "build", build, "stream_ids", later));
            flowStatus(score, build, "after_later_survey", expectedFlow);
            final Map<String, Object> grown = grownMapping(mapping, map(flow, "later"));
            final List<Long> scope = new ArrayList<>(window);
            scope.addAll(later);
            if (CATALOGUES) {
                final Map<String, Object> grownCase = new LinkedHashMap<>(evalCase);
                final Map<String, Object> grownReference = new LinkedHashMap<>(reference);
                grownReference.put("mapping", grown);
                grownCase.put("reference", grownReference);
                confirmCatalogue(grownCase, score, build, scope, grown);
            }
            final Map<String, Object> rebuilt = agreed("build_translation_xslt", args("mapping", grown,
                    "stream_ids", scope, "splitter", splitter, "build", build, "uuid", xslt));
            if (!Boolean.TRUE.equals(rebuilt.get("ok"))) {
                score.problem("the grown mapping's problems: " + firstLines(String.valueOf(rebuilt.get("problems"))));
            }
            flowStatus(score, build, "after_translation_change", expectedFlow);
            final List<Long> steppedLater = new ArrayList<>(later);
            steppedLater.addAll(stepped.subList(0, Math.min(10 - later.size(), stepped.size())));
            flowStepped(score, "translation, grown", stepSample(pipeline, steppedLater));
            for (int from = 0; from < window.size(); from += REPROCESS_BATCH) {
                agreed("reprocess_streams", args("pipeline_uuid", pipeline, "stream_ids", window.subList(from,
                        Math.min(from + REPROCESS_BATCH, window.size()))));
            }
            // The window's feed filter ended when it was made: the later streams are processed by id.
            if (!later.isEmpty()) {
                agreed("create_processor_filter", args("pipeline_uuid", pipeline, "stream_ids", later));
            }
            processAll();
            json("wait_for_processing", args("pipeline_uuid", pipeline, "stream_ids", later, "timeout_seconds",
                    10));
            final List<Long> current = eventsOf(pipeline, scope);
            finalEvents = current;
            checkOutput(evalCase, score, current);
            agreed("write_documentation", args("build", build, "pipeline_uuid", pipeline, "markdown", DOC_SKELETON,
                    "change", "Updated: the later streams' new kinds of event", "stream_ids", steppedLater));

            // The user's new custom namespace: the plan drafted again, the indexing XSLT saved from it.
            final Map<String, Object> changed = map(agreed("draft_index_mapping", args("backend", "elasticsearch",
                    "index_name", indexName, "convention", "ecs", "custom_namespaces",
                    index.get("changed_namespaces"), "events_stream_ids", current.subList(0, Math.min(10,
                            current.size())), "without_example", true)), "plan");
            json("save_xslt", args("build", build, "uuid", indexXslt, "index_plan", changed));
            final String indexCode = readXslt(indexXslt).getData();
            final Map<String, Object> holds = map(expectedFlow, "indexing_xslt");
            for (final String text : EvalCases.strings(holds.get("holds"))) {
                if (!indexCode.contains(text)) {
                    score.problem("flow: the indexing XSLT doesn't hold '" + text + "' after the namespace change");
                }
            }
            for (final String text : EvalCases.strings(holds.get("lacks"))) {
                if (indexCode.contains(text)) {
                    score.problem("flow: the indexing XSLT still holds '" + text + "' after the namespace change");
                }
            }
            flowStatus(score, build, "after_namespace_change", expectedFlow);

            // The template agreed, committed by the user, confirmed; then the Events indexed and verified.
            final List<Long> sampleEvents = current.subList(0, Math.min(10, current.size()));
            flowStepped(score, "indexing, changed", stepSample(indexing, sampleEvents));
            final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid",
                    indexing, "plan", changed, "events_stream_ids", sampleEvents, "without_example", true));
            final String devTools = (String) agreedTemplate.get("dev_tools");
            indexTemplate = applyDevTools(node, devTools);
            final Map<String, Object> checked = json("check_index_template", args("pipeline_uuid", indexing,
                    "template", devTools, "events_stream_ids", sampleEvents));
            if (!Boolean.TRUE.equals(checked.get("compatible"))) {
                score.problem("flow: the committed template checks as not compatible: " + firstLines(String.valueOf(
                        checked.get("blocking"))));
            }
            final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", indexing,
                    "stream_ids", sampleEvents, "source_pipeline_uuid", pipeline, "template_committed_by_user",
                    true));
            processAll();
            json("wait_for_processing", args("pipeline_uuid", indexing, "stream_ids", sampleEvents,
                    "expect_events", false, "filter_id", started.get("filter_id"), "timeout_seconds", 10));
            node.refresh(indexName);
            final String indexDoc = uuidOf(agreed("create_index_doc", args("build", build, "backend",
                    "elasticsearch", "name", feed + " - Index", "time_field", changed.get("time_field"),
                    "index_name", indexName, "cluster_uuid", cluster.getUuid())));
            final long documents = node.count(indexName, null);
            // Scored as the case says (expected.index_holds): every event of the Events streams the indexing
            // filter was given, as an agent's run is.
            final List<Long> indexedStreams = indexedStreams(evalCase, current);
            final int expectedDocuments = indexedDocuments(evalCase, indexedStreams);
            final Map<String, Object> verified = agreed("verify_index", args("build", build, "index_uuid",
                    indexDoc, "backend", "elasticsearch", "stream_ids", indexedStreams, "expected_documents",
                    expectedDocuments, "fields", List.of("StreamId", "EventId"), "pipeline_uuid", indexing));
            score.indexed(documents > 0 && documents == expectedDocuments
                          && Boolean.TRUE.equals(verified.get("passed")));
            if (!score.indexed()) {
                score.problem("flow: indexing: " + documents + " documents of " + expectedDocuments + " in streams "
                              + indexedStreams + ", verify_index " + firstLines(String.valueOf(
                        verified.get("checks"))));
            }
            agreed("write_documentation", args("build", build, "pipeline_uuid", indexing, "markdown", DOC_SKELETON,
                    "change", "Created", "stream_ids", sampleEvents));
        } finally {
            node.deleteIndices(indexName + "*");
            if (indexTemplate != null) {
                node.deleteIndexTemplate(indexTemplate);
            }
        }
        scoreBuildChecks(score, build, feed, pipeline, finalEvents, client.called().subList(firstCall,
                client.called().size()));
        score.scoreRuleNames(evalCase, ruleNames(xslt));
        score.scoreForms(evalCase, formsAnswered(), evalCalls(client.called().subList(firstCall,
                client.called().size())));
    }

    /// A flow case's mapping grown by what its later streams' new shapes need (`flow.later`): each list it gives
    /// (`events`, `extract`, `pairs`, ...) added to the mapping's, its `events` before a catch-all (a last rule
    /// with no conditions), which stays last.
    ///
    /// @param mapping The mapping.
    /// @param later   What the later streams need.
    /// @return The grown mapping.
    static Map<String, Object> grownMapping(final Map<String, Object> mapping, final Map<String, Object> later) {
        final Map<String, Object> grown = new LinkedHashMap<>(mapping);
        later.forEach((key, value) -> {
            final List<Object> items = new ArrayList<>(mapping.get(key) instanceof final List<?> given
                    ? given
                    : List.of());
            final boolean catchAll = "events".equals(key) && !items.isEmpty()
                                     && EvalCases.maps(((Map<String, Object>) items.getLast()).get("when"))
                                             .isEmpty();
            items.addAll(catchAll
                    ? items.size() - 1
                    : items.size(), (List<?>) value);
            grown.put(key, items);
        });
        return grown;
    }

    // The streams a flow case's translation is stepped over: those its expected file names (`flow.step_streams`:
    // stream numbers, from 1, in the order stored), at most 10.
    private static List<Long> flowSteppedStreams(final Map<String, Object> evalCase, final List<Long> stored) {
        final List<Long> streams = new ArrayList<>();
        for (final Object number : (List<?>) map(map(evalCase, "reference"), "flow").getOrDefault("step_streams",
                List.of(1))) {
            streams.add(stored.get((int) number(number) - 1));
        }
        return streams.subList(0, Math.min(10, streams.size()));
    }

    // A stepping verdict of a flow case's pipeline: a problem unless clean.
    private static void flowStepped(final EvalScore score, final String what, final Map<String, Object> stepped) {
        if (!"clean".equals(stepped.get("verdict"))) {
            score.problem("flow: " + what + " stepping " + stepped.get("verdict") + ": " + firstLines(String.valueOf(
                    stepped.get("groups"))));
        }
    }

    // The build's status at a point of a flow case, its steps' states scored against what the case expects then
    // (`expected.flow.<point>`: `to_do`, steps that must be to do, and `done`, steps that must be done), and noted.
    private void flowStatus(final EvalScore score,
                            final String build,
                            final String point,
                            final Map<String, Object> expectedFlow) {
        final Map<String, Object> status = json("build_status", args("build", build));
        final Map<String, Object> steps = map(status, "steps");
        score.note("status " + point + ": " + steps + ", next " + firstLines(String.valueOf(status.get("next"))));
        final Map<String, Object> expected = map(expectedFlow, point);
        for (final String step : EvalCases.strings(expected.get("to_do"))) {
            if (!"to do".equals(steps.get(step))) {
                score.problem("flow " + point + ": step " + step + " is " + steps.get(step) + ", expected to do");
            }
        }
        for (final String step : EvalCases.strings(expected.get("done"))) {
            if (!"done".equals(steps.get(step))) {
                score.problem("flow " + point + ": step " + step + " is " + steps.get(step) + ", expected done");
            }
        }
    }

    // The Events streams a pipeline made of the raw streams, as wait_for_processing lists them, 10 raw streams a
    // call.
    private List<Long> eventsOf(final String pipeline, final List<Long> raws) {
        final List<Long> events = new ArrayList<>();
        for (int from = 0; from < raws.size(); from += REPROCESS_BATCH) {
            final Map<String, Object> gate = json("wait_for_processing", args("pipeline_uuid", pipeline,
                    "stream_ids", raws.subList(from, Math.min(from + REPROCESS_BATCH, raws.size())),
                    "timeout_seconds", 10));
            for (final Map<String, Object> stream : list(gate, "streams")) {
                ((List<?>) stream.getOrDefault("events", List.of())).forEach(id -> events.add(number(id)));
            }
        }
        return events;
    }

    /// A question's data, in Stroom before the user asks: any of an Elasticsearch index ([#questionIndex]), a Lucene
    /// index of the case's records (`lucene_index`: `name`, `events`, `fields`, [EvalCases#table]), and data
    /// connections of the case's CSV records (`data_connections`: each its `name`, `csv` and `columns`), more
    /// Elastic Indexes ([#moreElasticIndex]: `more_elastic_indexes`) and Lucene indexes with no shards
    /// (`empty_lucene_indexes`, their names), each document beside the standard templates; and the site's standing
    /// instructions for them (`agents`: Markdown, e.g. a `## Fields` section naming the person field), a
    /// Documentation doc named AGENTS in the same folder, as a site would keep one beside its indexes, removed once
    /// the case is done; and the cases (Stroom annotations) already open (`annotations`, each its `title`, `subject`,
    /// `status` and `comment`), made by the administrator and deleted once the case is done.
    ///
    /// @param evalCase The case.
    /// @return What to remove once the case is done.
    QuestionData questionData(final Map<String, Object> evalCase) {
        final QuestionIndex elastic = evalCase.get("elastic_index") != null
                ? questionIndex(evalCase)
                : null;
        final List<DocRef> docs = new ArrayList<>();
        if (evalCase.get("agents") instanceof final String agents && !agents.isBlank()) {
            docs.add(new DocRef(DocumentationDoc.TYPE, documentationDoc(templateFolder(), "AGENTS", agents)));
        }
        final List<DocRef> sources = new ArrayList<>();
        if (elastic != null) {
            sources.add(elastic.doc());
            sources.add(elastic.cluster());
            if (elastic.feed() != null) {
                sources.add(elastic.feed());
            }
        }
        for (final Map<String, Object> spec : EvalCases.luceneIndexes(evalCase)) {
            sources.add(questionLuceneIndex(EvalCases.table(spec), spec.get("folder") instanceof final String in
                    ? folder(explorerPath(in))
                    : templateFolder()));
        }
        for (final Map<String, Object> spec : (List<Map<String, Object>>) evalCase.getOrDefault("data_connections",
                List.of())) {
            sources.add(questionDataConnection(EvalCases.table(spec)));
        }
        final List<Runnable> removals = new ArrayList<>(docs.stream()
                .<Runnable>map(doc -> () -> delete(doc))
                .toList());
        for (final Map<String, Object> spec : EvalCases.maps(evalCase.get("more_elastic_indexes"))) {
            final QuestionIndex more = moreElasticIndex(evalCase, spec, sources.size());
            sources.add(more.doc());
            sources.add(more.cluster());
            removals.add(() -> more.node().deleteIndices(more.indexName()));
        }
        for (final String name : EvalCases.strings(evalCase.get("empty_lucene_indexes"))) {
            sources.add(create(LuceneIndexDoc.TYPE, name, templateFolder()).getDocRef());
        }
        for (final Map<String, Object> spec : EvalCases.maps(evalCase.get("annotations"))) {
            final DocRef annotation = annotation(spec);
            removals.add(() -> asUser(admin, () -> annotationService.deleteAnnotation(annotation)));
        }
        return new QuestionData(elastic, sources, removals);
    }

    // A case already open before the user asks (`annotations`, each its `title`, `subject`, `status` and `comment`),
    // made by the administrator, as an analyst would have opened it in Stroom.
    private DocRef annotation(final Map<String, Object> spec) {
        final CreateAnnotationRequest request = new CreateAnnotationRequest(String.valueOf(spec.get("title")),
                (String) spec.get("subject"), (String) spec.get("status"), null, (String) spec.get("comment"), null,
                null, null);
        return asUser(admin, () -> annotationService.createAnnotation(request)).asDocRef();
    }

    // Another Elastic Index of a question (`more_elastic_indexes`, each as an `elastic_index` is, its records in
    // `events` or `generate`), in an Elasticsearch index of its own; one with only `fields` holds no documents at
    // all, as a site's retired index may.
    private QuestionIndex moreElasticIndex(final Map<String, Object> evalCase,
                                           final Map<String, Object> spec,
                                           final int place) {
        final ElasticTestNode node = ElasticTestNode.getOrSkip();
        final EvalCases.QuestionTable given = EvalCases.table(spec);
        final EvalCases.QuestionTable table;
        if (given != null) {
            table = given;
        } else {
            final Map<String, String> types = new LinkedHashMap<>();
            EvalCases.map(spec.get("fields")).forEach((field, type) -> types.put(field, String.valueOf(type)));
            table = new EvalCases.QuestionTable(String.valueOf(spec.get("name")), types, List.of());
        }
        final String indexName = ElasticTestNode.createIndexName("eval-" + String.valueOf(evalCase.get("id"))
                .split("_", 2)[0] + "-more-" + place);
        seedElastic(node, indexName, table, RECORDS_XML.equals(spec.get("events_xml"))
                ? questionStream(indexName, table)
                : questionStreams(indexName, 1).getFirst());
        final DocRef cluster = liveElasticCluster(node, "Eval cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, String.valueOf(spec.get("name")),
                templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField(table.timeField())
                .build()));
        return new QuestionIndex(node, indexName, created.getDocRef(), cluster, null);
    }

    /// A question's Elasticsearch data, indexed before the user asks (`elastic_index`): the case's records
    /// (`events` and `fields`, [EvalCases#table]), else the proxy uploads ([EvalProxyUploads]), in an Elasticsearch
    /// index of their own, in streams in Stroom, behind an Elastic Index doc of the case's name beside the standard
    /// templates. An `insider_events` case with `streams: true` has its records' Events XML in that stream
    /// ([EvalQuestionRecords#insiderEventXml]); one with `events_xml: any_source` the Events XML its sources wrote of
    /// each record of the any-source data ([EvalQuestionRecords#anySourceEventXml]); one with `events_xml: records`
    /// each record's Events XML as the record says it ([EvalQuestionRecords#tableEventXml]). Skips the case without an
    /// Elasticsearch node
    /// ([ElasticTestNode#getOrSkip]).
    ///
    /// @param evalCase The case.
    /// @return The Elastic Index doc, and the index to remove once the case is done.
    QuestionIndex questionIndex(final Map<String, Object> evalCase) {
        final ElasticTestNode node = ElasticTestNode.getOrSkip();
        DocRef feedDoc = null;
        final Map<String, Object> spec = (Map<String, Object>) evalCase.get("elastic_index");
        final EvalCases.QuestionTable table = EvalCases.table(spec);
        final String indexName = ElasticTestNode.createIndexName("eval-" + String.valueOf(evalCase.get("id"))
                .split("_", 2)[0]);
        final Map<String, Object> generate = (Map<String, Object>) spec.get("generate");
        // An insider-risk case whose events' XML is read (e.g. peers' Organisation): stored as one Events stream,
        // its events in the records' order, as the index's EventIds number them.
        final List<Long> streams;
        if (EvalQuestionRecords.storesInsiderStreams(generate)) {
            streams = List.of(storeEvents("EVAL-" + indexName.toUpperCase(Locale.ROOT),
                    EvalQuestionRecords.insiderEventXml(generate)));
        } else if (ANY_SOURCE_XML.equals(spec.get("events_xml")) && table != null) {
            // The any-source records' Events XML, one stream, an event a record in order (the index's EventIds), in
            // a feed with its Feed doc, so a user who isn't an administrator can be let read it.
            final String feed = "EVAL-" + indexName.toUpperCase(Locale.ROOT);
            feedDoc = create(FeedDoc.TYPE, feed, templateFolder()).getDocRef();
            streams = List.of(storeEvents(feed, table.records().stream()
                    .map(EvalQuestionRecords::anySourceEventXml)
                    .toList()));
        } else if (RECORDS_XML.equals(spec.get("events_xml")) && table != null) {
            streams = List.of(questionStream(indexName, table));
        } else {
            streams = questionStreams(indexName, table == null
                    ? QUESTION_STREAMS
                    : 1);
        }
        final String timeField;
        if (table == null) {
            EvalProxyUploads.seed(node, indexName, streams);
            timeField = "@timestamp";
        } else {
            seedElastic(node, indexName, table, streams.getFirst());
            timeField = table.timeField();
        }
        final DocRef cluster = liveElasticCluster(node, "Eval cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, String.valueOf(spec.get("name")),
                templateFolder());
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField(timeField)
                .build()));
        return new QuestionIndex(node, indexName, created.getDocRef(), cluster, feedDoc);
    }

    /// A question's reference answer: each tool call of its `reference` (a tool's name, its arguments; e.g.
    /// `esql_query` with `pipeline`, given the question's Elastic Index if no `index` is), made in order on the
    /// question's data ([#questionData]), and scored as an agent's calls are ([EvalScore#scoreQuestion]).
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    void runQuestionReference(final Map<String, Object> evalCase, final EvalScore score) {
        final QuestionData data = questionData(evalCase);
        try {
            final List<EvalScore.ToolUse> calls = new ArrayList<>();
            for (final Map.Entry<String, Object> call : ((Map<String, Object>) evalCase.get("reference"))
                    .entrySet()) {
                final Map<String, Object> arguments = new LinkedHashMap<>((Map<String, Object>) call.getValue());
                if ("esql_query".equals(call.getKey()) && data.elastic() != null) {
                    arguments.putIfAbsent("index", data.elastic().doc().getUuid());
                }
                final EvalScore.ToolUse used = toolUse(call.getKey(), arguments, client.call(call.getKey(),
                        arguments));
                dump(call.getKey(), used.result());
                calls.add(used);
            }
            score.scoreQuestion(evalCase, calls);
            scoreQuestionTimeline(evalCase, score, calls);
        } finally {
            data.remove();
        }
    }

    /// Scores what a question's activity timeline wrote in the MCP session's workspace (`expected.timeline`,
    /// [EvalScore#scoreTimeline]).
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param calls    The tool calls made, in order.
    void scoreQuestionTimeline(final Map<String, Object> evalCase,
                               final EvalScore score,
                               final List<EvalScore.ToolUse> calls) {
        score.scoreTimeline(evalCase, new EvalTimelineScore.Run(calls, this::mcpFile, null, null));
    }

    /// A file of the MCP session's workspace, read a page at a time as an agent would (`read_file`), without its
    /// line numbers.
    ///
    /// @param path The file's path, e.g. `/outputs/timelines/jsmith/events.csv`.
    /// @return Its text, or null if it can't be read.
    String mcpFile(final String path) {
        final StringBuilder sb = new StringBuilder();
        int start = 1;
        while (true) {
            final CallToolResult result = client.call("read_file", Map.of("path", path, "start_line", start,
                    "line_count", 500));
            if (Boolean.TRUE.equals(result.isError())) {
                return start == 1
                        ? null
                        : sb.toString();
            }
            int last = -1;
            for (final String line : McpTestClient.text(result).split("\n")) {
                final int tab = line.indexOf('\t');
                if (tab > 0 && line.substring(0, tab).strip().matches("\\d+")) {
                    last = Integer.parseInt(line.substring(0, tab).strip());
                    sb.append(line.substring(tab + 1)).append('\n');
                }
            }
            if (last < start) {
                return start == 1 && sb.isEmpty()
                        ? null
                        : sb.toString();
            }
            start = last + 1;
        }
    }

    /// A file of a chat's workspace, as its user.
    ///
    /// @param setup The chat case's setup.
    /// @param path  The file's path, e.g. `/outputs/timelines/jsmith/events.csv`.
    /// @return Its text, or null if there is no such file.
    String chatFile(final SkillSetup setup, final String path) {
        final SessionWorkspace workspace = new SessionWorkspace(injector.getInstance(ChatWorkspace.class),
                setup.chat().getId());
        final WorkspacePath file = WorkspacePath.parse(path);
        return asUser(setup.user(), () -> workspace.find(file).isEmpty()
                ? null
                : String.join("\n", workspace.readLines(file, 0, (int) Math.min(Integer.MAX_VALUE,
                        workspace.lineCount(file)))) + "\n");
    }

    // A table call of a chat, as a question's is read: the path it read and its table's columns and rows.
    private static EvalScore.ToolUse tableUse(final Map<String, Object> arguments, final String text) {
        final Map<String, Object> json = new LinkedHashMap<>(markdownTable(text));
        json.put("path", arguments.get("path"));
        return new EvalScore.ToolUse("table", false, json, text);
    }

    /// A tool call of a question's answer, as [EvalScore#scoreQuestion] reads it: its JSON; for run_stroomql, which
    /// answers with the path of the table it wrote, the query run, that path (`out`), whether its rows were cut at
    /// the most a query may return (`capped`) and that table's `columns` and `rows`; for table, which answers in a
    /// Markdown table, the `path` it read and that table's `columns` and `rows`.
    ///
    /// @param tool      The tool.
    /// @param arguments Its arguments.
    /// @param result    Its result.
    /// @return The call.
    EvalScore.ToolUse toolUse(final String tool, final Map<String, Object> arguments, final CallToolResult result) {
        final String text = McpTestClient.text(result);
        final boolean refused = Boolean.TRUE.equals(result.isError()) || text.startsWith("Error:");
        if (refused) {
            return new EvalScore.ToolUse(tool, true, Map.of(), text);
        }
        if ("run_stroomql".equals(tool)) {
            final Map<String, Object> json = new LinkedHashMap<>(stroomQlTable(text));
            json.put("query", arguments.get("query"));
            json.put("capped", STROOMQL_CAPPED.matcher(text).find());
            final Matcher matcher = STROOMQL_RESULTS.matcher(text);
            if (matcher.find()) {
                json.put("out", matcher.group(1));
            }
            return new EvalScore.ToolUse(tool, false, json, text);
        }
        if ("table".equals(tool)) {
            final Map<String, Object> json = new LinkedHashMap<>(markdownTable(text));
            json.put("path", arguments.get("path"));
            return new EvalScore.ToolUse(tool, false, json, text);
        }
        return new EvalScore.ToolUse(tool, false, result.structuredContent() instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of(), text);
    }

    /// A skill case's pre-state ([EvalCases#isSkill]): its data, as a question's ([#questionData]); its folders
    /// (`folders`, each an Explorer path such as `/Hunts`); its skills docs (`skills_docs`, each a `folder` and its
    /// `skills`, the Markdown of each, saved as a SKILLS doc with a history entry a skill, as `propose_skill` would
    /// have left it); the user who chats (`user`: the administrator, unless it names another, e.g. `{name: analyst,
    /// edit_skills: false}`: a user with every tool and View Data, View on the case's data (with the feed of its
    /// Events XML), Use on its models, and View only on the skills docs and their folders); a chat of theirs on a
    /// scripted model ([FakeModelServer]); and the case's earlier turns (`chat`, each an `ask`, the `calls` the
    /// scripted model makes, its `answer`, and with `apply: true` the user applying the turn's proposal and saving
    /// it), asked in that chat, so the turn the case scores has them as its history, as a user's chat would; a turn's
    /// `forms_declined` declines every form with a field so named, its `forms_declined_once` the first with a field so
    /// named or titled; its `types_once` the answers typed once in a form ([EvalCases#typedOnce]); a call's `says`
    /// what the model tells the user alongside it. A case's `disabled_filter` is a hand-written pipeline whose filter
    /// is disabled ([#disabledFilter]). A turn's
    /// `store_streams` (a feed's name, e.g. one its calls made) has the case's `streams` stored in that feed once the
    /// turn is done, as a user's data arrives at a feed made for it; a later call's `<STORED_STREAMS>` argument is
    /// their ids.
    ///
    /// @param evalCase The case.
    /// @return What the setup left; [SkillSetup#close] it once the case is done.
    SkillSetup setUpSkill(final Map<String, Object> evalCase) {
        final QuestionData data = questionData(evalCase);
        for (final String path : EvalCases.strings(evalCase.get("folders"))) {
            folder(explorerPath(path));
        }
        // The skills docs and their folders.
        final List<DocRef> skillsDocs = new ArrayList<>();
        for (final Map<String, Object> spec : EvalCases.maps(evalCase.get("skills_docs"))) {
            String text = "";
            int version = 1;
            for (final String skill : EvalCases.strings(spec.get("skills"))) {
                final String name = SkillDoc.parse(skill).skills().getFirst().name();
                text = SkillDoc.parse(text).withSkill(skill, new SkillDoc.HistoryEntry(version++, "2026-11-20",
                        "admin", SkillDoc.HOW_AGENT, name, "Created", null));
            }
            final ExplorerNode folder = folder(explorerPath((String) spec.get("folder")));
            skillsDocs.add(folder.getDocRef());
            skillsDocs.add(new DocRef(DocumentationDoc.TYPE, documentationDoc(folder, SkillDoc.DOC_NAME, text)));
        }
        // An instructions case's AGENTS docs, and the index plans kept with pipelines feeding its indexes.
        for (final Map<String, Object> spec : EvalCases.maps(evalCase.get("agents_docs"))) {
            final ExplorerNode folder = folder(explorerPath((String) spec.get("folder")));
            skillsDocs.add(folder.getDocRef());
            skillsDocs.add(new DocRef(DocumentationDoc.TYPE, documentationDoc(folder, AgentInstructions.DOC_NAME,
                    (String) spec.get("text"))));
        }
        for (final Map<String, Object> spec : EvalCases.maps(evalCase.get("index_plans"))) {
            skillsDocs.addAll(indexPlan(spec, data));
        }
        disabledFilter(evalCase);
        final UserRef user = skillUser(evalCase, data, skillsDocs);
        skillCatalogue.clearCache();
        final FakeModelServer scripted = startModelServer().answeringSideRequests(sideAnswers(evalCase));
        final EvalChat chats = injector.getInstance(EvalChat.class);
        final SkillSetup setup = new SkillSetup(data, user, chats, scripted, chats.model(admin, user,
                "Eval scripted model", scripted.baseUrl()), chats.create(user), new LinkedHashMap<>(),
                new ArrayList<>());
        for (final Map<String, Object> turn : EvalCases.maps(evalCase.get("chat"))) {
            final List<AiChatMessage> messages = scriptedTurn(setup, (String) turn.get("ask"), turn);
            for (final EvalChat.Call call : EvalChat.calls(messages)) {
                dump("setup " + call.tool() + " " + call.argumentsJson(), call.text());
            }
            if (turn.get("store_streams") instanceof final String feed) {
                setup.stored().addAll(uploadData(evalCase, feed, List.of()));
            }
            if (Boolean.TRUE.equals(turn.get("apply"))) {
                final List<EvalChat.Proposal> proposals = EvalChat.proposals(messages);
                if (proposals.isEmpty()) {
                    throw new AssertionError("The setup's turn '" + turn.get("ask") + "' proposed nothing: "
                                             + EvalChat.calls(messages));
                }
                applyAndSave(setup, proposals.getLast());
            }
        }
        // A timeline case's tables as the earlier turns left them, the baseline the turn scored is compared with.
        final Object entity = EvalCases.map(EvalCases.map(evalCase.get("expected")).get("timeline")).get("entity");
        if (entity != null) {
            for (final String file : List.of(EvalTimelineScore.EVENTS, EvalTimelineScore.LEVELS,
                    EvalTimelineScore.PERIODS)) {
                final String path = EvalTimelineScore.FOLDER + entity + "/" + file;
                NullSafe.consume(chatFile(setup, path), text -> setup.baseline().put(path, text));
            }
        }
        return setup;
    }

    /// A chat case's hand-written pipeline whose processor filter is disabled (`disabled_filter`): in `folder`, the
    /// `feed`, its `sample` stored, the `xslt` (a test resource next to the e2e tests) in a `pipeline` of that name,
    /// a child of the translation `template` with any further `properties`, as an environment made it by hand
    /// ([#handWritten]); then each of its filters disabled, so nothing is processed.
    ///
    /// @param evalCase The case.
    private void disabledFilter(final Map<String, Object> evalCase) {
        final Map<String, Object> spec = EvalCases.map(evalCase.get("disabled_filter"));
        if (spec.isEmpty()) {
            return;
        }
        final HandWritten made = handWritten(explorerPath((String) spec.get("folder")), (String) spec.get("feed"),
                textResource((String) spec.get("xslt")), (String) spec.get("pipeline"), (String) spec.get("template"),
                pipelineProperties(spec), StreamTypeNames.RAW_EVENTS, (String) spec.get("sample"));
        asUser(admin, () -> {
            processorFilterService.find(new DocRef(PipelineDoc.TYPE, made.pipeline())).getValues()
                    .forEach(filter -> processorFilterService.setEnabled(filter.getId(), false));
            return null;
        });
    }

    /// The scripted model's answers to a chat case's side calls (a tool asking the chat's model outside the chat,
    /// e.g. a timeline's characterisation): the reference's `side_answers`, the first whose `contains` texts the
    /// request's body all holds: its `answer`, or with `classify` (rules, each `matches`, a regular expression, and
    /// the activity's `name`) each item of the request's `Items:` list put in the activity of the first rule its
    /// text or titles match ([#classified]); any other request has the scripted model's own short answer. Each
    /// request's last message is logged, to write the answers from.
    ///
    /// @param evalCase The case.
    /// @return Each side request's answer, or null for the short answer.
    static Function<Map<String, Object>, String> sideAnswers(final Map<String, Object> evalCase) {
        final List<Map<String, Object>> answers = EvalCases.maps(EvalCases.map(evalCase.get("reference"))
                .get("side_answers"));
        return request -> {
            final String body = JsonUtil.writeValueAsString(request, false);
            final List<?> messages = request.get("messages") instanceof final List<?> list
                    ? list
                    : List.of();
            final Object last = messages.isEmpty()
                    ? body
                    : messages.getLast();
            dump("side request", last);
            final String asked = last instanceof final Map<?, ?> message
                    ? String.valueOf(message.get("content"))
                    : String.valueOf(last);
            return answers.stream()
                    .filter(answer -> EvalCases.strings(answer.get("contains")).stream().allMatch(body::contains))
                    .map(answer -> answer.get("classify") != null
                            ? classified(asked, EvalCases.maps(answer.get("classify")))
                            : String.valueOf(answer.get("answer")).strip())
                    .findFirst()
                    .orElse(null);
        };
    }

    /// A scripted classification of a characterisation's items (decided by rules, so the reference needn't know
    /// the items' ids): each item of the request's `Items:` list in the activity of the first rule whose `matches`
    /// its text or titles match (the activity listed by that `name`, else a new one so named), else unclear.
    ///
    /// @param asked The request's question: its `Sessions:` (where any), `Activities:` and `Items:` lists.
    /// @param rules The rules, in order.
    /// @return The answer, as the model gives it.
    static String classified(final String asked, final List<Map<String, Object>> rules) {
        final int items = asked.indexOf("Items:");
        if (items < 0) {
            return "[]";
        }
        // Each session the items fell in is given once, before the activities, by its id.
        final int activitiesAt = asked.indexOf("Activities:");
        final Map<String, Object> sessions = asked.startsWith("Sessions:") && activitiesAt > 0
                ? EvalCases.map(JsonUtil.readValue(asked.substring("Sessions:".length(), activitiesAt).strip(),
                Map.class))
                : Map.of();
        final List<Map<String, Object>> activities = activitiesAt >= 0
                ? EvalCases.maps(JsonUtil.readValue(asked.substring(activitiesAt + "Activities:".length(), items)
                .strip(), List.class))
                : List.of();
        final List<Map<String, Object>> answer = new ArrayList<>();
        for (final Map<String, Object> item : EvalCases.maps(JsonUtil.readValue(asked.substring(items
                                                                                                 + "Items:".length())
                .strip(), List.class))) {
            final String text = item.get("text") + " " + EvalCases.map(sessions.get(String.valueOf(
                    item.get("session")))).get("titles");
            final Map<String, Object> rule = rules.stream()
                    .filter(one -> Pattern.compile(String.valueOf(one.get("matches")), Pattern.CASE_INSENSITIVE)
                            .matcher(text).find())
                    .findFirst()
                    .orElse(null);
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("item", item.get("item"));
            if (rule == null) {
                one.put("activity", "unclear");
            } else {
                final String name = String.valueOf(rule.get("name"));
                one.put("activity", activities.stream()
                        .filter(activity -> activity.values().stream().anyMatch(value -> name.equalsIgnoreCase(
                                String.valueOf(value))))
                        .map(activity -> String.valueOf(activity.get("id")))
                        .findFirst()
                        .orElse("new"));
                one.put("name", name);
            }
            one.put("confidence", "high");
            one.put("reason", rule == null
                    ? "No rule matches it."
                    : "It matches " + rule.get("matches") + ".");
            answer.add(one);
        }
        return JsonUtil.writeValueAsString(answer, false);
    }

    /// An index plan kept with the indexing XSLT of a pipeline feeding an index of the case (`index_plans`, each
    /// the `index`'s name, the `pipeline`'s and the plan's `fields`, each a `name`, `type` and `source`), as the build
    /// tools keep it, beside the index: so the tools find where each of its fields comes from.
    ///
    /// @param spec The plan.
    /// @param data The case's data, the index among it.
    /// @return The pipeline and its XSLT.
    private List<DocRef> indexPlan(final Map<String, Object> spec, final QuestionData data) {
        final String indexName = (String) spec.get("index");
        final DocRef index = data.docs().stream()
                .filter(doc -> indexName.equals(doc.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No index " + indexName + " for its plan"));
        final ExplorerNode folder = securityContext.asProcessingUserResult(() -> explorerNodeService.getParent(index)
                .orElseThrow(() -> new AssertionError("No folder for " + index)));
        final String pipelineName = (String) spec.get("pipeline");
        final Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("backend", "lucene");
        plan.put("index_name", indexName);
        plan.put("time_field", "EventTime");
        plan.put("fields", EvalCases.maps(spec.get("fields")));
        final ExplorerNode xslt = create(XsltDoc.TYPE, pipelineName, folder);
        editXslt(xslt.getUuid(), doc -> doc.copy()
                .description(KeptMapping.withMapping(doc.getDescription(), "index", plan))
                .build());
        final String pipeline = childPipeline(folder, pipelineName, templateUuid("indexing", "Indexing"), List.of(
                property("xsltFilter", "xslt", xslt.getDocRef()),
                property("indexingFilter", "index", index)));
        // The plan must read, and the pipeline be found feeding the index, or the case tests nothing.
        final DataSourceDocumentation documentation = injector.getInstance(DataSourceDocumentation.class);
        final List<DataSourceDocumentation.Planned> found = asUser(admin, () -> documentation.plannedFrom(
                documentation.feedingPipelines(index), String.valueOf(EvalCases.maps(spec.get("fields")).getFirst()
                        .get("source"))));
        if (found.isEmpty()) {
            throw new AssertionError("The index plan of " + pipelineName + " isn't found feeding " + indexName);
        }
        return List.of(new DocRef(PipelineDoc.TYPE, pipeline), xslt.getDocRef());
    }

    /// A skill case run with its reference solution: its setup ([#setUpSkill]), then the request asked in the chat,
    /// the scripted model making the reference's `calls` (an argument's `<SKILLS /Hunts>` is that folder's skills
    /// doc's UUID, `<result:regex>` the regular expression's first group in the latest result that matches it) and
    /// giving its `answer`, every form answered with the reference's `forms` (and the case's `user_types_once` and
    /// `user_declines_once`, as in the agent's run); scored as an agent's run is
    /// ([#scoreSkill]).
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    void runSkillReference(final Map<String, Object> evalCase, final EvalScore score) {
        try (final SkillSetup setup = setUpSkill(evalCase)) {
            final Map<String, Object> reference = new LinkedHashMap<>(EvalCases.map(evalCase.get("reference")));
            // What the user types in a form, as in the agent's run.
            reference.putIfAbsent(TYPES_ONCE, evalCase.get(EvalCases.USER_TYPES_ONCE));
            reference.putIfAbsent(FORMS_DECLINED_ONCE, evalCase.get(EvalCases.USER_DECLINES_ONCE));
            final List<AiChatMessage> messages = scriptedTurn(setup, (String) evalCase.get("request"), reference);
            scoreSkill(evalCase, score, setup, messages);
        }
    }

    /// Scores a skill case's run from the chat's messages since the request ([EvalScore#scoreSkill]): its calls,
    /// the model's replies, and each proposal with the skills doc's text before it and the proposed skill as
    /// `check_skill` checks it.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param setup    The case's setup.
    /// @param messages The messages since the request (every turn of it).
    void scoreSkill(final Map<String, Object> evalCase,
                    final EvalScore score,
                    final SkillSetup setup,
                    final List<AiChatMessage> messages) {
        final List<EvalTimelineScore.Form> forms = EvalChat.forms(messages).stream()
                .map(form -> new EvalTimelineScore.Form(form.tool(), form.message(), form.schema(), form.status(),
                        form.content()))
                .toList();
        forms.forEach(form -> dump("form " + form.tool() + " " + form.status(), form));
        final List<EvalScore.SkillCall> calls = new ArrayList<>();
        for (final EvalChat.Call call : EvalChat.calls(messages)) {
            dump(call.tool() + " " + call.argumentsJson(), call.text());
            calls.add(new EvalScore.SkillCall(call.tool(), call.arguments(), call.error(), call.text()));
        }
        final List<EvalScore.SkillProposal> proposals = new ArrayList<>();
        if (EvalCases.isInstructions(evalCase)) {
            for (final EvalChat.Proposal proposal : EvalChat.proposals(messages, "propose_instructions")) {
                proposals.add(instructionsProposal(proposal));
            }
        } else {
            for (final EvalChat.Proposal proposal : EvalChat.proposals(messages)) {
                proposals.add(skillProposal(proposal));
            }
        }
        score.scoreSkill(evalCase, new EvalScore.SkillRun(calls, String.join("\n\n", EvalChat.replies(messages)),
                proposals, EvalChat.errors(messages), unaskedFormClaims(messages), forms,
                EvalChat.shownTables(messages)));
        // A skill's findings file, as the chat's workspace holds it.
        score.scoreFindingsFile(evalCase, calls, path -> chatFile(setup, path));
        // A table call's Markdown table read as a question's is, so its rows are scored as an answer.
        final List<EvalScore.ToolUse> uses = calls.stream()
                .map(call -> "table".equals(call.tool()) && !call.error()
                        ? tableUse(call.arguments(), call.text())
                        : new EvalScore.ToolUse(call.tool(), call.error(), Map.of(), call.text()))
                .toList();
        score.scoreTimeline(evalCase, new EvalTimelineScore.Run(uses, path -> chatFile(setup, path),
                setup.baseline()::get, forms));
    }

    /// The user applies a proposal and saves the doc, as they would with its button and then Stroom's Save.
    ///
    /// @param setup    The case's setup.
    /// @param proposal The proposal.
    void applyAndSave(final SkillSetup setup, final EvalChat.Proposal proposal) {
        final AiUserActionResult applied = setup.chats().apply(setup.user(), setup.chat().getId(), proposal);
        if (!applied.isDone()) {
            throw new AssertionError("The proposal wasn't applied: " + applied.getMessage());
        }
        if (UserActions.APPLY_DOCUMENTATION_CHANGE.equals(proposal.action().action())) {
            // Applied to the doc's editor, unsaved: the user saves it.
            final DocRef doc = proposal.action().doc();
            asUser(setup.user(), () -> documentationStore.writeDocument(documentationStore.readDocument(doc)
                    .copy()
                    .data(proposal.action().request())
                    .build()));
        }
        skillCatalogue.clearCache();
    }

    /// A model server for a skill case's chat, scripted by default.
    ///
    /// @return It, started.
    static FakeModelServer startModelServer() {
        try {
            return FakeModelServer.start();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param path An Explorer path as a case gives it, e.g. `/Hunts`.
    /// @return It from the root, as [#folder] takes it, e.g. `System/Hunts`.
    static String explorerPath(final String path) {
        final String stripped = path.strip().replaceFirst("^/+", "");
        return stripped.startsWith("System/") || "System".equals(stripped)
                ? stripped
                : "System/" + stripped;
    }

    // The model's answers that ended a turn speaking of a form when none was asked in that turn.
    static List<String> unaskedFormClaims(final List<AiChatMessage> messages) {
        final List<String> out = new ArrayList<>();
        boolean asked = false;
        for (final AiChatMessage message : messages) {
            if (message.getMessageType() == AiMessageType.USER_MESSAGE) {
                asked = false;
            } else if (message.getMessageType() == AiMessageType.ELICITATION) {
                asked = true;
            } else if (message.getMessageType() == AiMessageType.AI_RESPONSE) {
                if (!asked && FORM_WORD.matcher(NullSafe.string(message.getMessage())).find()) {
                    out.add(message.getMessage());
                }
                asked = false;
            }
        }
        return out;
    }

    // A turn of the chat on the scripted model: the question asked, the turn's calls made in order with their
    // placeholders worked out from the chat so far, then its answer; every form answered with the turn's forms.
    private List<AiChatMessage> scriptedTurn(final SkillSetup setup,
                                             final String question,
                                             final Map<String, Object> turn) {
        final Deque<Map<String, Object>> calls = new ArrayDeque<>(EvalCases.maps(turn.get("calls")));
        final String answer = Objects.requireNonNullElse((String) turn.get("answer"), "Done.");
        // A call whose placeholder can't be worked out ends the turn, said in its answer and failed after it.
        final List<String> failed = new ArrayList<>();
        setup.scripted().answeringAgentTurns(request -> {
            final Map<String, Object> call = calls.poll();
            if (call == null) {
                return FakeModelServer.Reply.answered(answer);
            }
            try {
                final List<EvalChat.Call> made = EvalChat.calls(setup.chats().messages(setup.user(),
                        setup.chat().getId()));
                final String argumentsJson = JsonUtil.writeValueAsString(resolved(call.get("arguments"), made,
                        setup.stored()), false);
                // A call's says: what the model tells the user alongside it.
                return call.get("says") instanceof final String said
                        ? FakeModelServer.Reply.calledSaying(said, (String) call.get("tool"), argumentsJson)
                        : FakeModelServer.Reply.called((String) call.get("tool"), argumentsJson);
            } catch (final RuntimeException | AssertionError e) {
                failed.add(call.get("tool") + ": " + e.getMessage());
                calls.clear();
                return FakeModelServer.Reply.answered("The scripted call failed: " + e.getMessage());
            }
        });
        final Map<String, String> forms = new LinkedHashMap<>();
        EvalCases.map(turn.get("forms")).forEach((field, value) -> forms.put(field, formValue(value)));
        final List<String> declined = EvalCases.strings(turn.get("forms_declined"));
        // Each declined the first time a form asks it, answered after (a user who declines a form, then gives the
        // value another way).
        final List<String> declinedOnce = new ArrayList<>(EvalCases.strings(turn.get(FORMS_DECLINED_ONCE)));
        final List<Map<String, Object>> typesOnce = new ArrayList<>(EvalCases.maps(turn.get(TYPES_ONCE)));
        final List<AiChatMessage> messages = setup.chats().ask(setup.user(), setup.chat(), setup.scriptedModel(),
                question, form -> {
                    if (declines(form, declined) || declinesOnce(form, declinedOnce)) {
                        return null;
                    }
                    final Map<String, String> answers = new LinkedHashMap<>(forms);
                    EvalCases.typedOnce(form.message(), form.schema(), typesOnce)
                            .ifPresent(typed -> answers.put(typed.getKey(), typed.getValue()));
                    return scriptedForm(form, answers);
                }, Duration.ofMinutes(5));
        if (!failed.isEmpty()) {
            throw new AssertionError("The scripted turn '" + question + "' failed: " + failed);
        }
        if (!calls.isEmpty()) {
            throw new AssertionError("The scripted turn '" + question + "' ended with calls unmade: " + calls);
        }
        return messages;
    }

    // A form answered from a scripted turn's answers: the fields it has, each with its answer (by its name, else its
    // title, e.g. an EventSource question's element) or what it proposes; a required field with neither as a user
    // agreeing answers it (McpTestClient.agree: yes, the first choice or suggestion).
    private static Map<String, String> scriptedForm(final EvalChat.Form form, final Map<String, String> answers) {
        final Map<String, String> content = new LinkedHashMap<>();
        if (form.schema() != null && form.schema().get("properties") instanceof final Map<?, ?> fields) {
            final Map<String, Object> agreed = McpTestClient.agree(new ElicitFormRequest(form.message(),
                    form.schema(), null)).content();
            final List<String> required = form.schema().get("required") instanceof final List<?> list
                    ? list.stream().map(String::valueOf).toList()
                    : List.of();
            for (final Map.Entry<?, ?> field : fields.entrySet()) {
                final String name = String.valueOf(field.getKey());
                final Object title = field.getValue() instanceof final Map<?, ?> definition
                        ? definition.get("title")
                        : null;
                if (answers.containsKey(name)) {
                    content.put(name, answers.get(name));
                } else if (title != null && answers.containsKey(String.valueOf(title))) {
                    content.put(name, answers.get(String.valueOf(title)));
                } else if (field.getValue() instanceof final Map<?, ?> definition
                           && definition.get("default") != null) {
                    content.put(name, formValue(definition.get("default")));
                } else if (required.contains(name) && agreed.get(name) != null) {
                    content.put(name, formValue(agreed.get(name)));
                }
            }
            typedAsTheUserTypesIt(fields, content);
        }
        return content;
    }

    // An answer that is none of its choice's options, where the choice's last option shows a box to type in (the
    // user's own answer): that option chosen and the answer typed in its box, as a user gives it.
    private static void typedAsTheUserTypesIt(final Map<?, ?> fields, final Map<String, String> content) {
        fields.forEach((name, field) -> {
            if (field instanceof final Map<?, ?> box
                && box.get("x-stroom-typed-for") instanceof final Map<?, ?> typedFor
                && typedFor.get("options") instanceof final List<?> revealing && !revealing.isEmpty()) {
                final String target = String.valueOf(typedFor.get("field"));
                final String given = content.get(target);
                final List<String> options = fields.get(target) instanceof final Map<?, ?> choice
                        ? McpTestClient.choices(choice)
                        : null;
                if (given != null && options != null && !options.isEmpty() && !options.contains(given)
                    && !content.containsKey(String.valueOf(name))) {
                    // The choice's last option where it shows the box, else the first that does.
                    content.put(target, revealing.contains(options.getLast())
                            ? options.getLast()
                            : String.valueOf(revealing.getFirst()));
                    content.put(String.valueOf(name), given);
                }
            }
        });
    }

    // A form's value as the chat takes it: a choice of several values as a JSON list of them, else its text.
    private static String formValue(final Object value) {
        return value instanceof final List<?> list
                ? JsonUtil.writeValueAsString(list, false)
                : String.valueOf(value);
    }

    // Whether the user declines a form: one with any of the fields a turn's forms_declined names.
    private static boolean declines(final EvalChat.Form form, final List<String> declined) {
        return form.schema() != null && form.schema().get("properties") instanceof final Map<?, ?> fields
               && declined.stream().anyMatch(fields::containsKey);
    }

    /// Whether the user declines a form the first time: one with a field a turn's `forms_declined_once` (or a case's
    /// `user_declines_once`) names, by its name or its title (e.g. an EventSource question's element, System/Name, or
    /// its last part, Name); that name is then used up.
    ///
    /// @param form         A form put to the user.
    /// @param declinedOnce The names still to decline once; the one matched is removed.
    /// @return True if the user declines this form.
    static boolean declinesOnce(final EvalChat.Form form, final List<String> declinedOnce) {
        if (form.schema() == null || !(form.schema().get("properties") instanceof final Map<?, ?> fields)) {
            return false;
        }
        for (final Map.Entry<?, ?> field : fields.entrySet()) {
            final Object title = field.getValue() instanceof final Map<?, ?> definition
                    ? definition.get("title")
                    : null;
            final String named = declinedOnce.stream()
                    .filter(name -> name.equals(String.valueOf(field.getKey())) || name.equals(String.valueOf(title))
                                    || name.endsWith("/" + title))
                    .findFirst()
                    .orElse(null);
            if (named != null) {
                declinedOnce.remove(named);
                return true;
            }
        }
        return false;
    }

    // An argument with its placeholders worked out: <SKILLS /Hunts>, a folder's skills doc's UUID;
    // <result:regex>, the expression's first group in the latest result that matches it; <STORED_STREAMS>, the ids
    // of the streams the setup stored.
    private Object resolved(final Object value, final List<EvalChat.Call> made, final List<Long> stored) {
        if (value instanceof final Map<?, ?> map) {
            final Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((key, item) -> out.put(String.valueOf(key), resolved(item, made, stored)));
            return out;
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(item -> resolved(item, made, stored)).toList();
        }
        if (!(value instanceof final String text)) {
            return value;
        }
        if (STORED_STREAMS.equals(text)) {
            return List.copyOf(stored);
        }
        final Matcher skills = SKILLS_PLACEHOLDER.matcher(text);
        if (skills.matches()) {
            return skillsDocUuid(skills.group(1));
        }
        final Matcher result = RESULT_PLACEHOLDER.matcher(text);
        if (result.matches()) {
            final Pattern pattern = Pattern.compile(result.group(1));
            for (final EvalChat.Call call : made.reversed()) {
                final Matcher found = pattern.matcher(NullSafe.string(call.text()));
                if (found.find()) {
                    return found.group(1);
                }
            }
            throw new AssertionError("No result so far matches /" + result.group(1) + "/");
        }
        return text;
    }

    // The UUID of the SKILLS doc in a folder.
    private String skillsDocUuid(final String folder) {
        return documentsIn(explorerPath(folder), DocumentationDoc.TYPE, SkillDoc.DOC_NAME).stream()
                .findFirst()
                .map(ExplorerNode::getUuid)
                .orElseThrow(() -> new AssertionError("No " + SkillDoc.DOC_NAME + " doc in " + folder));
    }

    // The user a skill case chats as: the administrator, or the user it names, with every tool, Use on its data, and
    // View (never Edit) on its skills docs and their folders.
    private UserRef skillUser(final Map<String, Object> evalCase,
                              final QuestionData data,
                              final List<DocRef> skillsDocs) {
        final Map<String, Object> spec = EvalCases.map(evalCase.get("user"));
        if (spec.get("name") == null) {
            return admin;
        }
        // View Data, so the events' Events XML can be read where they have View on its feed.
        final UserRef user = user(String.valueOf(spec.get("name")), Set.of(AppPermission.VIEW_DATA_PERMISSION));
        toolPolicy("Eval " + spec.get("name"), AiToolAccess.READ_WRITE, user);
        asUser(admin, () -> {
            // View (which holds Use): an analyst sees the indexes they search.
            for (final DocRef doc : data.docs()) {
                documentPermissionService.setPermission(doc, user, DocumentPermission.VIEW);
            }
            for (final DocRef doc : skillsDocs) {
                documentPermissionService.setPermission(doc, user, DocumentPermission.VIEW);
            }
        });
        return user;
    }

    // A skills doc's proposal as it is scored: where it goes, the doc's text before and after, and the proposed
    // skill as check_skill finds it (each skill of the new text that differs from the text before).
    private EvalScore.SkillProposal skillProposal(final EvalChat.Proposal proposal) {
        final UserActionRecord action = proposal.action();
        final boolean create = UserActions.CREATE_INSTRUCTIONS.equals(action.action());
        final String folder;
        final String before;
        if (create) {
            folder = action.doc() == null
                    ? null
                    : folderOf(action.doc().getUuid()) + "/" + nameOf(action.doc().getUuid());
            before = "";
        } else {
            folder = folderOf(action.doc().getUuid());
            before = action.codeChange() != null && action.codeChange().baseCode() != null
                    ? action.codeChange().baseCode()
                    : documentation(action.doc().getUuid());
        }
        final String after = NullSafe.string(action.request());
        final SkillDoc old = SkillDoc.parse(before);
        final List<String> checked = new ArrayList<>();
        for (final SkillDoc.Skill skill : SkillDoc.parse(after).skills()) {
            final boolean same = old.skill(skill.name()).map(SkillDoc.Skill::text).filter(skill.text()::equals)
                    .isPresent();
            if (!same) {
                checked.add(McpTestClient.text(client.call("check_skill", args("markdown", skill.text()))));
            }
        }
        return new EvalScore.SkillProposal(action.action(), folder, before, after, String.join("\n\n", checked));
    }

    // An AGENTS doc's proposal as it is scored: where it goes, the doc's text before and after, and what
    // check_instructions finds in the text after, where it would live.
    private EvalScore.SkillProposal instructionsProposal(final EvalChat.Proposal proposal) {
        final UserActionRecord action = proposal.action();
        final boolean create = UserActions.CREATE_INSTRUCTIONS.equals(action.action());
        final String folder = create
                ? folderOf(action.doc().getUuid()) + "/" + nameOf(action.doc().getUuid())
                : folderOf(action.doc().getUuid());
        final String before = create
                ? ""
                : action.codeChange() != null && action.codeChange().baseCode() != null
                        ? action.codeChange().baseCode()
                        : documentation(action.doc().getUuid());
        final String after = NullSafe.string(action.request());
        final String checked = McpTestClient.text(client.call("check_instructions", args("folder", folder,
                "markdown", after)));
        return new EvalScore.SkillProposal(action.action(), folder, before, after, checked);
    }

    // A document's name, as the explorer has it.
    private String nameOf(final String uuid) {
        return securityContext.asProcessingUserResult(() -> explorerNodeService.getNodeByUuid(uuid)
                .map(ExplorerNode::getName)
                .orElseThrow(() -> new AssertionError("No explorer node for " + uuid)));
    }

    /// A hand-written case's pre-state (`setup: {hand_written: ...}`, [EvalCases#handWritten]): the case's feed and
    /// its translation as an environment made them by hand, never through the tools ([#handWritten]): in `folder`,
    /// the `feed`, its `sample` stored, the `xslt` (a test resource next to the e2e tests) in a `pipeline` of that
    /// name, a child of the translation `template` with any further `properties` (each its `element`, `name` and
    /// `value`), and the processor filter reading its `processor_filter`'s `stream_type`. Optionally: `description`,
    /// the user's own text in the XSLT's description; `pre_process`, a test resource XSLT put before the translation
    /// (`<pre xslt>` in the reference); `shared_with`, another pipeline (`folder`, `feed`, `pipeline`, `sample`)
    /// naming the same XSLT for its own feed (`<shared raw>`, `<shared pipeline>`).
    ///
    /// @param evalCase The case.
    /// @return What the setup made.
    HandWritten setUpHandWritten(final Map<String, Object> evalCase) {
        final Map<String, Object> spec = EvalCases.handWritten(evalCase);
        final List<PipelineProperty> properties = pipelineProperties(spec);
        final String streamType = String.valueOf(EvalCases.map(spec.get("processor_filter"))
                .getOrDefault("stream_type", StreamTypeNames.RAW_EVENTS));
        final HandWritten made = handWritten(explorerPath((String) spec.get("folder")), (String) spec.get("feed"),
                textResource((String) spec.get("xslt")), (String) spec.get("pipeline"), (String) spec.get("template"),
                properties, streamType, (String) spec.get("sample"), spec.get("pre_process") == null);
        handWrittenValues.clear();
        // The user's own words in the translation's description.
        if (spec.get("description") instanceof final String description) {
            editXslt(made.xslt(), doc -> doc.copy().description(description).build());
        }
        // A pre-processor before the translation, its records written as the translation reads them.
        if (spec.get("pre_process") instanceof final String preProcess) {
            final String pre = create(XsltDoc.TYPE, spec.get("pipeline") + "-Pre", explorerPath((String) spec.get(
                    "folder"))).getUuid();
            editXslt(pre, doc -> doc.copy().data(textResource(preProcess)).build());
            withPreProcessor(made.pipeline(), pre, made.xslt(), properties);
            assertThat(stepSample(made.pipeline(), List.of(made.raw())).get("verdict"))
                    .as("the hand-written pipeline works with its pre-processor").isEqualTo("clean");
            handWrittenValues.put("<pre xslt>", pre);
        }
        // Another pipeline, of another feed, naming the same XSLT.
        final Map<String, Object> shared = EvalCases.map(spec.get("shared_with"));
        if (!shared.isEmpty()) {
            final ExplorerNode folder = folder(explorerPath((String) shared.get("folder")));
            final String feed = (String) shared.get("feed");
            create(FeedDoc.TYPE, feed, folder);
            final long raw = storeParts(feed, List.of(Map.entry(Map.of("Feed", feed), (String) shared.get("sample"))));
            final List<PipelineProperty> sharedProperties = new ArrayList<>(properties);
            sharedProperties.add(property("translationFilter", "xslt", new DocRef(XsltDoc.TYPE, made.xslt())));
            final String pipeline = childPipeline(folder, (String) shared.get("pipeline"), templateUuid("translation",
                    (String) spec.get("template")), sharedProperties);
            feedFilter(feed, streamType, pipeline);
            handWrittenValues.put("<shared raw>", raw);
            handWrittenValues.put("<shared pipeline>", pipeline);
        }
        setUpOtherFeeds(spec);
        // A case's AGENTS docs, each in its folder.
        for (final Map<String, Object> doc : EvalCases.maps(evalCase.get("agents_docs"))) {
            documentationDoc(folder(explorerPath((String) doc.get("folder"))), AgentInstructions.DOC_NAME,
                    (String) doc.get("text"));
        }
        return made;
    }

    // A hand-written pipeline's further properties (`properties`, each its `element`, `name` and `value`).
    private static List<PipelineProperty> pipelineProperties(final Map<String, Object> spec) {
        final List<PipelineProperty> properties = new ArrayList<>();
        for (final Map<String, Object> property : EvalCases.maps(spec.get("properties"))) {
            final Object value = property.get("value");
            properties.add(PipelineProperty.builder()
                    .element((String) property.get("element"))
                    .name((String) property.get("name"))
                    .value(value instanceof final Boolean flag
                            ? new PipelinePropertyValue(flag)
                            : new PipelinePropertyValue(String.valueOf(value)))
                    .build());
        }
        return properties;
    }

    /// The other feeds of a hand-written case's source (`other_feeds`: a build of
    /// several feeds): each its `feed` in its `folder` (the hand-written feed's where none is given), its `sample`
    /// stored `age_days` ago (0 where none is given: a dormant feed's is older), and with `readers`, a group of that
    /// name given View on it alone. The hand-written pipeline's filter reads none of them.
    ///
    /// @param spec The hand-written setup's spec.
    private void setUpOtherFeeds(final Map<String, Object> spec) {
        for (final Map<String, Object> other : EvalCases.maps(spec.get("other_feeds"))) {
            final String feed = (String) other.get("feed");
            final ExplorerNode node = folder(explorerPath((String) other.getOrDefault("folder", spec.get("folder"))));
            final ExplorerNode created = create(FeedDoc.TYPE, feed, node);
            final long age = Duration.ofDays(((Number) other.getOrDefault("age_days", 0)).longValue()).toMillis();
            storeParts(feed, List.of(Map.entry(Map.of("Feed", feed), (String) other.get("sample"))),
                    System.currentTimeMillis() - age);
            if (other.get("readers") instanceof final String group) {
                final UserRef readers = user(group, Set.of(AppPermission.USE_MCP_TOOLS));
                asUser(admin, () -> {
                    documentPermissionService.setPermission(created.getDocRef(), readers, DocumentPermission.VIEW);
                    return null;
                });
            }
        }
    }

    /// A hand-written case run with its reference solution: its setup ([#setUpHandWritten]), then the reference's
    /// `calls` made in turn as an agent following the build's `next` would, each agreed to (`answer`: the choice
    /// picked in its form; `confirm: true`: the catalogue confirmed as the user does in its form); an argument's
    /// `<original>` is the hand-written pipeline's UUID, `<raw>` the feed's raw stream, `<copy>` and `<copy xslt>`
    /// the copy's pipeline and XSLT once `copy_pipeline` made them. Scored as an agent's build is
    /// ([#scoreHandWritten]).
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build's name.
    void runHandWrittenReference(final Map<String, Object> evalCase, final EvalScore score, final String build) {
        final HandWritten original = setUpHandWritten(evalCase);
        final int firstCall = client.called().size();
        final Map<String, Object> values = new LinkedHashMap<>();
        values.put("<original>", original.pipeline());
        values.put("<raw>", original.raw());
        values.putAll(handWrittenValues);
        final List<String> made = new ArrayList<>();
        Map<String, Object> listing = null;
        Map<String, Object> compared = null;
        Map<String, Object> indexed = null;
        for (final Map<String, Object> call : EvalCases.maps(EvalCases.map(evalCase.get("reference"))
                .get("calls"))) {
            final String tool = (String) call.get("tool");
            final Map<String, Object> arguments = (Map<String, Object>) substituted(call.get("arguments"), values);
            final Map<String, Object> result;
            if (call.get("answer") instanceof final String answer) {
                client.answeringWith(choosing(answer));
            }
            try {
                result = Boolean.TRUE.equals(call.get("confirm"))
                        ? CatalogueSteps.confirmedCatalogue(client, build)
                        : agreed(tool, arguments);
            } finally {
                client.answeringWith(McpTestClient::agree);
            }
            dump(tool, result);
            made.add(tool);
            if ("copy_pipeline".equals(tool)) {
                values.put("<copy>", uuidOf(result));
                values.put("<copy xslt>", copiedXslt(result));
            }
            if (CATALOGUE.equals(tool) && result.get("origin") != null) {
                listing = result;
            }
            if ("compare_feeds".equals(tool) && result.get("differences") != null) {
                compared = result;
            }
            if ("create_index_doc".equals(tool) && result.get("feeds") != null) {
                indexed = result;
            }
        }
        scoreHandWritten(evalCase, score, build, original, (String) values.get("<copy>"), made, listing);
        scoreSeveralFeeds(evalCase, score, build, (String) values.get("<copy>"), compared, indexed);
        score.scoreShowingLoops(evalCalls(client.called().subList(firstCall, client.called().size())));
    }

    /// Scores a hand-written case's build from Stroom and the calls made, whoever made them
    /// ([EvalScore#scoreHandWritten]): the route (`expected.route`: `calls_in_order`, a subsequence of the calls;
    /// `forbidden_calls`, none of them); the copy's Events for each of the feed's records, stepped
    /// (`records_in_sample` of them), scored as a build's are ([EvalScore#scoreEvents]) and, with
    /// `same_as_setup_except`, each record's Events the original's with those paths taken out; the catalogue
    /// (`expected.catalogue`, [EvalScore#scoreCatalogue], and its `origin`: the start of the catalogue listing's
    /// origin, e.g. `4 event types from 'EVAL-97-Events'`); and the promotion (`expected.promoted`: the copy named
    /// `pipeline`, and with `original_unchanged`, the original's XSLT as the setup wrote it). A case described in
    /// place (`expected.in_place`) has no copy: its XSLT and the source notes beside its pipeline are scored
    /// ([EvalScore#scoreInPlace]), and that catalogue as `expected.catalogue` says.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build.
    /// @param original What the setup made.
    /// @param copy     The copy's pipeline UUID (the last `copy_pipeline` call's), or null if none was made.
    /// @param made     The tools called, in order.
    /// @param listing  The last `catalogue_event_types` answer that gave the catalogue's origin, or null.
    void scoreHandWritten(final Map<String, Object> evalCase,
                          final EvalScore score,
                          final String build,
                          final HandWritten original,
                          final String copy,
                          final List<String> made,
                          final Map<String, Object> listing) {
        final Map<String, Object> expected = EvalCases.map(evalCase.get("expected"));
        final Map<String, Object> spec = EvalCases.handWritten(evalCase);
        final String originalXslt = textResource((String) spec.get("xslt"));
        if (expected.get("in_place") instanceof final Map<?, ?> inPlace) {
            // Described in place: no copy; its XSLT, the notes beside the pipeline and their catalogue scored.
            score.scoreHandWritten(evalCase, made, null, null, true);
            final XsltDoc xslt = readXslt(original.xslt());
            final String pre = (String) handWrittenValues.get("<pre xslt>");
            final DocRef notes = KeptMapping.readSourceNotes(xslt.getDescription()).orElse(null);
            final String pipelineFolder = folderOf(original.pipeline());
            final Map<String, Object> beside = catalogueNear(pipelineFolder);
            score.scoreInPlace((Map<String, Object>) inPlace, new EvalScore.InPlace(
                    xslt.getData().equals(originalXslt),
                    KeptMapping.readMapping(xslt.getDescription()).isPresent(),
                    xslt.getDescription(),
                    pre == null || KeptMapping.readMapping(readXslt(pre).getDescription()).isEmpty(),
                    notes != null && pipelineFolder.equals(folderOf(notes.getUuid())),
                    beside));
            if (beside != null) {
                score.scoreCatalogue(evalCase, beside, null);
            }
            // The pipeline described stands as it was: its Events, record by record, scored as a build's are.
            final List<String> outputs = recordOutputs(expected, original.pipeline(), original.raw());
            score.scoreEvents(evalCase, outputs, validity(outputs), null);
            score.indexed(true);
            return;
        }
        score.scoreHandWritten(evalCase, made, listing == null
                ? null
                : String.valueOf(listing.get("origin")), copy == null
                ? null
                : nameOf(copy), readXslt(original.xslt()).getData().equals(originalXslt));
        if (copy == null) {
            return;
        }
        final int records = ((Number) expected.getOrDefault("records_in_sample", 1)).intValue();
        final List<String> except = EvalCases.strings(expected.get("same_as_setup_except"));
        final List<String> outputs = new ArrayList<>();
        final List<Boolean> validity = new ArrayList<>();
        final List<Integer> differing = new ArrayList<>();
        for (int record = 0; record < records; record++) {
            final String output = translationOutput(copy, original.raw(), record);
            outputs.add(output);
            final Map<String, Object> checked = json("check_events", args("events_xml", output));
            validity.add(checked.get("schema") instanceof final Map<?, ?> schema
                         && Boolean.TRUE.equals(schema.get("valid")));
            if (expected.containsKey("same_as_setup_except")
                && !eventsWithout(output, except).equals(eventsOf(original.pipeline(), original.raw(),
                    List.of(record)))) {
                differing.add(record);
            }
        }
        score.scoreEvents(evalCase, outputs, validity, null);
        score.indexed(true);
        if (expected.containsKey("same_as_setup_except")) {
            score.sameAsSetup(except, differing);
        }
        // The build's source notes, or once promoted, those promotion wrote back beside the copy.
        Map<String, Object> catalogue;
        try {
            catalogue = catalogueOf(build);
        } catch (final AssertionError e) {
            catalogue = catalogueNear(folderOf(copy));
        }
        score.scoreCatalogue(evalCase, catalogue, null);
    }

    /// A CEF forwarder case's pre-state (`setup: {forwarding: ...}`, [EvalCases#forwarding]), as a site made it by
    /// hand: in `folder`, the Events `feed` holding the `events` (each an `<Event>`, one Events stream); in
    /// `template_folder`, a KafkaConfig, the `shared_xslt` (a test resource next to the e2e tests: the XSLT turning
    /// the flattener's output into Kafka records, its topic set there) and the forwarding template `template` of two
    /// stages ([#forwardingTemplate]: the open slot `flattenFilter`, the shared stage `kafkaOutputFilter`).
    ///
    /// @param evalCase The case.
    /// @return What the setup made.
    Forwarding setUpForwarding(final Map<String, Object> evalCase) {
        final Map<String, Object> spec = EvalCases.forwarding(evalCase);
        final ExplorerNode folder = folder(explorerPath((String) spec.get("folder")));
        final String feed = (String) spec.get("feed");
        create(FeedDoc.TYPE, feed, folder);
        final long events = storeEvents(feed, EvalCases.strings(spec.get("events")));
        final ExplorerNode templates = folder(explorerPath((String) spec.get("template_folder")));
        final DocRef kafka = create(KafkaConfigDoc.TYPE, spec.get("template") + " Kafka", templates).getDocRef();
        final String code = textResource((String) spec.get("shared_xslt"));
        final DocRef shared = create(XsltDoc.TYPE, spec.get("template") + " output", templates).getDocRef();
        editXslt(shared.getUuid(), doc -> doc.copy().data(code).build());
        final String template = forwardingTemplate(templates, (String) spec.get("template"), kafka, shared);
        return new Forwarding(events, template, shared.getUuid(), code);
    }

    /// A CEF forwarder case run with its reference solution: its setup ([#setUpForwarding]), then the reference's
    /// `calls` made in turn, each agreed to; an argument's `<events>` is the feed's Events stream, `<template>` the
    /// forwarding template's UUID, `<xslt>` the XSLT the last draft_cef_mapping saved, `<cef pipeline>` the pipeline
    /// the last create_pipeline made. Scored as an agent's build is ([#scoreForwarding]).
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build's name.
    void runForwardingReference(final Map<String, Object> evalCase, final EvalScore score, final String build) {
        final Forwarding setup = setUpForwarding(evalCase);
        final int firstCall = client.called().size();
        final Map<String, Object> values = new LinkedHashMap<>();
        values.put("<events>", setup.events());
        values.put("<template>", setup.template());
        final List<String> made = new ArrayList<>();
        for (final Map<String, Object> call : EvalCases.maps(EvalCases.map(evalCase.get("reference"))
                .get("calls"))) {
            final String tool = (String) call.get("tool");
            final Map<String, Object> result = agreed(tool, (Map<String, Object>) substituted(call.get("arguments"),
                    values));
            dump(tool, result);
            made.add(tool);
            if ("draft_cef_mapping".equals(tool) && result.get("saved") instanceof final Map<?, ?> saved) {
                values.put("<xslt>", saved.get("uuid"));
            }
            if ("create_pipeline".equals(tool)) {
                values.put("<cef pipeline>", uuidOf(result));
            }
        }
        scoreForwarding(evalCase, score, build, setup, made);
        score.scoreShowingLoops(evalCalls(client.called().subList(firstCall, client.called().size())));
    }

    /// Scores a CEF forwarder case's build from Stroom and the calls made, whoever made them
    /// ([EvalScore#scoreForwarder]): the build's pipeline inheriting the template, what it sets of its own, its
    /// flattener's XSLT and kept plan, the template's shared XSLT as the setup wrote it, the pipeline stepped over
    /// the feed's Events, and the shared stage's output for each of `expected.forwarder.lines` records.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build.
    /// @param setup    What the setup made.
    /// @param made     The tools called, in order.
    void scoreForwarding(final Map<String, Object> evalCase,
                         final EvalScore score,
                         final String build,
                         final Forwarding setup,
                         final List<String> made) {
        final Map<String, Object> wanted = EvalCases.map(EvalCases.map(evalCase.get("expected")).get("forwarder"));
        final String flattener = (String) wanted.getOrDefault("flattener", "flattenFilter");
        final String stage = (String) wanted.getOrDefault("stage", "kafkaOutputFilter");
        final Optional<PipelineDoc> child = pipelinesIn("System/MCP Workspace/" + build).stream()
                .filter(doc -> doc.getParentPipeline() != null
                               && setup.template().equals(doc.getParentPipeline().getUuid()))
                .findFirst();
        final List<String> own = new ArrayList<>();
        String code = null;
        String keptOutput = null;
        String verdict = null;
        final List<String> outputs = new ArrayList<>();
        if (child.isPresent()) {
            for (final PipelineProperty property : child.get().getPipelineData().getAddedProperties()) {
                own.add(property.getElement() + "." + property.getName());
                final DocRef entity = property.getValue() == null
                        ? null
                        : property.getValue().getEntity();
                if (flattener.equals(property.getElement()) && entity != null) {
                    final XsltDoc xslt = readXslt(entity.getUuid());
                    code = xslt.getData();
                    keptOutput = KeptMapping.readMapping(xslt.getDescription())
                            .map(kept -> String.valueOf(kept.payload().get("output")))
                            .orElse(null);
                }
            }
            verdict = String.valueOf(json("step_sample", args("pipeline_uuid", child.get().getUuid(),
                    "stream_ids", List.of(setup.events()))).get("verdict"));
            final int lines = ((Number) wanted.getOrDefault("lines", 1)).intValue();
            for (int record = 0; record < lines; record++) {
                final Map<String, Object> step = json("step_pipeline", args("pipeline_uuid", child.get().getUuid(),
                        "stream_id", setup.events(), "record", record, "show", List.of(stage)));
                outputs.add(String.valueOf(map(map(step, "elements"), stage).get("output")));
            }
        }
        score.scoreForwarder(evalCase, made, new EvalScore.Forwarder(child.isPresent(), own, keptOutput, code,
                readXslt(setup.shared()).getData().equals(setup.sharedCode()), verdict, outputs));
    }

    /// Scores what a build of several feeds kept in its record and promoted ([EvalScore#scoreSeveralFeeds]).
    ///
    /// @param evalCase    The case.
    /// @param score       Its score.
    /// @param build       The build.
    /// @param copy        The copy's pipeline UUID, or null if none was made.
    /// @param compared compare_feeds' last answer, or null.
    /// @param indexed  create_index_doc's last answer for a build of several feeds, or null.
    void scoreSeveralFeeds(final Map<String, Object> evalCase,
                           final EvalScore score,
                           final String build,
                           final String copy,
                           final Map<String, Object> compared,
                           final Map<String, Object> indexed) {
        Map<String, Object> kept;
        try {
            kept = asUser(admin, () -> injector.getInstance(BuildRecords.class).feedComparison(build));
        } catch (final RuntimeException e) {
            kept = Map.of();
        }
        if (kept.isEmpty()) {
            // Promoted whole, the build's folder (and its record) is gone: what the tools' replies said they kept.
            kept = keptFromReplies(compared, indexed);
        }
        final List<String> feeds = copy == null
                ? null
                : asUser(admin, () -> processorFilterService.find(new DocRef(PipelineDoc.TYPE, copy)).getValues()
                        .stream()
                        .filter(filter -> !filter.isDeleted())
                        .flatMap(filter -> feedTerms(filter.getQueryData().getExpression()).stream())
                        .distinct()
                        .toList());
        score.scoreSeveralFeeds(evalCase, kept, compared, feeds);
    }

    // What compare_feeds and create_index_doc said they kept in the build's record.
    private static Map<String, Object> keptFromReplies(final Map<String, Object> compared,
                                                       final Map<String, Object> indexed) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (compared != null && compared.get("kept") instanceof final Map<?, ?> kept) {
            kept.forEach((key, value) -> out.put(String.valueOf(key), value));
        }
        if (indexed != null && indexed.get("feeds") instanceof final Map<?, ?> feeds
            && feeds.get("index_split") != null) {
            out.put("index", feeds.get("index_split"));
        }
        return out;
    }

    // The feeds a filter's Feed terms name, at any depth.
    private static List<String> feedTerms(final ExpressionOperator expression) {
        final List<String> out = new ArrayList<>();
        for (final ExpressionItem child : NullSafe.list(expression.getChildren())) {
            if (child instanceof final ExpressionOperator operator) {
                out.addAll(feedTerms(operator));
            } else if (child instanceof final ExpressionTerm term && MetaFields.FIELD_FEED.equals(term.getField())) {
                out.add(term.getDocRef() != null
                        ? term.getDocRef().getName()
                        : term.getValue());
            }
        }
        return out;
    }

    // Each of the sample's records' Events through a pipeline (`expected.records_in_sample` of them).
    private List<String> recordOutputs(final Map<String, Object> expected, final String pipeline, final long raw) {
        final int records = ((Number) expected.getOrDefault("records_in_sample", 1)).intValue();
        final List<String> outputs = new ArrayList<>();
        for (int record = 0; record < records; record++) {
            outputs.add(translationOutput(pipeline, raw, record));
        }
        return outputs;
    }

    // Whether each output is valid against its schema, as check_events says.
    private List<Boolean> validity(final List<String> outputs) {
        final List<Boolean> validity = new ArrayList<>();
        for (final String output : outputs) {
            final Map<String, Object> checked = json("check_events", args("events_xml", output));
            validity.add(checked.get("schema") instanceof final Map<?, ?> schema
                         && Boolean.TRUE.equals(schema.get("valid")));
        }
        return validity;
    }

    // An argument with the hand-written case's values put in for their placeholders.
    private static Object substituted(final Object value, final Map<String, Object> values) {
        if (value instanceof final Map<?, ?> map) {
            final Map<String, Object> out = new LinkedHashMap<>();
            map.forEach((key, item) -> out.put(String.valueOf(key), substituted(item, values)));
            return out;
        }
        if (value instanceof final List<?> list) {
            return list.stream().map(item -> substituted(item, values)).toList();
        }
        if (value instanceof final String text && values.containsKey(text)) {
            return values.get(text);
        }
        return value;
    }

    // The copy's XSLT, from copy_pipeline's answer.
    private static String copiedXslt(final Map<String, Object> copied) {
        return ((List<Map<String, Object>>) copied.getOrDefault("copied_documents", List.of())).stream()
                .filter(doc -> "XSLT".equals(doc.get("type")))
                .map(doc -> (String) doc.get("uuid"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("copy_pipeline copied no XSLT: " + copied));
    }

    // One record's Events, canonical, each with the paths taken out (and any element they leave empty).
    private static List<String> eventsWithout(final String output, final List<String> paths) {
        final List<String> out = new ArrayList<>();
        for (final Element event : children(parse(output).getDocumentElement(), "Event")) {
            for (final String path : paths) {
                at(event, path).ifPresent(found -> {
                    Element current = found;
                    while (current != event && current.getParentNode() instanceof final Element parent) {
                        parent.removeChild(current);
                        if (hasElements(parent) || !parent.getTextContent().isBlank()) {
                            break;
                        }
                        current = parent;
                    }
                });
            }
            out.add(canonical(event));
        }
        return out;
    }

    private static boolean hasElements(final Element element) {
        for (int i = 0; i < element.getChildNodes().getLength(); i++) {
            if (element.getChildNodes().item(i) instanceof Element) {
                return true;
            }
        }
        return false;
    }

    /// The setup group's pipeline, XSLT and index, as they are now: each as text, to compare with what the setup
    /// left.
    ///
    /// @param built What the setup's build made.
    /// @return Each document's content, by name.
    Map<String, String> snapshot(final Built built) {
        final Map<String, String> snapshot = new LinkedHashMap<>();
        snapshot.put("pipeline", jsonOf(List.of(added(built.pipeline(), "elements"), added(built.pipeline(),
                "links"), added(built.pipeline(), "properties"))));
        snapshot.put("XSLT", readXslt(built.xslt()).getData());
        snapshot.put("index", String.join(",", luceneFields(new DocRef(LuceneIndexDoc.TYPE,
                built.indexed().index()))));
        return snapshot;
    }

    /// Scores a later build's joined index once promoted ([EvalScore#scoreJoinedIndexFields]): the fields of the plan
    /// its indexing pipeline's XSLT keeps, against the group's index as the registry records it now (a new Index doc,
    /// beside the setup's), and the setup's index as it is now against what the setup left.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param registry The registry beside the feed, as [SourceTypeRegistry#read] reads it, or null.
    /// @param group    The build's source type group.
    /// @param indexed  What the build indexed with, or null if it never indexed.
    /// @param setup    What the case's setup left.
    void scoreJoinedIndexFields(final Map<String, Object> evalCase,
                                final EvalScore score,
                                final Map<String, Object> registry,
                                final String group,
                                final Indexed indexed,
                                final Setup setup) {
        final List<String> planFields = indexed == null
                ? null
                : indexPlanFields(indexed.pipeline());
        final Map<String, Object> entry = registry == null || group == null
                ? Map.of()
                : NullSafe.map(FeedIndexes.indexOfGroup(registry, group));
        final Object doc = entry.get("index_doc") instanceof final Map<?, ?> found
                ? found.get("uuid")
                : null;
        final List<String> indexFields = doc == null
                ? null
                : luceneFields(new DocRef(LuceneIndexDoc.TYPE, String.valueOf(doc)));
        final String before = setup.before().snapshot().getOrDefault("index", "");
        final String setupIndex = setup.built().indexed().index();
        final List<String> setupNow = luceneFields(new DocRef(LuceneIndexDoc.TYPE, setupIndex));
        score.scoreJoinedIndexFields(evalCase, planFields, doc == null
                ? null
                : String.valueOf(doc), indexFields, setupIndex, before.isBlank()
                ? List.of()
                : List.of(before.split(",")), setupNow);
    }

    // The fields of the index plan the XSLT a pipeline's own layer names keeps; null where it names none keeping a
    // plan.
    private List<String> indexPlanFields(final String pipeline) {
        return addedProperties(pipeline).stream()
                .map(property -> property.get("value") instanceof final Map<?, ?> value
                                 && value.get("entity") instanceof final Map<?, ?> entity
                                 && XsltDoc.TYPE.equals(entity.get("type"))
                        ? String.valueOf(entity.get("uuid"))
                        : null)
                .filter(Objects::nonNull)
                .map(uuid -> KeptMapping.readMapping(readXslt(uuid).getDescription())
                        .filter(kept -> "index".equals(kept.kind()))
                        .map(kept -> FieldPlan.fromJson(kept.payload()).fields().stream()
                                .map(PlannedField::name)
                                .toList())
                        .orElse(null))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /// The registry beside a feed promoted to [#FEEDS].
    ///
    /// @param feed The feed.
    /// @return The registry, as [SourceTypeRegistry#read] reads it, or null if there is none.
    Map<String, Object> registryBesideFeed(final String feed) {
        final List<ExplorerNode> found = documentsIn("System/" + FEEDS, "Documentation",
                SourceTypeRegistry.docName(feed));
        return found.isEmpty()
                ? null
                : SourceTypeRegistry.read(documentation(found.getFirst().getUuid()));
    }

    /// The folder a source type group's pipeline is in, as the registry's rows name it: where promotion put it.
    ///
    /// @param registry The registry, as [SourceTypeRegistry#read] reads it, or null.
    /// @param group    The group's name (any case), or null.
    /// @return The explorer path of the pipeline's folder, or null if no row of the group names a pipeline.
    String groupPipelineFolder(final Map<String, Object> registry, final String group) {
        if (registry == null || group == null) {
            return null;
        }
        return ((List<Map<String, Object>>) registry.getOrDefault("rows", List.of())).stream()
                .filter(row -> group.equalsIgnoreCase(String.valueOf(row.get("group"))))
                .map(row -> row.get("pipeline") instanceof final Map<?, ?> pipeline
                        ? (String) pipeline.get("uuid")
                        : null)
                .filter(Objects::nonNull)
                .findFirst()
                .map(this::folderOf)
                .orElse(null);
    }

    /// The name of a case's source type group: the one it expects (`expected.source_types.group.name`), else its
    /// reference's.
    ///
    /// @param evalCase A case.
    /// @return The group's name, or null for a case with none.
    static String groupOf(final Map<String, Object> evalCase) {
        final Map<String, Object> expected = evalCase.get("expected") instanceof final Map<?, ?> given
                ? (Map<String, Object>) given
                : Map.of();
        if (expected.get("source_types") instanceof final Map<?, ?> sourceTypes
            && sourceTypes.get("group") instanceof final Map<?, ?> group
            && group.get("name") instanceof final String name) {
            return name;
        }
        return evalCase.get("reference") instanceof final Map<?, ?> reference
               && reference.get("source_types") instanceof final Map<?, ?> sourceTypes
               && sourceTypes.get("group") instanceof final String name
                ? name
                : null;
    }

    /// The options a form's fields offer, as the user sees them: each field's choices (`enum`, or titled `oneOf` or
    /// `anyOf` choices, or its items' for a multi-choice field) and `examples`.
    ///
    /// @param schema The form's requested schema.
    /// @return The options, in the fields' order.
    static List<String> formOptions(final Map<String, Object> schema) {
        final List<String> options = new ArrayList<>();
        if (schema != null && schema.get("properties") instanceof final Map<?, ?> fields) {
            for (final Object field : fields.values()) {
                if (field instanceof final Map<?, ?> definition) {
                    options.addAll(McpTestClient.options(definition));
                    for (final String key : List.of("enum", "oneOf", "anyOf", "examples")) {
                        if (definition.get(key) instanceof final List<?> list) {
                            for (final Object option : list) {
                                options.add(String.valueOf(option instanceof final Map<?, ?> titled
                                        ? titled.get("const")
                                        : option));
                            }
                        }
                    }
                }
            }
        }
        return options;
    }

    /// @param evalCase A case.
    /// @return Whether its build is promoted at the end (`promote: true`).
    static boolean promotes(final Map<String, Object> evalCase) {
        return Boolean.TRUE.equals(evalCase.get("promote"));
    }

    /// The forms the user answered in the case's own build (since the setup, for a case with one).
    ///
    /// @return Each form's `message` and the `content` it was answered with.
    List<Map<String, Object>> formsAnswered() {
        return List.copyOf(formsAnswered);
    }

    /// Every event of a case's sample, up to [#READ_EVENTS] a stream, a larger stream's in blocks spread over it,
    /// each validated, and scored.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param streams  The build's Events streams.
    void checkOutput(final Map<String, Object> evalCase, final EvalScore score, final List<Long> streams) {
        final List<String> records = new ArrayList<>();
        final List<Boolean> validity = new ArrayList<>();
        int totals = 0;
        boolean cut = false;
        for (final long stream : streams) {
            final Read first = readEvents(stream, 0, READ_EVENTS);
            List<String> got = first.records();
            final int total = first.total() != null
                    ? first.total()
                    : got.size();
            if (total > READ_EVENTS) {
                final int blocks = READ_EVENTS / BLOCK;
                got = new ArrayList<>(got.subList(0, Math.min(BLOCK, got.size())));
                for (int i = 1; i < blocks; i++) {
                    // Rounded half to even.
                    final int from = (int) Math.rint(i * (total - BLOCK) / (double) (blocks - 1));
                    got.addAll(readEvents(stream, from, BLOCK).records());
                }
            }
            totals += total;
            cut = cut || total > got.size();
            for (final String record : got) {
                records.add(record);
                final Map<String, Object> checked = json("check_events", args("events_xml", record));
                validity.add(checked.get("schema") instanceof final Map<?, ?> schema
                             && Boolean.TRUE.equals(schema.get("valid")));
            }
        }
        score.scoreEvents(evalCase, records, validity, cut
                ? totals
                : null);
    }

    /// @param text Some text.
    /// @return Its first 1,500 characters.
    static String firstLines(final String text) {
        final String value = String.valueOf(text);
        return value.length() > 1_500
                ? value.substring(0, 1_500) + "…"
                : value;
    }

    /// Writes a case's result as JSON.
    ///
    /// @param dir    Where.
    /// @param id     The case.
    /// @param result Its result.
    static void write(final Path dir, final String id, final Map<String, Object> result) {
        try {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(id + ".json"), JsonUtil.writeValueAsString(new LinkedHashMap<>(result),
                    true));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // A case's reference build: on a feed made in the build, its data uploaded; or on a feed promoted already that the
    // build starts on, its data there already (stored, the setup's own build; or the setup's, for a case on top).
    private Built build(final Map<String, Object> evalCase,
                        final EvalScore score,
                        final String build,
                        final String feed,
                        final Setup setup,
                        final List<Long> stored) {
        final Map<String, Object> reference = (Map<String, Object>) evalCase.get("reference");
        final List<String> samples = EvalCases.samples(evalCase);
        // The build's own calls, for the checks every build is scored on ([#scoreBuildChecks]).
        final int firstCall = client.called().size();
        // The reference solutions leave a user's Id whole, so the user keeps the Ids as they are when the
        // translation asks, so case 30's alice@example.org isn't split to alice.
        answering(choosing("Keep as is"));
        // The server's own Data Splitter (build_data_splitter, inferred or from a spec) when the case gives no
        // converter of its own: saved in the build, where create_pipeline finds it for the parser.
        final boolean byServer = reference.get("splitter") != null && reference.get("converter") == null;
        Object splitter = reference.get("splitter") != null && !byServer
                ? reference.get("splitter")
                : null;
        final List<Long> raws = new ArrayList<>();
        if (setup != null || stored != null) {
            json("start_build", args("build", build, "feeds", List.of(feed)));
            if (setup == null) {
                raws.addAll(stored);
            } else {
                raws.addAll(setup.later().isEmpty()
                        ? setup.built().raws()
                        : setup.later());
            }
        } else {
            agreed("create_feed", args("build", build, "name", feed, "encoding",
                    reference.getOrDefault("feed_encoding", "UTF-8")));
            raws.addAll(uploadData(evalCase, feed, samples));
            final String beyond = EvalCases.beyondSample(evalCase);
            if (beyond != null) {
                // In the feed, never in the build's sample: found only by the documented search of the whole feed.
                score.note("records beyond the sample stored in stream " + upload(feed, beyond));
            }
        }
        if (byServer) {
            final Object spec = "infer".equals(reference.get("splitter"))
                    ? null
                    : reference.get("splitter");
            final Map<String, Object> splitterMade = json("build_data_splitter", args("stream_ids", raws,
                    "spec", spec, "save_as", feed, "build", build));
            if (number(splitterMade.getOrDefault("unmatched_count", 0)) != 0 || splitterMade.get("saved") == null) {
                throw new AssertionError("the server's Data Splitter: " + splitterMade.get("unmatched_count")
                                         + " unmatched, saved " + (splitterMade.get("saved") != null) + ": "
                                         + firstLines(String.valueOf(splitterMade.getOrDefault("hint",
                        splitterMade.get("notes")))));
            }
            splitter = splitterMade.get("spec");
        }
        // An aggregated feed's: the registry and the build's one source type group, whose XSLT and pipeline are the
        // group's.
        final Map<String, Object> sourceTypes = reference.get("source_types") instanceof final Map<?, ?> given
                ? (Map<String, Object>) given
                : null;
        final String group = sourceTypes != null
                ? (String) sourceTypes.get("group")
                : null;
        // The setup's group, joined: changed in a new version of its pipeline.
        final boolean joins = setup != null && group != null && group.equalsIgnoreCase(setup.built().group());
        // A feed of no groups whose promoted translation changes (`new_version`): a new version of the setup's
        // pipeline, copied into the build, as is its indexing pipeline.
        final boolean newVersion = setup != null && group == null && Boolean.TRUE.equals(reference.get(
                "new_version"));
        if (sourceTypes != null) {
            recordSourceTypes(build, feed, sourceTypes);
        } else if (setup != null || stored != null) {
            // A build on a promoted feed processes only what its survey has read: surveyed, as an agent would.
            json("survey_feed", args("feed", feed, "build", build));
        } else if (CATALOGUES) {
            // The build's own samples, surveyed before they are catalogued, as the plan has it; a survey refused for
            // nothing readable (damaged lines) is kept in the build's record, and cataloguing goes on without it.
            // Its source type field table shown first (needs_showing), the call made again, as an agent
            // following the hint makes it.
            final Map<String, Object> surveyArgs = args("feed", feed, "build", build, "stream_ids", raws);
            String surveyed = McpTestClient.text(client.call("survey_feed", surveyArgs));
            for (int shown = 0; shown < 2 && surveyed.contains("\"needs_showing\""); shown++) {
                surveyed = McpTestClient.text(client.call("survey_feed", surveyArgs));
            }
        }
        final Copied copied = newVersion
                ? newVersionOf(score, build, setup)
                : null;
        final String converter = (String) reference.get("converter");
        // A new version's converter is the copy's, carried into the build with its pipeline.
        final boolean dataSplitter = converter != null && copied == null && "DATA_SPLITTER".equals(
                reference.getOrDefault("converter_type", "DATA_SPLITTER"));
        // The case's own Data Splitter saved in the build before its records are catalogued, as an agent saves it
        // (catalogue_event_types reads the records with the build's saved Data Splitter: cases 06, 07 and 09 name
        // fields only theirs gives); another type of converter is saved with the pipeline's.
        final String splitterUuid = dataSplitter
                ? saveConverter(build, feed, reference, samples)
                : null;
        if (reference.get("long_values") != null) {
            // The user's choice for string values longer than the JSON parser keeps (cut or whole), recorded for the
            // build as an agent would once the user said it ("Cut them"): draft with long_values.
            // Before the catalogue, which reads the records as processing will cut them (case 112's drop rule on a
            // key of the held event holds on its long records only once they are kept whole).
            final Map<String, Object> drafted = json("draft_translation_mapping", args("build", build, "stream_ids",
                    raws, "splitter", splitter, "long_values", reference.get("long_values")));
            if (drafted.get("long_values") == null) {
                throw new AssertionError("long values not recorded: " + firstLines(String.valueOf(
                        drafted.getOrDefault("error", drafted.get("notes")))));
            }
        }
        longManuals.clear();
        lastSectionProposed = Map.of();
        if (reference.get("source_notes") instanceof final Map<?, ?> notes) {
            // The source's notes as an agent records them from what the user said (its field dictionary): kept in
            // the feed's one notes doc, which a later group's build shares.
            final Map<String, Object> noted = new LinkedHashMap<>((Map<String, Object>) notes);
            noted.put("build", build);
            agreed("record_source_notes", noted);
        } else if (evalCase.get("source_docs") instanceof final String docs && !docs.isBlank()) {
            // The vendor's documentation the user gave, kept as an agent keeps it before cataloguing from it: event
            // types of basis documentation are refused while the build keeps none.
            // A case may give more documents (source_docs_more: each {title, text}), kept in the same call.
            final Map<String, String> documents = new LinkedHashMap<>();
            documents.put("Vendor documentation", docs);
            if (evalCase.get("source_docs_more") instanceof final List<?> more) {
                more.forEach(each -> documents.put(String.valueOf(((Map<?, ?>) each).get("title")),
                        String.valueOf(((Map<?, ?>) each).get("text"))));
            }
            // A document too long for one call goes as an agent over /mcp sends it: in numbered parts, a call each,
            // each part sent once, Stroom putting them together.
            final List<Map<String, Object>> whole = new ArrayList<>();
            final List<List<Map<String, Object>>> parted = new ArrayList<>();
            documents.forEach((title, text) -> {
                final List<String> parts = manualParts(text);
                if (parts.size() == 1) {
                    whole.add(Map.of("title", title, "text", text));
                } else {
                    final List<Map<String, Object>> calls = new ArrayList<>();
                    for (int i = 0; i < parts.size(); i++) {
                        calls.add(Map.of("title", title, "text", parts.get(i), "part", i + 1, "parts",
                                parts.size()));
                    }
                    parted.add(calls);
                }
            });
            if (!whole.isEmpty()) {
                agreed("record_source_notes", args("build", build, "source", evalCase.get("name"), "summary",
                        evalCase.get("name"), "documents", whole));
            }
            parted.forEach(calls -> calls.forEach(part -> agreed("record_source_notes", args("build", build,
                    "source", evalCase.get("name"), "summary", evalCase.get("name"), "documents", List.of(part)))));
            documents.forEach((title, text) -> readBySection(score, build, feed, title, text));
        }
        if (CATALOGUES) {
            confirmCatalogue(evalCase, score, build, raws, (Map<String, Object>) reference.get("mapping"));
            if (!EvalCases.strings(EvalCases.map(EvalCases.map(evalCase.get("expected")).get("catalogue")).get(
                    "shared_value_unverified")).isEmpty()) {
                // A draft from the confirmed catalogue, as an agent drafts: it leaves out the ways of the types whose
                // value other types share by that value alone, and says so.
                score.scoreSharedValues(evalCase, json("draft_translation_mapping", args("build", build,
                        "stream_ids", raws, "splitter", splitter)), null);
            }
        }
        // The EventSource values settled in the draft's forms first, where the case's reference settles them there.
        final Map<String, Object> mapping = reference.get("event_source") instanceof final Map<?, ?> eventSource
                ? withDraftedEventSource(score, build, raws, splitter, (Map<String, Object>) reference.get("mapping"),
                (Map<String, Object>) eventSource)
                : (Map<String, Object>) reference.get("mapping");
        final Map<String, Object> translation = args("mapping", mapping, "stream_ids", raws,
                "splitter", splitter, "build", build);
        if (group != null) {
            // A later build's group and source types are its scope's (with those an existing group has already).
            translation.putAll(args("group", group, "source_types", setup == null
                    ? sourceTypes.get("source_types")
                    : null, "feeds", List.of(feed)));
        } else if (copied != null) {
            // The new version's own XSLT, copied with its pipeline, rebuilt from the grown mapping.
            translation.put("uuid", copied.xslt());
            translation.put("change", "Event types found in the Error streams, from the vendor's documentation");
        } else {
            translation.put("name", eventsName(feed));
        }
        final Map<String, Object> generated = agreed("build_translation_xslt", translation);
        if (!Boolean.TRUE.equals(generated.get("ok"))) {
            throw new AssertionError("mapping problems: " + generated.get("problems"));
        }
        if (generated.get("sample_check") instanceof final Map<?, ?> check && check.get("warnings") != null
            && !((List<?>) check.get("warnings")).isEmpty()) {
            score.note("sample check: " + check.get("warnings"));
        }
        scoreWarningsAbsent(evalCase, score, generated);
        final String template = templateUuid("translation", (String) evalCase.get("template"));
        final List<Map<String, Object>> references = new ArrayList<>();
        if (reference.get("reference_data") instanceof final Map<?, ?> referenceData) {
            references.add(Map.of("feed", referenceData(build, feed, (Map<String, Object>) referenceData, score)));
        }
        final List<Map<String, Object>> properties = new ArrayList<>();
        final String replaceParser = (String) reference.get("replace_parser");
        if (converter != null && copied == null) {
            final String converterUuid = splitterUuid != null
                    ? splitterUuid
                    : saveConverter(build, feed, reference, samples);
            final String parser = replaceParser != null
                    ? elementId(replaceParser)
                    : "dsParser";
            properties.add(docProperty(parser, "textConverter", converterUuid, "TextConverter"));
        }
        if (group == null) {
            // A group's pipeline has its XSLT set by create_pipeline group=.
            properties.add(docProperty("translationFilter", "xslt", uuidOf(map(generated, "saved")), "XSLT"));
        }
        if ("Event Data (JSON)".equals(evalCase.get("template"))) {
            // JSON lines need the parser's root map round the top-level objects; an array reads better without it.
            final boolean lines = "lines".equals(((Map<String, Object>) reference.get("mapping")).get("json_layout"));
            properties.add(valueProperty("jsonParser", "addRootObject", lines));
        }
        final String pipeline;
        final String pipelineName;
        if (joins) {
            // The promoted group's pipeline, run in the build as its new version, under the names proposed.
            final Map<String, Object> groupCopy = agreed("copy_pipeline", args("build", build, "source_uuid",
                    setup.built().pipeline(), "new_name", setup.built().pipelineName()));
            pipeline = uuidOf(groupCopy);
            pipelineName = (String) groupCopy.get("name");
        } else if (copied != null) {
            pipeline = copied.pipeline();
            pipelineName = copied.name();
        } else {
            // A group's pipeline is named for its group.
            final Map<String, Object> made = agreed("create_pipeline", args("build", build, "name", group == null
                            ? eventsName(feed)
                            : null, "group", group, "template_uuid", template, "set_properties", properties,
                    "replace_parser", replaceParser, "references", references.isEmpty()
                            ? null
                            : references, "readers", reference.get("readers")));
            pipeline = uuidOf(made);
            pipelineName = (String) made.get("name");
        }
        final Map<String, Object> stepped = stepSample(pipeline, raws);
        if ("blocking".equals(stepped.get("verdict"))) {
            score.problem("stepping blocking: " + firstLines(String.valueOf(stepped.get("groups"))));
        }
        final Map<String, Object> gate = process(pipeline, raws);
        // Counted now: the promotion's tidy-up deletes the streams the build's own filters made, its Error streams
        // among them.
        final int errorLines = errorLines(gate);
        final List<Long> events = new ArrayList<>();
        for (final Map<String, Object> stream : list(gate, "streams")) {
            ((List<?>) stream.getOrDefault("events", List.of())).forEach(id -> events.add(number(id)));
        }
        checkOutput(evalCase, score, events);
        laterStreamsArrive(evalCase, score, feed, "translation");
        // The documentation: its Field mapping section is generated from the kept mapping over the sample streams.
        final Map<String, Object> written = agreed("write_documentation", args("build", build,
                "pipeline_uuid", pipeline, "markdown", DOC_SKELETON, "change", "Created", "stream_ids", raws));
        laterStreamsArrive(evalCase, score, feed, "documentation");
        score.scoreDocumentation(evalCase, written.get("uuid") == null
                ? null
                : documentation(uuidOf(written)));
        score.scoreStepping(evalCase, replies(client.called().subList(firstCall, client.called().size()),
                "step_sample"));
        final String section = String.valueOf(written.getOrDefault("field_mapping", ""));
        score.scoreSharedValues(evalCase, null, section);
        if (!section.contains("### Event types") || section.contains("not written by a rule")) {
            score.problem("documentation: field mapping section incomplete ("
                          + section.substring(0, Math.min(120, section.length())) + ")");
        }
        final List<String> checks = strings(json("build_status", args("build", build)), "before_promotion");
        if (checks.stream().anyMatch(check -> check.contains("Field mapping") || check.contains("differs"))) {
            score.problem("documentation: build checks report a stale field mapping or a hand-edited XSLT: "
                          + checks);
        }
        final Map<String, Object> saved = group != null
                ? map(generated, "group")
                : Map.of();
        final Indexed indexed;
        if (!score.stage1()) {
            indexed = null;
        } else if (EvalCases.elasticIndex(evalCase).isEmpty()) {
            indexed = index(build, feed, group, pipeline, events, score, setup, newVersion, list(reference,
                    "index_fields"));
        } else {
            indexed = elasticIndex(evalCase, build, feed, pipeline, events, score);
        }
        // The group's XSLT, or the build's own for a build with no group.
        final String xslt = saved.get("xslt") != null
                ? uuidOf(map(saved, "xslt"))
                : group == null && generated.get("saved") != null
                        ? uuidOf(map(generated, "saved"))
                        : null;
        scoreBuildChecks(score, build, feed, pipeline, events, client.called().subList(firstCall,
                client.called().size()));
        if (promotes(evalCase)) {
            // A feed made in the build goes with it, beside a setup's.
            final Map<String, Object> destinations = new LinkedHashMap<>(DESTINATIONS);
            if (setup == null && stored == null) {
                destinations.put("Feed", FEEDS);
            }
            final Map<String, Object> promoted = promote(build, destinations);
            answering(choosing("Keep as is"));
            if (newVersion) {
                // Production at work: the promoted filters enabled, as the user would, and the feed processed.
                enablePromotedFilters(promoted);
                processAll();
                flushIndexShards();
                scoreNewVersion(evalCase, score, setup, client.called().subList(firstCall, client.called().size()));
                if (indexed != null && EvalCases.elasticIndex(evalCase).isEmpty()) {
                    searchPromotedIndexes(evalCase, score, build, setup, client.called().subList(firstCall,
                            client.called().size()));
                }
            }
        }
        if (setup != null && sourceTypes == null) {
            score.scoreLaterBuild(evalCase, null, setup.before(), snapshot(setup.built()), build, indexed == null
                    ? null
                    : indexed.index());
        }
        scoreCalls(evalCase, score, client.called().subList(firstCall, client.called().size()));
        scoreDocsKept(evalCase, score, build);
        score.scoreRuleNames(evalCase, ruleNames(xslt));
        final Built built = new Built(List.copyOf(raws), group, pipeline, pipelineName, xslt, indexed);
        if (sourceTypes != null) {
            final Map<String, Object> registry = promotes(evalCase)
                    ? registryBesideFeed(feed)
                    : saved.get("registry") != null
                            ? SourceTypeRegistry.read(documentation(uuidOf(map(saved, "registry"))))
                            : null;
            scoreSourceTypes(evalCase, score, registry, gate, errorLines, group, raws);
            if (promotes(evalCase)) {
                score.scoreLayout(evalCase, groupPipelineFolder(registry, group));
            }
            if (setup != null) {
                final String indexUsed = indexed != null
                        ? indexed.index()
                        : null;
                score.scoreLaterBuild(evalCase, registry, setup.before(), snapshot(setup.built()), build, indexUsed);
                scoreJoinedIndexFields(evalCase, score, registry, group, indexed, setup);
                score.scoreGroupCatalogues(evalCase, setup.before().group(), group, setup.notes(),
                        notesAfter(evalCase, build, registry, group), recordedNotes(client.called().subList(firstCall,
                                client.called().size())));
            }
        }
        score.scoreForms(evalCase, formsAnswered(), evalCalls(client.called().subList(firstCall,
                client.called().size())));
        score.scoreSurveyKinds(evalCase, replies(client.called().subList(firstCall, client.called().size()),
                "survey_feed"));
        scoreHeldBack(evalCase, score, build, feed, pipeline);
        return built;
    }

    // A manual read by section, begun as an agent begins it: its first field-reference section read, its fields as the
    // reference records them. Its event sections are read and proposed from a section at a time with the catalogue
    // ([#proposedBySection]).
    private void readBySection(final EvalScore score,
                               final String build,
                               final String feed,
                               final String title,
                               final String text) {
        final ManualOutline outline = ManualOutline.of(text);
        if (text.length() <= ManualThreshold.longManualChars(ManualThreshold.DEFAULT_WINDOW_TOKENS,
                new AiCompactionConfig())) {
            return;
        }
        final String manual = FeedDocNames.reference(feed, title) + ":";
        longManuals.add(new LongManual(manual, title, outline));
        outline.sections().stream()
                .filter(section -> section.kind() == SectionKind.FIELD_REFERENCE)
                .findFirst()
                .ifPresent(section -> readSection(score, build, manual, title, outline, section));
    }

    // A section of a long manual read through catalogue_event_types, checked to be given as the manual has it.
    private void readSection(final EvalScore score,
                             final String build,
                             final String manual,
                             final String title,
                             final ManualOutline outline,
                             final ManualSection section) {
        final Map<String, Object> read = agreed("catalogue_event_types", args("build", build, "section",
                manual + section.id()));
        if (!outline.text(section).equals(read.get("text"))) {
            score.problem("flow: section " + section.id() + " of '" + title + "' not given as the manual has it: "
                          + firstLines(String.valueOf(read)));
        }
    }

    // The proposals of the event types a long manual documents made as an agent makes them: each event section of
    // the chapters the user picks read in turn (the first read asks the pick: all chapters, or the case's
    // manual_chapters), then its event types proposed with section= (none: proposals=[]). The documented types are
    // those whose values the section gives, each in the first section giving them; the rest are given back, to be
    // proposed as for a manual read whole.
    private List<Map<String, Object>> proposedBySection(final Map<String, Object> evalCase,
                                                        final EvalScore score,
                                                        final String build,
                                                        final List<Long> raws,
                                                        final Map<String, Object> reading,
                                                        final List<Map<String, Object>> proposals) {
        final List<Map<String, Object>> rest = new ArrayList<>(proposals);
        final List<String> chapters = evalCase.get("manual_chapters") instanceof final List<?> named
                ? named.stream().map(String::valueOf).toList()
                : List.of();
        for (final LongManual manual : longManuals) {
            answering(pickingChapters(chapters));
            try {
                for (final ManualSection section : manual.outline().sections()) {
                    if (section.kind() != SectionKind.EVENT_REFERENCE
                        || !chapters.isEmpty() && chapters.stream().noneMatch(chapter -> String.join(" > ",
                            section.headingPath()).contains(chapter))) {
                        continue;
                    }
                    readSection(score, build, manual.prefix(), manual.title(), manual.outline(), section);
                    final String text = manual.outline().text(section).toLowerCase(Locale.ROOT);
                    // A documented type's section: the first giving every value it tests (a shared operation's,
                    // say, with its service's name).
                    final List<Map<String, Object>> fromSection = rest.stream()
                            .filter(proposal -> "documentation".equals(proposal.get("basis")))
                            .filter(proposal -> !documentedValues(proposal).isEmpty() && documentedValues(proposal)
                                    .stream()
                                    .allMatch(value -> Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(
                                            value.toLowerCase(Locale.ROOT)) + "(?![\\p{L}\\p{N}_])")
                                            .matcher(text)
                                            .find()))
                            .toList();
                    rest.removeAll(fromSection);
                    final Map<String, Object> proposed = json(CatalogueSteps.CATALOGUE, args("build", build,
                            "stream_ids", raws, "section", manual.prefix() + section.id(), "proposals", fromSection,
                            "reading", reading.isEmpty()
                                    ? null
                                    : reading));
                    if (!fromSection.isEmpty()) {
                        lastSectionProposed = proposed;
                    }
                    if (!fromSection.isEmpty() && (!Boolean.TRUE.equals(proposed.get("recorded"))
                                                   || proposed.get("refused") != null)) {
                        score.problem("catalogue_event_types refused section " + section.id() + "'s proposals: "
                                      + firstLines(String.valueOf(proposed.getOrDefault("refused",
                                proposed.getOrDefault("error", proposed.get("hint"))))));
                    }
                }
            } finally {
                client.answeringWith(McpTestClient::agree);
            }
        }
        return rest;
    }

    // The values a proposal's conditions test a field for, not negated.
    private static List<String> documentedValues(final Map<String, Object> proposal) {
        final List<String> out = new ArrayList<>();
        for (final Map<String, Object> way : list(proposal, "recognised_by")) {
            for (final Map<String, Object> condition : list(way, "when")) {
                if (Boolean.TRUE.equals(condition.get("not"))) {
                    continue;
                }
                if (condition.get("equals") != null) {
                    out.add(String.valueOf(condition.get("equals")));
                }
                if (condition.get("one_of") instanceof final List<?> values) {
                    values.forEach(value -> out.add(String.valueOf(value)));
                }
            }
        }
        return out;
    }

    // A user who picks these chapters of a long manual (all where none are named) and agrees to the rest.
    private static Function<ElicitFormRequest, ElicitResult> pickingChapters(final List<String> chapters) {
        return form -> {
            final ElicitResult agreed = McpTestClient.agree(form);
            if (!form.message().contains(MANUAL_PICK)) {
                return agreed;
            }
            final Map<String, Object> content = new LinkedHashMap<>(agreed.content());
            if (form.requestedSchema().get("properties") instanceof final Map<?, ?> fields) {
                fields.forEach((name, field) -> {
                    if (field instanceof final Map<?, ?> schema && schema.get("items") instanceof final Map<?, ?> items
                        && McpTestClient.choices(items) instanceof final List<?> options
                        && options.contains(ALL_CHAPTERS)) {
                        content.put(String.valueOf(name), chapters.isEmpty()
                                ? List.of(ALL_CHAPTERS)
                                : options.stream()
                                        .map(String::valueOf)
                                        .filter(option -> chapters.stream().anyMatch(option::contains))
                                        .toList());
                    } else if (field instanceof final Map<?, ?> schema && "string".equals(schema.get("type"))) {
                        content.put(String.valueOf(name), "");
                    }
                });
            }
            return new ElicitResult(ElicitResult.Action.ACCEPT, content, null);
        };
    }

    /// A document cut into the parts an agent sends it in over /mcp, each of at most [#MANUAL_PART_CHARS]
    /// characters and ending at a line's end where it can: one part for a document that fits.
    ///
    /// @param text The document's text.
    /// @return Its parts, which joined are the text.
    static List<String> manualParts(final String text) {
        final List<String> parts = new ArrayList<>();
        int at = 0;
        while (text.length() - at > MANUAL_PART_CHARS) {
            final int lineEnd = text.lastIndexOf('\n', at + MANUAL_PART_CHARS - 1);
            final int end = lineEnd > at
                    ? lineEnd + 1
                    : at + MANUAL_PART_CHARS;
            parts.add(text.substring(at, end));
            at = end;
        }
        parts.add(text.substring(at));
        return parts;
    }

    /// Notes the size of each call a case names to be measured (`measure: [record_source_notes,
    /// catalogue_event_types]`): its arguments and its result in characters as sent and given, its status, what its
    /// arguments held (proposals, an alignment, a confirmation), and for a result given in outline its whole size and
    /// each outlined part's, measured from the saved file as the call returned ([McpTestClient#measureSaved]). For
    /// the long manuals' cases (167 to 169): what an agent would send and be given, with no model.
    ///
    /// @param evalCase The case.
    /// @param score    Its score, the sizes added as notes.
    @SuppressWarnings("unchecked")
    void noteSizes(final Map<String, Object> evalCase, final EvalScore score) {
        final List<String> measured = EvalCases.strings(evalCase.get("measure"));
        if (measured.isEmpty() || client == null) {
            return;
        }
        final List<McpTestClient.Called> calls = client.called();
        for (int i = 0; i < calls.size(); i++) {
            final McpTestClient.Called call = calls.get(i);
            if (!measured.contains(call.tool()) || call.result() == null) {
                continue;
            }
            final String text = McpTestClient.text(call.result());
            final String arguments = JsonUtil.writeValueAsString(NullSafe.map(call.arguments()), false);
            final List<String> given = NullSafe.map(call.arguments()).keySet().stream()
                    .filter(key -> List.of("proposals", "confirm", "documented_alignment", "documented",
                            "documents", "fields").contains(key))
                    .toList();
            final StringBuilder sb = new StringBuilder("size: ").append(call.tool()).append(" call ").append(i + 1)
                    .append(given.isEmpty()
                            ? ""
                            : " " + given).append(": arguments ").append(arguments.length()).append(" chars, result ")
                    .append(text.length()).append(" chars");
            if (Boolean.TRUE.equals(call.result().isError())) {
                sb.append(", refused: ").append(firstLines(text));
            } else {
                try {
                    final Map<String, Object> answer = JsonUtil.readValue(text, Map.class);
                    sb.append(", status ").append(answer.get("status"));
                    if (answer.get("whole_result") instanceof final Map<?, ?> note) {
                        // Measured as the call returned: a later call of the tool saves over the file.
                        final Map<String, Object> sizes = client.savedSizes(i);
                        sb.append(", outlined; whole ").append(sizes.get("whole"));
                        for (final Object part : NullSafe.list((List<Object>) note.get("outlined"))) {
                            sb.append(", ").append(part).append(' ').append(sizes.get(String.valueOf(part)));
                        }
                    }
                } catch (final RuntimeException e) {
                    sb.append(", not JSON");
                }
            }
            score.note(sb.toString());
        }
    }

    // The case's held-back records (expected.held_back), never shown to the agent, checked through the finished
    // translation: stored in the feed once everything else is scored, processed by the build's pipeline, and the
    // events written of them scored ([EvalScore#scoreHeldBack]).
    private void scoreHeldBack(final Map<String, Object> evalCase,
                               final EvalScore score,
                               final String build,
                               final String feed,
                               final String pipeline) {
        final Object given = EvalCases.map(evalCase.get("expected")).get("held_back");
        final List<Map<String, Object>> entries = given instanceof final List<?> several
                ? several.stream().map(EvalCases::map).toList()
                : given == null
                        ? List.of()
                        : List.of(EvalCases.map(given));
        // A user's name held split from its domain where the user chose that for the build's translation.
        score.idsSplit(pipelineXslts(pipeline).stream()
                .anyMatch(xslt -> KeptMapping.readBlock(readXslt(xslt).getDescription(), DOMAIN_CHOSEN)
                        .map(chosen -> chosen.containsValue(SPLIT))
                        .orElse(false)));
        for (final Map<String, Object> entry : entries) {
            final long stream = upload(feed, String.valueOf(entry.get("records")));
            final List<String> records = new ArrayList<>();
            final List<Boolean> validity = new ArrayList<>();
            translated(pipeline, stream, records, validity);
            // An event type kept from the documentation: the catalogue's check of the held-back stream says which
            // event types recognise its records.
            final boolean documented = Boolean.TRUE.equals(entry.get("from_documentation"));
            score.scoreHeldBack(entry, records, validity, documented || entry.get("named_records") != null
                    ? catalogueOf(build)
                    : null, documented
                    ? map(json(CatalogueSteps.CATALOGUE, args("build", build, "stream_ids", List.of(stream))), "check")
                    : null);
        }
        // The case's lines beyond the sample of the event type the whole feed's search found (expected.found_beyond),
        // taken from its beyond_sample text: stored again as a stream of their own, translated and checked.
        final Map<String, Object> beyond = EvalCases.map(EvalCases.map(evalCase.get("expected")).get("found_beyond"));
        final String text = EvalCases.beyondSample(evalCase);
        if (!beyond.isEmpty() && text != null) {
            final String picked = String.join("", text.lines()
                    .filter(line -> line.contains(String.valueOf(beyond.get("lines_with"))))
                    .map(line -> line + "\n")
                    .toList());
            final long stream = upload(feed, picked);
            final List<String> records = new ArrayList<>();
            translated(pipeline, stream, records, new ArrayList<>());
            score.scoreFoundBeyond(beyond, records, catalogueOf(build), map(json(CatalogueSteps.CATALOGUE, args(
                    "build", build, "stream_ids", List.of(stream))), "check"));
        }
    }

    // The Events records the build's pipeline writes of a stream, each with its validity against the schema.
    private void translated(final String pipeline,
                            final long stream,
                            final List<String> records,
                            final List<Boolean> validity) {
        final Map<String, Object> processed = process(pipeline, List.of(stream));
        for (final Map<String, Object> written : list(processed, "streams")) {
            for (final Object id : (List<?>) written.getOrDefault("events", List.of())) {
                for (final String record : readEvents(number(id), 0, READ_EVENTS).records()) {
                    records.add(record);
                    final Map<String, Object> checked = json("check_events", args("events_xml", record));
                    validity.add(checked.get("schema") instanceof final Map<?, ?> schema
                                 && Boolean.TRUE.equals(schema.get("valid")));
                }
            }
        }
    }

    // A reference build's EventSource values settled in the draft's forms as an agent settles them
    // (`reference.event_source`, case 157): a draft lists the parts' stream meta headers; each draft of `refused`
    // (its `arguments` over the case's) must be refused saying its `says`; then the draft with the case's
    // `arguments` (the headers matched, the agent's suggestions, its standardised values) has its forms answered by
    // `forms` ([#answeredBy]). The drafted mapping's common entries at the `carried` paths go into the reference
    // mapping in place of any it has there, as an agent saves the draft's EventSource values.
    @SuppressWarnings("unchecked")
    private Map<String, Object> withDraftedEventSource(final EvalScore score,
                                                       final String build,
                                                       final List<Long> raws,
                                                       final Object splitter,
                                                       final Map<String, Object> mapping,
                                                       final Map<String, Object> eventSource) {
        final Map<String, Object> base = args("build", build, "stream_ids", raws, "splitter", splitter);
        final Map<String, Object> listed = json("draft_translation_mapping", base);
        if (listed.get("meta_headers") == null) {
            score.problem("the draft listed no stream meta headers: " + firstLines(String.valueOf(listed.get(
                    "notes"))));
        }
        final Map<String, Object> given = EvalCases.map(eventSource.get("arguments"));
        for (final Map<String, Object> refused : EvalCases.maps(eventSource.get("refused"))) {
            final Map<String, Object> arguments = new LinkedHashMap<>(base);
            arguments.putAll(given);
            arguments.putAll(EvalCases.map(refused.get("arguments")));
            final CallToolResult tried = client.call("draft_translation_mapping", arguments);
            final String text = McpTestClient.text(tried);
            final String says = String.valueOf(refused.get("says"));
            if (!tried.isError() || !text.contains(says)) {
                score.problem("the draft with " + refused.get("arguments") + " was not refused saying " + says + ": "
                              + firstLines(text));
            }
        }
        final Map<String, String> answers = new LinkedHashMap<>();
        EvalCases.map(eventSource.get("forms")).forEach((field, answer) -> answers.put(field, String.valueOf(answer)));
        final Map<String, Object> arguments = new LinkedHashMap<>(base);
        arguments.putAll(given);
        final Map<String, Object> drafted;
        answering(form -> answeredBy(form, answers));
        try {
            drafted = json("draft_translation_mapping", arguments);
        } finally {
            answering(choosing("Keep as is"));
        }
        dump("draft with the EventSource values", drafted);
        final List<String> carried = EvalCases.strings(eventSource.get("carried"));
        final List<Map<String, Object>> draftedCommon = list(map(drafted, "mapping"), "common");
        final List<Map<String, Object>> common = new ArrayList<>(EvalCases.maps(mapping.get("common")));
        common.removeIf(entry -> carried.contains(String.valueOf(entry.get("path"))));
        for (final String path : carried) {
            final List<Map<String, Object>> entries = draftedCommon.stream()
                    .filter(entry -> path.equals(entry.get("path")))
                    .toList();
            if (entries.isEmpty()) {
                score.problem("the draft wrote no " + path + " from the answers to its EventSource forms");
            }
            common.addAll(entries);
        }
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        out.put("common", common);
        return out;
    }

    // A form answered from a case's answers: each field named, or titled, by an answer takes it (where the field
    // offers choices, the first starting with it, e.g. "Accept all" for "Accept all 2"); every other field as a user
    // agreeing answers it (McpTestClient.agree: its default, else its first choice).
    private static ElicitResult answeredBy(final ElicitFormRequest form, final Map<String, String> answers) {
        final Map<String, Object> content = new LinkedHashMap<>(McpTestClient.agree(form).content());
        if (form.requestedSchema().get("properties") instanceof final Map<?, ?> fields) {
            fields.forEach((name, field) -> {
                final Map<?, ?> definition = field instanceof final Map<?, ?> schema
                        ? schema
                        : Map.of();
                final String answer = answers.containsKey(String.valueOf(name))
                        ? answers.get(String.valueOf(name))
                        : answers.get(String.valueOf(definition.get("title")));
                if (answer != null) {
                    final Object chosen = McpTestClient.choices(definition) instanceof final List<?> options
                            ? options.stream()
                            .map(String::valueOf)
                            .filter(option -> option.startsWith(answer))
                            .findFirst()
                            .orElse(answer)
                            : answer;
                    content.put(String.valueOf(name), chosen);
                }
            });
        }
        return new ElicitResult(ElicitResult.Action.ACCEPT, content, null);
    }

    // A new version of a feed of no groups, as an agent starts one (`new_version`): what the promoted pipeline
    // left to its catch-all grouped from the feed's Error streams by review_coverage, the vendor references kept
    // beside it read, and the pipeline copied into the build as its new version (its XSLT and converter with it, its
    // source notes carried in), under the names a new version is given.
    private Copied newVersionOf(final EvalScore score, final String build, final Setup setup) {
        final String promoted = setup.built().pipeline();
        final Map<String, Object> review = json("review_coverage", args("pipeline_uuid", promoted, "follow_on",
                false));
        if (list(map(review, "uncatalogued"), "shapes").isEmpty()) {
            score.problem("review_coverage found nothing the promoted pipeline's catch-all caught: "
                          + firstLines(jsonOf(review)));
        }
        readReferencesNear(folderOf(promoted), setup.feed());
        final Map<String, Object> copied = agreed("copy_pipeline", args("build", build, "source_uuid", promoted,
                "new_name", setup.built().pipelineName() + "-V1.1"));
        final String xslt = list(copied, "copied_documents").stream()
                .filter(doc -> "XSLT".equals(doc.get("type")))
                .map(doc -> (String) doc.get("uuid"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The new version has no XSLT of its own: " + copied));
        return new Copied(uuidOf(copied), (String) copied.get("name"), xslt);
    }

    // The vendor references kept beside a feed (`<feed> - Reference - <title>`), in the folder given or the nearest
    // above it holding any, each read with read_document as an agent reads one.
    private void readReferencesNear(final String folderPath, final String feed) {
        final String prefix = feed + " - Reference - ";
        String path = folderPath;
        while (path != null && path.contains("/")) {
            final Optional<ExplorerNode> folder = findFolder(path);
            if (folder.isPresent()) {
                final List<ExplorerNode> references = securityContext.asProcessingUserResult(() ->
                                explorerNodeService.getChildren(folder.get().getDocRef()))
                        .stream()
                        .filter(node -> DocumentationDoc.TYPE.equals(node.getType())
                                        && node.getName().startsWith(prefix))
                        .toList();
                if (!references.isEmpty()) {
                    references.forEach(node -> McpTestClient.text(client.call("read_document", args("uuid",
                            node.getUuid()))));
                    return;
                }
            }
            path = path.substring(0, path.lastIndexOf('/'));
        }
    }

    /// The feed's source notes once a later build is done, for [EvalScore#scoreGroupCatalogues]: those promotion
    /// wrote back beside the group's pipeline for a case that promotes, else the build's own.
    ///
    /// @param evalCase The case.
    /// @param build    The build.
    /// @param registry The registry scored, or null.
    /// @param group    The build's source type group.
    /// @return The notes' JSON block, or null when none is found.
    Map<String, Object> notesAfter(final Map<String, Object> evalCase,
                                   final String build,
                                   final Map<String, Object> registry,
                                   final String group) {
        try {
            if (promotes(evalCase)) {
                final String folder = groupPipelineFolder(registry, group);
                return folder == null
                        ? null
                        : notesNear(folder);
            }
            return notesOf(build);
        } catch (final AssertionError | RuntimeException e) {
            // No notes doc (a build that never recorded any): scored as none.
            return null;
        }
    }

    /// @param calls A build's calls.
    /// @param tool  A tool.
    /// @return The JSON reply of each call of the tool among them that answered in JSON.
    static List<Map<String, Object>> replies(final List<McpTestClient.Called> calls, final String tool) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final McpTestClient.Called call : calls) {
            if (!tool.equals(call.tool()) || call.result() == null) {
                continue;
            }
            if (call.result().structuredContent() instanceof final Map<?, ?> json) {
                out.add((Map<String, Object>) json);
            } else {
                try {
                    out.add(JsonUtil.readValue(McpTestClient.text(call.result()), Map.class));
                } catch (final RuntimeException e) {
                    // Not JSON (a refusal's text): no reply to read.
                }
            }
        }
        return out;
    }

    /// @param calls A build's calls.
    /// @return The arguments of each record_source_notes call among them, for [EvalScore#scoreGroupCatalogues].
    static List<Map<String, Object>> recordedNotes(final List<McpTestClient.Called> calls) {
        return calls.stream()
                .filter(call -> "record_source_notes".equals(call.tool()) && call.arguments() != null)
                .map(McpTestClient.Called::arguments)
                .toList();
    }

    /// The names the mapping an XSLT keeps (in its description) gives its `events` rules, for
    /// [EvalScore#scoreRuleNames].
    ///
    /// @param xslt The XSLT's UUID, or null.
    /// @return The rules' names, in order; null when there is no XSLT or it keeps no mapping.
    @SuppressWarnings("unchecked")
    List<String> ruleNames(final String xslt) {
        if (xslt == null) {
            return null;
        }
        return KeptMapping.readMapping(readXslt(xslt).getDescription())
                .map(kept -> kept.payload().get("mapping") instanceof final Map<?, ?> mapping
                             && mapping.get("events") instanceof final List<?> rules
                        ? ((List<Map<String, Object>>) rules).stream()
                                .map(rule -> String.valueOf(rule.get("name")))
                                .toList()
                        : List.<String>of())
                .orElse(null);
    }

    // The case's own text converter saved in the build (once): its code as given, the CSV header splitter, or the
    // one profile_sample gives for the sample; its UUID.
    private String saveConverter(final String build,
                                 final String feed,
                                 final Map<String, Object> reference,
                                 final List<String> samples) {
        final String converter = (String) reference.get("converter");
        String code = "csv_header".equals(converter)
                ? CSV_SPLITTER
                : converter;
        if ("profile".equals(converter)) {
            // The server's own: the text converter profile_sample gives for the sample.
            code = (String) map(json("profile_sample", args("sample", samples.getFirst())), "text_converter")
                    .get("code");
        }
        return uuidOf(agreed("save_text_converter", args("build", build, "name", feed, "converter_type",
                reference.getOrDefault("converter_type", "DATA_SPLITTER"), "code", code)));
    }

    // catalogue_event_types confirms the case's reference catalogue before the translation, as an agent and its user
    // would: each event type proposed (as the agent's: the reference's user_confirmed basis is the user's form's to
    // give), the catalogue checked against the sample with nothing refused, then every set and the catch-all
    // confirmed by the user in their forms; the build's catalogue is then scored ([EvalScore#scoreCatalogue]) from
    // its source notes, not the reference.
    @SuppressWarnings("unchecked")
    private void confirmCatalogue(final Map<String, Object> evalCase,
                                  final EvalScore score,
                                  final String build,
                                  final List<Long> raws,
                                  final Map<String, Object> mapping) {
        final Map<String, Object> catalogue = EvalCatalogues.reference(evalCase);
        if (catalogue == null) {
            return;
        }
        // The records read as the reference mapping reads them (its extractions, pairs and held fields), as a
        // source with no mapping saved yet gives its reading.
        final Map<String, Object> reading = new LinkedHashMap<>();
        for (final String key : READING_KEYS) {
            if (mapping != null && mapping.get(key) != null) {
                reading.put(key, mapping.get(key));
            }
        }
        // Listed first, as an agent starts: a next version's build starts from the promoted catalogue (eval case
        // 70), whose event types are kept as they are, only the reference's others added.
        // A build on a feed a pipeline translates already is asked first how it starts: the
        // reference is the case's whole mapping, so a new translation is drafted.
        client.answeringWith(choosing("Draft a new translation"));
        final Map<String, Object> listed;
        try {
            listed = json(CatalogueSteps.CATALOGUE, args("build", build, "stream_ids", raws, "reading",
                    reading.isEmpty()
                            ? null
                            : reading));
        } finally {
            client.answeringWith(McpTestClient::agree);
        }
        final Set<Object> kept = new HashSet<>();
        list(map(listed, "catalogue"), "event_types").forEach(type -> kept.add(type.get("type_id")));
        final List<Map<String, Object>> proposals = new ArrayList<>();
        for (final Map<String, Object> type : (List<Map<String, Object>>) catalogue.get("event_types")) {
            if (kept.contains(type.get("type_id"))) {
                continue;
            }
            final Map<String, Object> proposal = new LinkedHashMap<>(type);
            proposal.put("op", "add");
            proposal.remove("status");
            if ("user_confirmed".equals(proposal.get("basis"))) {
                proposal.put("basis", "agent_knowledge");
            }
            proposals.add(proposal);
        }
        // A long manual's documented event types proposed a section at a time, the rest together after.
        final List<Map<String, Object>> rest = longManuals.isEmpty()
                ? proposals
                : proposedBySection(evalCase, score, build, raws, reading, proposals);
        // Every type proposed from a section: the catalogue listed again for its whole check (a section's proposals
        // give the check of their own event types alone).
        final Map<String, Object> checked = rest.isEmpty()
                ? Map.of("recorded", lastSectionProposed.isEmpty() || Boolean.TRUE.equals(lastSectionProposed.get(
                "recorded")), "check", (lastSectionProposed.isEmpty()
                ? listed
                : json(CatalogueSteps.CATALOGUE, args("build", build, "stream_ids", raws, "reading",
                        reading.isEmpty()
                                ? null
                                : reading))).getOrDefault("check", Map.of()))
                : json(CatalogueSteps.CATALOGUE, args("build", build, "stream_ids", raws, "proposals", rest,
                        "reading", reading.isEmpty()
                                ? null
                                : reading));
        if (!Boolean.TRUE.equals(checked.get("recorded")) || checked.get("refused") != null) {
            score.problem("catalogue_event_types refused the reference catalogue: " + firstLines(String.valueOf(
                    checked.getOrDefault("refused", checked.get("hint")))));
            return;
        }
        answering(choosing("Accept all"));
        Map<String, Object> confirmed = Map.of();
        final Map<String, Object> referenceAlignment = EvalCases.map(EvalCases.map(evalCase.get("reference"))
                .get(CatalogueSteps.DOCUMENTED_ALIGNMENT));
        boolean labelsGiven = false;
        for (int set = 0; set < CATALOGUE_SETS && !"confirmed".equals(confirmed.get("status")); set++) {
            // The documented step, once the sampled event types are confirmed: the case's alignment of its
            // documentation (reference.documented_alignment), a page at a time (the labels once, each page's own
            // looser matches and examples), else nothing aligned.
            final Object alignment = CatalogueSteps.DOCUMENTED_STEP.equals(confirmed.get("status"))
                    ? pageAlignment(referenceAlignment, confirmed, labelsGiven)
                    : null;
            labelsGiven |= alignment != null;
            confirmed = json(CatalogueSteps.CATALOGUE, args("build", build, "stream_ids", raws, "confirm", true,
                    "catch_all", Map.of("allow_unknown", "records no event type recognises"),
                    CatalogueSteps.DOCUMENTED_ALIGNMENT, alignment));
        }
        answering(choosing("Keep as is"));
        if (!"confirmed".equals(confirmed.get("status"))) {
            score.problem("catalogue_event_types confirmed nothing: " + firstLines(String.valueOf(confirmed)));
        }
        // Records found beyond the sample join it once confirmed: the check counted again after, for a case scoring
        // them.
        final boolean beyond = EvalCases.map(EvalCases.map(evalCase.get("expected")).get("catalogue"))
                .containsKey("found_beyond_sample");
        final Map<String, Object> lastCheck = beyond
                ? map(json(CatalogueSteps.CATALOGUE, args("build", build, "stream_ids", raws)), "check")
                : map(checked, "check");
        score.scoreCatalogue(evalCase, catalogueOf(build), lastCheck);
    }

    // The reference alignment for the documented step's page laid out: the labels unless given already, and the
    // looser matches and examples of the page's types only (each listed in `documented` by its TypeId first).
    @SuppressWarnings("unchecked")
    private static Map<String, Object> pageAlignment(final Map<String, Object> reference,
                                                     final Map<String, Object> step,
                                                     final boolean labelsGiven) {
        final List<String> lines = step.get("documented") instanceof final List<?> documented
                ? documented.stream().map(String::valueOf).toList()
                : List.of();
        final Predicate<Object> onPage = typeId -> lines.stream().anyMatch(line ->
                line.equals(String.valueOf(typeId)) || line.startsWith(typeId + " ") || line.startsWith(typeId + ":"));
        final Map<String, Object> out = new LinkedHashMap<>();
        reference.forEach((key, value) -> {
            if ("labels".equals(key)) {
                if (!labelsGiven) {
                    out.put(key, value);
                }
            } else if (("examples".equals(key) || "same".equals(key)) && value instanceof final List<?> entries) {
                out.put(key, ((List<Map<String, Object>>) entries).stream()
                        .filter(entry -> onPage.test(entry.getOrDefault("type_id", entry.get("documented"))))
                        .toList());
            } else {
                out.put(key, value);
            }
        });
        return out;
    }

    // The case's data in the feed: its streams of parts stored as the proxy aggregated them, its files on the user's
    // disk sent whole by the upload command (their bytes, not text), or its samples uploaded.
    private List<Long> uploadData(final Map<String, Object> evalCase, final String feed, final List<String> samples) {
        final List<Long> raws = new ArrayList<>();
        final List<EvalCases.SampleFile> files = EvalCases.files(evalCase);
        final List<List<EvalCases.StreamPart>> streams = EvalCases.streams(evalCase);
        // Each stream created when its generator planned it, its later streams' times worked out with them.
        final List<Long> createTimes = EvalCases.createTimes(streams, EvalCases.laterStreams(evalCase),
                System.currentTimeMillis());
        laterCreateTimes = List.copyOf(createTimes.subList(streams.size(), createTimes.size()).stream()
                .map(time -> Objects.requireNonNullElse(time, NOT_PLANNED))
                .toList());
        if (!streams.isEmpty()) {
            for (int i = 0; i < streams.size(); i++) {
                final Long createMs = createTimes.get(i);
                raws.add(createMs == null
                        ? storeParts(feed, feedParts(feed, streams.get(i)))
                        : storeParts(feed, feedParts(feed, streams.get(i)), createMs));
            }
        } else if (!files.isEmpty()) {
            for (final EvalCases.SampleFile file : files) {
                raws.add(uploadFile(feed, file));
            }
        } else {
            for (final String sample : samples) {
                raws.add(upload(feed, sample));
            }
        }
        return raws;
    }

    // The aggregated feed surveyed (its source type field named, unless the registry beside the feed says it), then
    // record_source_types: the table (with the case's rows, if any) shown right above the form where the user puts the
    // group's source types in the group and names it, and the registry written; then the group surveyed.
    private void recordSourceTypes(final String build,
                                   final String feed,
                                   final Map<String, Object> sourceTypes) {
        json("survey_feed", args("feed", feed, "build", build, "source_type_field", sourceTypes.get("field")));
        answering(grouping(strings(sourceTypes, "source_types"), (String) sourceTypes.get("group")));
        // One call: the table shown right above the scope form.
        final Map<String, Object> written = json("record_source_types", args("build", build, "feed", feed,
                "rows", sourceTypes.get("rows"), "patterns", sourceTypes.get("patterns"),
                "group", sourceTypes.get("group")));
        if (written.get("registry") == null) {
            throw new AssertionError("record_source_types wrote no registry: " + firstLines(String.valueOf(written)));
        }
        // The census first, then the survey of the group, as an agent goes on: a
        // build on a promoted feed processes nothing until its sample is read as sampled for the group.
        json("survey_feed", args("feed", feed, "build", build));
    }

    // A user who puts these source types in the build's group, named so, keeps the Ids as they are when the
    // translation asks, and agrees to everything else (the group's Events into the feed's, a new version's names as
    // proposed).
    private static Function<ElicitFormRequest, ElicitResult> grouping(final List<String> sourceTypes,
                                                                      final String group) {
        final Function<ElicitFormRequest, ElicitResult> scoping = TestE2eSourceTypeGroups.scopeOf(sourceTypes,
                group);
        final Function<ElicitFormRequest, ElicitResult> keeping = choosing("Keep as is");
        return form -> form.message().contains(TestE2eSourceTypeGroups.SCOPE_FORM)
                ? scoping.apply(form)
                : keeping.apply(form);
    }

    // The user's answers, each form and its answer kept.
    private void answering(final Function<ElicitFormRequest, ElicitResult> user) {
        client.answeringWith(form -> {
            final ElicitResult answer = form.message().startsWith(CHANGE_SIDES_QUESTION) && !changeSides.isEmpty()
                    ? choosing(changeSides.toArray(String[]::new)).apply(form)
                    : user.apply(form);
            final Map<String, Object> answered = new LinkedHashMap<>();
            answered.put("message", form.message());
            answered.put("content", answer.content());
            answered.put("options", formOptions(form.requestedSchema()));
            synchronized (formsAnswered) {
                formsAnswered.add(answered);
            }
            return answer;
        });
    }

    // The ERROR lines the build's processing of its sample logged, in the Error streams the gate names.
    private int errorLines(final Map<String, Object> gate) {
        int errorLines = 0;
        for (final Map<String, Object> stream : list(gate, "streams")) {
            for (final long errors : ids(stream, "errors")) {
                final String logged = storedText(errors);
                errorLines += (int) logged.lines().filter(line -> ERROR_LINE.matcher(line).find()).count();
            }
        }
        return errorLines;
    }

    // The group's build scored: the registry given, the records its pipeline passed over (told as the tools tell
    // them, by the registry over the raw records, its XSLT logging nothing of them) and what it logged processing
    // the feed (its ERROR lines, counted before promotion).
    private void scoreSourceTypes(final Map<String, Object> evalCase,
                                  final EvalScore score,
                                  final Map<String, Object> registry,
                                  final Map<String, Object> gate,
                                  final int errorLines,
                                  final String group,
                                  final List<Long> raws) {
        final Long passedOver = registry == null || group == null || list(gate, "streams").isEmpty()
                ? null
                : passedOver(registry, group, coveredByFilters(raws));
        score.scoreSourceTypes(evalCase, registry, passedOver, errorLines);
    }

    /// The raw streams of a build's that its processor filters cover ([EvalScore#theBuildsRaws]): those some
    /// processor filter in Stroom (not deleted) selects, within the filter's create time bounds as its tracker
    /// applies them (a feed-wide filter's `created_after` is its minimum create time, not a term of its
    /// expression: else a latest 48 hours' filter counts as covering the whole feed), every case
    /// starting from an empty Stroom; all of them when no filter selects any.
    ///
    /// @param raws The raw streams found in the build's feeds.
    /// @return The raw streams to score the build's raw-stream checks on.
    List<Long> coveredByFilters(final List<Long> raws) {
        return EvalScore.theBuildsRaws(raws, filtersSelect());
    }

    /// The Events streams a case's index is verified on ([EvalScore#indexedStreams]): every one of the build's, or
    /// those its processor filters select (the indexing filter's) where the case scores its index on the streams
    /// indexed.
    ///
    /// @param evalCase The case.
    /// @param events   The build's Events streams.
    /// @return The Events streams to verify the index on.
    List<Long> indexedStreams(final Map<String, Object> evalCase, final List<Long> events) {
        return EvalScore.indexesIndexedStreams(evalCase)
                ? EvalScore.indexedStreams(evalCase, events, filtersSelect())
                : List.copyOf(events);
    }

    /// The documents a case's index must hold: the case's `records`, or, where the case scores its index on the
    /// streams indexed ([EvalScore#indexesIndexedStreams]), every event of those streams.
    ///
    /// @param evalCase The case.
    /// @param indexed  The Events streams the index is verified on ([#indexedStreams]).
    /// @return How many documents the index must hold for them.
    int indexedDocuments(final Map<String, Object> evalCase, final List<Long> indexed) {
        if (!EvalScore.indexesIndexedStreams(evalCase)) {
            return ((Number) map(evalCase, "expected").get("records")).intValue();
        }
        int documents = 0;
        for (final long stream : indexed) {
            // The stream's count, as fetch_events gives it; else its events read, every one.
            final Integer total = readEvents(stream, 0, 1).total();
            documents += total != null
                    ? total
                    : readEvents(stream, 0, Integer.MAX_VALUE).records().size();
        }
        return documents;
    }

    /// A build's calls as [EvalScore#buildIndexes] reads them: each with its arguments and its result as JSON, a
    /// refused call's empty.
    ///
    /// @param calls The build's calls, in the order made.
    /// @return The calls.
    List<EvalScore.IndexCall> indexCalls(final List<McpTestClient.Called> calls) {
        return calls.stream()
                .map(call -> new EvalScore.IndexCall(call.tool(), NullSafe.map(call.arguments()),
                        call.result() == null || Boolean.TRUE.equals(call.result().isError())
                                ? Map.of()
                                : callJson(call)))
                .toList();
    }

    /// Searches index docs for a build's Events with verify_index, newest first, as an agent's run is scored once its
    /// build is promoted: each given its indexing pipeline where known ([EvalScore#buildIndexes]), so the plan kept
    /// with its XSLT is read and the checks by event type run (the documents alone are no pass), and one that is gone
    /// (a test index tidied away) passed over.
    ///
    /// @param build     The build.
    /// @param indexes   The index docs, in the order named.
    /// @param backend   `lucene` or `elasticsearch`.
    /// @param streams   The Events streams indexed.
    /// @param documents The documents they give.
    /// @return The first index doc whose verification passed, or null, with each search that didn't pass.
    IndexSearch searchIndexes(final String build,
                              final List<EvalScore.BuildIndex> indexes,
                              final String backend,
                              final List<Long> streams,
                              final int documents) {
        final List<String> failed = new ArrayList<>();
        for (final EvalScore.BuildIndex index : indexes.reversed()) {
            final Map<String, Object> arguments = new LinkedHashMap<>(args("build", build, "index_uuid",
                    index.uuid(), "backend", backend, "stream_ids", streams, "expected_documents", documents,
                    "fields", List.of("StreamId", "EventId")));
            if (index.pipeline() != null) {
                arguments.put("pipeline_uuid", index.pipeline());
            }
            final Map<String, Object> verified;
            try {
                verified = agreed("verify_index", arguments);
            } catch (final AssertionError | RuntimeException e) {
                failed.add(index.name() + ": " + firstLines(e.getMessage()));
                continue;
            }
            if (Boolean.TRUE.equals(verified.get("passed"))) {
                return new IndexSearch(index.uuid(), failed);
            }
            failed.add(index.name() + ": " + verified.get("checks") + (verified.get("partial") == null
                    ? ""
                    : " (partial: " + verified.get("partial") + ")"));
        }
        return new IndexSearch(null, failed);
    }

    // The streams the processor filters in Stroom (not deleted) select, within each filter's create time bounds as
    // its tracker applies them, every case starting from an empty Stroom.
    private Set<Long> filtersSelect() {
        final Set<Long> covered = new HashSet<>();
        final List<ProcessorFilter> filters = asUser(admin, () -> processorFilterService.find(
                        new ExpressionCriteria(ExpressionOperator.builder().build())).getValues().stream()
                .filter(filter -> !filter.isDeleted() && filter.getQueryData() != null
                                  && filter.getQueryData().getExpression() != null)
                .toList());
        for (final ProcessorFilter filter : filters) {
            asUser(admin, () -> metaService.find(new FindMetaCriteria(filter.getQueryData().getExpression()))
                    .getValues()).stream()
                    .filter(meta -> EvalScore.withinCreateTimes(meta.getCreateMs(), filter.getMinMetaCreateTimeMs(),
                            filter.getMaxMetaCreateTimeMs()))
                    .map(Meta::getId)
                    .forEach(covered::add);
        }
        return covered;
    }

    // The raw records of source types outside the group, by the registry's source type field and rows (the first
    // match winning; a part's meta for a meta: field), as review_coverage tells them.
    private long passedOver(final Map<String, Object> registry, final String group, final List<Long> raws) {
        final List<String> types = new ArrayList<>();
        list(registry, "rows").stream()
                .filter(row -> group.equalsIgnoreCase(String.valueOf(row.get("group"))))
                .forEach(row -> types.add(String.valueOf(row.get("name"))));
        return passedOverOutside(registry, types, raws);
    }

    /// The raw records of source types outside a set of them, by the registry's source type field and rows (the
    /// first match winning; a part's meta for a meta: field), as review_coverage tells them: what a group's pipeline
    /// passes over, its XSLT logging nothing of them.
    ///
    /// @param registry The registry, as [SourceTypeRegistry#read] reads it.
    /// @param types    The source types kept, by row name.
    /// @param raws     The raw streams.
    /// @return The records of the other source types.
    long passedOverOutside(final Map<String, Object> registry, final List<String> types, final List<Long> raws) {
        final String field = String.valueOf(registry.get("field"));
        final SourceTypeScope scope = new SourceTypeScope(null, field, SourceTypeRegistry.rows(registry), types);
        long passed = 0;
        for (final long raw : raws) {
            for (final StoredPart part : storedParts(raw)) {
                final SourceTypeScope.Filtered filtered = scope.byPart()
                        ? scope.filter(part.text(), SourceTypeMeta.partFields(field, part.attributes()))
                        : scope.filter(part.text());
                passed += filtered.passedOver().values().stream().mapToLong(Integer::longValue).sum();
            }
        }
        return passed;
    }

    // A stream's parts, each with its receipt headers and the case's feed as its Feed.
    private static List<Map.Entry<Map<String, String>, String>> feedParts(final String feed,
                                                                         final List<EvalCases.StreamPart> parts) {
        final List<Map.Entry<Map<String, String>, String>> out = new ArrayList<>();
        for (final EvalCases.StreamPart part : parts) {
            final Map<String, String> meta = new LinkedHashMap<>(part.meta());
            meta.put("Feed", feed);
            out.add(Map.entry(meta, part.text()));
        }
        return out;
    }

    // expected.warnings_absent: texts none of the translation's warnings may hold (its own, its sample check's), e.g.
    // a shared call the group's import chain makes already said to be missing.
    private static void scoreWarningsAbsent(final Map<String, Object> evalCase,
                                            final EvalScore score,
                                            final Map<String, Object> generated) {
        final List<String> warnings = new ArrayList<>(EvalCases.strings(generated.get("warnings")));
        warnings.addAll(EvalCases.strings(EvalCases.map(generated.get("sample_check")).get("warnings")));
        for (final String text : EvalCases.strings(map(evalCase, "expected").get("warnings_absent"))) {
            warnings.stream()
                    .filter(warning -> warning.contains(text))
                    .findFirst()
                    .ifPresent(warning -> score.problem("the translation warns of '" + text + "': "
                                                        + firstLines(warning)));
        }
    }

    /// The name a reference build gives its translation XSLT and pipeline: `<feed> - Events`, as a build's documents
    /// are named (`<feed> - <What>`).
    ///
    /// @param feed The feed.
    /// @return The name.
    static String eventsName(final String feed) {
        return feed + " - Events";
    }

    /// Scores the checks every build case is scored on that its build's run tells ([EvalScore#genericCheck]),
    /// whoever made the calls (a reference run or an agent's): its documentation written after its translation XSLT
    /// was last saved, and the Events checked made by that XSLT (created after the call that last saved it); its
    /// shared documents named `<feed> - <What>` ([EvalScore#sharedDocumentsMisnamed]; the runner names what it makes
    /// so too, so only the tools' names are judged); and every Elasticsearch request a tool proposed in the build
    /// offered to the user as a user action the chat keeps; and no tool answering needs_showing with the same table
    /// again and again ([EvalScore#scoreShowingLoops]). With the generic checks of its Events
    /// ([EvalScore#scoreEvents]), the nine every build case is scored on.
    ///
    /// @param score    The case's score.
    /// @param build    The build.
    /// @param feed     Its feed.
    /// @param pipeline Its translation pipeline, or null for the one that made its Events (an agent's, which the
    ///                 runner isn't told).
    /// @param events   The Events streams scored.
    /// @param calls    The build's own tool calls, in the order made.
    void scoreBuildChecks(final EvalScore score,
                          final String build,
                          final String feed,
                          final String pipeline,
                          final List<Long> events,
                          final List<McpTestClient.Called> calls) {
        score.scoreShowingLoops(evalCalls(calls));
        try {
            final String translation = pipeline != null
                    ? pipeline
                    : events.stream()
                            .map(id -> meta(id).getPipelineUuid())
                            .filter(Objects::nonNull)
                            .findFirst()
                            .orElse(null);
            final List<String> stale = new ArrayList<>();
            final int lastSave = lastTranslationSave(calls, translation == null
                    ? Set.of()
                    : pipelineXslts(translation));
            int lastDocumented = -1;
            for (int i = 0; i < calls.size(); i++) {
                final McpTestClient.Called call = calls.get(i);
                if (!Boolean.TRUE.equals(call.result().isError())
                    && "write_documentation".equals(call.tool()) && translation != null
                    && translation.equals(call.arguments().get("pipeline_uuid"))) {
                    lastDocumented = i;
                }
            }
            if (lastSave >= 0 && lastDocumented < lastSave) {
                stale.add("the translation's documentation was not written after its XSLT was last saved");
            }
            if (lastSave >= 0) {
                final long saved = calls.get(lastSave).doneMs();
                final List<Long> older = events.stream().filter(id -> meta(id).getCreateMs() < saved).toList();
                if (!older.isEmpty()) {
                    stale.add("Events streams " + older + " were made before the translation XSLT was last saved");
                }
            }
            score.genericCheck("docs_and_events_current", stale.isEmpty(), String.join("; ", stale));
            final List<String> dropped = elasticRequestsNotShown(calls);
            score.genericCheck("elastic_requests_shown", dropped.isEmpty(), "Elasticsearch requests not offered "
                                                                            + "as user actions the chat keeps: "
                                                                            + dropped);
            // Last, as it asks the build (an agent's may be promoted, its workspace gone): the others scored.
            if (buildGone(build)) {
                score.note("the build was tidied away by its promotion: its documents' names not scored");
            } else {
                final List<String> misnamed = EvalScore.sharedDocumentsMisnamed(list(json("build_status",
                        args("build", build, "full", true)), "documents"), feed);
                score.genericCheck("documents_named_feed_what", misnamed.isEmpty(), "not named '" + feed
                                                                                    + " - <What>': " + misnamed);
            }
        } catch (final AssertionError | RuntimeException e) {
            // Scored, not failed: the build's own checks go on.
            score.genericCheck("build_checks_ran", false, e.getClass().getSimpleName() + ": "
                                                          + firstLines(e.getMessage()));
        }
    }

    /// Whether the build is no longer in the workspace, as after a promotion that tidied its workspace away.
    ///
    /// @param build The build's name.
    /// @return True when build_status finds no such build.
    protected boolean buildGone(final String build) {
        try {
            json("build_status", args("build", build));
            return false;
        } catch (final AssertionError e) {
            return String.valueOf(e.getMessage()).contains("No build '" + build + "'");
        }
    }

    /// The last of a build's calls that saved its translation XSLT: a save ([#TRANSLATION_SAVES]) for the build,
    /// done, whose result names an XSLT the translation pipeline runs. A save's arguments don't tell: `save_xslt`
    /// saves an indexing XSLT without `index_plan` when it takes the plan kept for the session.
    ///
    /// @param calls            The build's own tool calls, in the order made.
    /// @param translationXslts The UUIDs of the XSLTs its translation pipeline runs.
    /// @return The call's index in `calls`, or -1 if none did.
    static int lastTranslationSave(final List<McpTestClient.Called> calls, final Set<String> translationXslts) {
        int lastSave = -1;
        for (int i = 0; i < calls.size(); i++) {
            final McpTestClient.Called call = calls.get(i);
            final String saved = savedXslt(call.result().structuredContent());
            if (!Boolean.TRUE.equals(call.result().isError()) && TRANSLATION_SAVES.contains(call.tool())
                && call.arguments().get("build") != null && saved != null && translationXslts.contains(saved)) {
                lastSave = i;
            }
        }
        return lastSave;
    }

    // The UUID of the XSLT a save's result names: build_translation_xslt's and rebuild_mapping's `saved` (null when
    // nothing was saved), save_xslt's own `uuid`.
    private static String savedXslt(final Object result) {
        if (!(result instanceof final Map<?, ?> map)) {
            return null;
        }
        if (map.containsKey("saved")) {
            return map.get("saved") instanceof final Map<?, ?> saved
                    ? (String) saved.get("uuid")
                    : null;
        }
        return map.get("uuid") instanceof final String uuid
                ? uuid
                : null;
    }

    // The Elasticsearch requests the calls' results gave that aren't among the result's user actions the chat keeps
    // ([EvalElasticRequests#notShown]), as the administrator sees Stroom.
    private List<String> elasticRequestsNotShown(final List<McpTestClient.Called> calls) {
        final Set<String> shownAbove = EvalElasticRequests.requestsShownAbove(tablesShown());
        return asUser(admin, () -> EvalElasticRequests.notShown(calls, userActionLookup, System.currentTimeMillis(),
                shownAbove));
    }

    // A case's later streams stored once its reference build reaches the point they arrive after, noted: a build
    // case's reference goes on with its own streams (a flow case's reads them, [#storeLaterStreams]).
    private void laterStreamsArrive(final Map<String, Object> evalCase,
                                    final EvalScore score,
                                    final String feed,
                                    final String point) {
        if (!EvalCases.laterStreams(evalCase).isEmpty() && point.equals(EvalCases.laterStreamsAfter(evalCase))) {
            score.note("later streams stored after the " + point + ": " + storeLaterStreams(evalCase, feed));
        }
    }

    /// Stores a case's later streams ([EvalCases#laterStreams]) in its feed, as they arrive during its build: each
    /// created when its generator planned it, moved as the case's streams were ([EvalCases#createTimes]), or now
    /// where it has no planned time.
    ///
    /// @param evalCase The case.
    /// @param feed     Its feed.
    /// @return The streams stored, in order; none for a case with no later streams.
    List<Long> storeLaterStreams(final Map<String, Object> evalCase, final String feed) {
        final List<List<EvalCases.StreamPart>> later = EvalCases.laterStreams(evalCase);
        final List<Long> stored = new ArrayList<>();
        for (int i = 0; i < later.size(); i++) {
            final long createMs = i < laterCreateTimes.size() && laterCreateTimes.get(i) != NOT_PLANNED
                    ? laterCreateTimes.get(i)
                    : System.currentTimeMillis();
            stored.add(storeParts(feed, feedParts(feed, later.get(i)), createMs));
        }
        return stored;
    }

    // The user directory: a Raw Reference feed, a Reference Data pipeline, processed to Reference streams.
    private String referenceData(final String build,
                                 final String feed,
                                 final Map<String, Object> referenceData,
                                 final EvalScore score) {
        final String referenceFeed = feed + "-USERS";
        agreed("create_feed", args("build", build, "name", referenceFeed, "stream_type", "Raw Reference"));
        // Reference data applies from its effective time: before the events' streams, or lookups find nothing.
        final long raw = number(json("upload_sample", args("feed", referenceFeed, "sample",
                referenceData.get("sample"), "stream_type", "Raw Reference",
                "effective_time", "2000-01-01T00:00:00.000Z")).get("stream_id"));
        final Map<String, Object> code = json("build_reference_xslt", args("mapping", referenceData.get("mapping")));
        if (!Boolean.TRUE.equals(code.get("ok"))) {
            throw new AssertionError("reference mapping problems: " + code.get("problems"));
        }
        final String template = templateUuid("reference", "Reference Data");
        final List<Map<String, Object>> properties = new ArrayList<>();
        final String converter = "csv_header".equals(referenceData.get("converter"))
                ? CSV_SPLITTER
                : (String) referenceData.get("converter");
        if (converter != null) {
            properties.add(docProperty("combinedParser", "textConverter", uuidOf(agreed("save_text_converter",
                    args("build", build, "name", referenceFeed, "converter_type", "DATA_SPLITTER", "code",
                            converter))), "TextConverter"));
        }
        properties.add(docProperty("translationFilter", "xslt", saveXslt(build, referenceFeed + "-Reference",
                (String) code.get("xslt")), "XSLT"));
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", build,
                "name", referenceFeed + "-Reference", "template_uuid", template, "set_properties", properties)));
        final Map<String, Object> stepped = stepSample(pipeline, List.of(raw));
        if (!"clean".equals(stepped.get("verdict"))) {
            score.problem("reference pipeline stepping: " + stepped.get("verdict"));
        }
        agreed("create_processor_filter", args("pipeline_uuid", pipeline, "stream_ids", List.of(raw)));
        processAll();
        final Map<String, Object> gate = json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", List.of(raw), "output_type", "Reference", "timeout_seconds", 10));
        if (!"pass".equals(gate.get("gate"))) {
            score.problem("reference data: " + gate.getOrDefault("problems", gate));
        }
        return referenceFeed;
    }

    // A new version's name for a pipeline: its last version token's minor number counted on ('X Indexing V1.0' to
    // 'X Indexing V1.1'), or -V1.1 after a name with none, as copy_pipeline takes it.
    private static String newerVersion(final String name) {
        final Matcher versioned = Pattern.compile("(.*\\bV)(\\d+)\\.(\\d+)(\\D*)").matcher(name);
        if (versioned.matches()) {
            return versioned.group(1) + versioned.group(2) + "." + (Long.parseLong(versioned.group(3)) + 1)
                   + versioned.group(4);
        }
        return name + "-V1.1";
    }

    // The events in a Lucene index, through its pipeline, found by the verification searches. A later build's new
    // group gets an index of its own, named like the setup group's; the setup's group, joined, indexes into the new
    // Index doc of its indexing pipeline's new version, the build's plan written to the copy's XSLT.
    private Indexed index(final String build,
                          final String feed,
                          final String group,
                          final String eventsPipeline,
                          final List<Long> events,
                          final EvalScore score,
                          final Setup setup,
                          final boolean newVersion,
                          final List<Map<String, Object>> addedFields) {
        final Indexed before = setup != null
                ? setup.built().indexed()
                : null;
        // The setup's indexing pipeline changed in a new version, into its index: a joined group's, or a new
        // version's of a feed of no groups.
        final boolean joins = before != null && (newVersion
                                                 || group != null && group.equalsIgnoreCase(setup.built().group()));
        // The setup's indexing pipeline's new version, made first: it writes to a new Index doc of its own, beside the
        // setup's. The plan is drafted under the group's index name, as the registry has it: promotion records the new
        // Index doc as the group's index.
        final Map<String, Object> copied = joins
                ? agreed("copy_pipeline", args("build", build, "source_uuid", before.pipeline(), "new_name",
                        newerVersion(nameOf(before.pipeline()))))
                : null;
        final Map<String, Object> newIndexDoc = copied == null
                ? null
                : list(copied, "lucene_index_docs").stream()
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("The indexing pipeline's new version has no Index doc "
                                                              + "of its own: " + copied));
        final String indexName;
        if (before == null) {
            indexName = feed + "-INDEX";
        } else if (joins) {
            indexName = before.name();
        } else if (group == null) {
            // A later build of a feed with no source type groups: its new version's index beside the setup's.
            indexName = before.name() + "-V2";
        } else {
            indexName = FeedIndexes.groupIndexName(before.name(), List.of(setup.built().group()), group);
        }
        final Map<String, Object> drafted = map(json("draft_index_mapping", args("backend", "lucene",
                "index_name", indexName, "convention", "stroom-flat", "events_stream_ids", events)), "plan");
        // The fields the case's reference adds to the plan (`reference.index_fields`), as an agent adds those an
        // analyst searches on: a joined group's index gains them at promotion.
        final Map<String, Object> plan = addedFields.isEmpty()
                ? drafted
                : map(json("draft_index_mapping", args("backend", "lucene", "index_name", indexName, "convention",
                        "stroom-flat", "events_stream_ids", events, "changes", Map.of("fields", addedFields))),
                        "plan");
        // What the runner makes is named '<feed> - <What>', as a build's documents are to be (the
        // documents_named_feed_what check judges only what the tools name): the first indexing pipeline the feed's,
        // a later one by its index too.
        final String indexingName = before == null
                ? feed + " - Indexing"
                : feed + " - " + indexName + " Indexing";
        final String index;
        final String pipeline;
        if (joins) {
            // The group's indexing pipeline as its new version, named as a new version of its predecessor (its
            // version token made newer, or -V1.1 after it where it has none), writing to its own new Index doc.
            index = String.valueOf(newIndexDoc.get("uuid"));
            pipeline = uuidOf(copied);
            final String xslt = list(copied, "copied_documents").stream()
                    .filter(doc -> "XSLT".equals(doc.get("type")))
                    .map(doc -> (String) doc.get("uuid"))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("The indexing pipeline's new version has no XSLT: "
                                                          + copied));
            json("save_xslt", args("build", build, "uuid", xslt, "index_plan", plan));
        } else {
            index = uuidOf(agreed("create_index_doc", args("build", build, "backend", "lucene",
                    "name", indexName, "time_field", plan.get("time_field"))));
            // Generated from the plan.
            final String xslt = uuidOf(agreed("save_xslt", args("build", build, "name", feed + " - "
                                                                                     + indexName + " XSLT",
                    "index_plan", plan)));
            final String template = (String) templates("indexing").stream()
                    .filter(candidate -> "lucene".equals(candidate.get("backend")))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No Lucene indexing template"))
                    .get("uuid");
            pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", build,
                    "name", indexingName, "template_uuid", template, "xslt_uuid", xslt,
                    "index_uuid", index)));
        }
        final Map<String, Object> stepped = stepSample(pipeline, events);
        if (!"clean".equals(stepped.get("verdict"))) {
            score.problem("indexing pipeline stepping: " + stepped.get("verdict"));
        }
        agreed("create_processor_filter", args("pipeline_uuid", pipeline, "stream_ids", events,
                "source_pipeline_uuid", eventsPipeline));
        processAll();
        flushIndexShards();
        final Map<String, Object> gate = json("wait_for_processing", args("pipeline_uuid", pipeline,
                "stream_ids", events, "expect_events", false, "timeout_seconds", 10));
        final Map<String, Object> verified = agreed("verify_index", args("build", build, "index_uuid", index,
                "backend", "lucene", "stream_ids", events, "expected_documents", score.events(),
                "fields", List.of("StreamId", "EventId", plan.get("time_field"))));
        // A joined group's new version indexes into the build's test index standing in for its new Index doc, both
        // with the plan's new fields: the production index is never changed.
        final boolean indexed = "pass".equals(gate.get("gate")) && Boolean.TRUE.equals(verified.get("passed"));
        score.indexed(indexed);
        final Map<String, Object> documented = agreed("write_documentation", args("build", build,
                "pipeline_uuid", pipeline, "markdown", DOC_SKELETON, "change", "Created", "stream_ids", events));
        final String section = String.valueOf(documented.getOrDefault("field_mapping", ""));
        if (!section.contains("| Index field |")) {
            score.problem("documentation: no index field mapping generated");
        } else if (!SAMPLED_VALUES.matcher(section).find()) {
            score.problem("documentation: the index field mapping has no sampled values");
        }
        if (!indexed) {
            score.problem("indexing: gate " + gate.get("gate") + " " + firstLines(String.valueOf(gate.get("problems")))
                          + ", logged " + loggedProblems(gate, 3) + ", searches " + verified.get("checks"));
        }
        return new Indexed(index, indexName, pipeline);
    }

    /// A build case's Events indexed into Elasticsearch (`reference.elastic_index`, [EvalCases#elasticIndex]), as an
    /// agent indexes them on a site with a cluster: the live test node's cluster document and an indexing template
    /// for it beside the standard templates, and an index name of the node's test prefix, as the agent harness gives
    /// them; then
    ///
    /// 1. the field plan drafted with the user's naming chosen in get_field_conventions' form (`naming_choice`), no
    ///    example given for it (for "From an index template", from the case's example, given as pasted), the
    ///    indexing XSLT saved from it and the indexing pipeline made, stepped;
    /// 2. propose_index_template with no example: the user answers its form "I'll paste one in the chat", and nothing
    ///    is built; called again with the case's example as pasted ([EvalCases#exampleIndexTemplate]), the template is
    ///    shown and agreed, kept with the pipeline (named from the example: called with it at once);
    /// 3. the agreed template committed to the cluster by the user (here, the test) and confirmed with
    ///    check_index_template, the Events indexed, the Elastic Index doc made and the index verified, and the
    ///    indexing pipeline documented;
    /// 4. the index and the template scored ([#scoreElasticIndex]), and both removed from the cluster.
    ///
    /// For a case whose user has their own template committed (`own_index_template`,
    /// [EvalCases#ownIndexTemplate]), steps 2 and 3's agreement and check are left out: the template is committed by
    /// the test first, and create_processor_filter is called with template_committed_by_user, the user confirming
    /// it in its form. For one whose user has no example (`template_from_plan`), step 2 builds the template from the
    /// field plan alone (without_example) and agrees it.
    ///
    /// A case may name its index per event (`index_name` with variables, e.g. `<INDEX>-{_suffix}`, each defined in
    /// `index_variables`, [EvalCases#checkIndexVariables]), given to the draft, the indexing pipeline and the Elastic
    /// Index doc; and compute fields from their sources (`field_changes`, each field whole with its value
    /// expression), amending the drafted plan.
    ///
    /// Skipped without an Elasticsearch node.
    ///
    /// @param evalCase       The case.
    /// @param build          The build.
    /// @param feed           Its feed.
    /// @param eventsPipeline The translation pipeline whose Events are indexed.
    /// @param events         Its Events streams.
    /// @param score          The case's score.
    /// @return The Elastic Index doc, the index's name and the indexing pipeline.
    Indexed elasticIndex(final Map<String, Object> evalCase,
                         final String build,
                         final String feed,
                         final String eventsPipeline,
                         final List<Long> events,
                         final EvalScore score) {
        final ElasticTestNode node = ElasticTestNode.getOrSkip();
        final Map<String, Object> spec = EvalCases.elasticIndex(evalCase);
        final String example = EvalCases.exampleIndexTemplate(evalCase);
        final int firstCall = client.called().size();
        final String indexName = ElasticTestNode.createIndexName("eval-" + String.valueOf(evalCase.get("id"))
                .split("_", 2)[0]);
        final String own = EvalCases.ownIndexTemplate(evalCase, indexName);
        final List<String> hand = EvalCases.handCommittedTemplates(evalCase, indexName);
        final boolean fromPlan = Boolean.TRUE.equals(spec.get("template_from_plan"));
        if (example == null && own == null && hand.isEmpty() && !fromPlan) {
            throw new AssertionError("An Elasticsearch case's reference pastes the case's example_index_template, "
                                     + "or the user has their own committed (own_index_template), or their cluster "
                                     + "admin commits their own in place of the agreed one (hand_committed_templates), "
                                     + "or the template is built from the field plan alone (template_from_plan)");
        }
        EvalCases.checkIndexVariables(evalCase);
        // The name the plan, pipeline and Elastic Index doc are given (with any variables set per event), and the
        // pattern matching every concrete index it names.
        final String planIndex = EvalCases.referenceIndexName(evalCase, indexName);
        final String indexPattern = EvalCases.indexPattern(planIndex);
        String committed = null;
        final List<String> handCommitted = new ArrayList<>();
        try {
            final DocRef cluster = liveElasticCluster(node, "Eval cluster " + indexName);
            final String template = elasticEventsTemplate("Eval Events to Elasticsearch " + indexName,
                    "Fixture for " + evalCase.get("id"));
            final boolean fromTemplate = FROM_TEMPLATE.equals(spec.get("naming_choice"));
            // The fields named as the user chooses in the naming form: from the example they paste for "From an index
            // template", else no example asked for here.
            answering(choosing(String.valueOf(spec.get("naming_choice")), "Keep as is"));
            Map<String, Object> plan;
            try {
                final Map<String, Object> draft = fromTemplate
                        ? args("backend", "elasticsearch", "index_name", planIndex, "example_template", example,
                                "events_stream_ids", events)
                        : args("backend", "elasticsearch", "index_name", planIndex, "convention",
                                spec.get("convention"), "custom_namespaces", spec.get("custom_namespaces"),
                                "events_stream_ids", events);
                if (spec.get("index_variables") != null) {
                    draft.put("index_variables", spec.get("index_variables"));
                }
                plan = map(agreed("draft_index_mapping", draft), "plan");
            } finally {
                answering(choosing("Keep as is"));
            }
            // The fields the user asked for computed from their sources (value expressions), each given whole in
            // place of the drafted field of its name.
            if (spec.get("field_changes") != null) {
                plan = map(agreed("draft_index_mapping", args("backend", "elasticsearch", "index_name", planIndex,
                        "changes", Map.of("fields", spec.get("field_changes")), "events_stream_ids", events)),
                        "plan");
            }
            final String indexingName = feed + " - Indexing";
            final String xslt = uuidOf(json("save_xslt", args("build", build, "name", indexingName,
                    "index_plan", plan)));
            final String pipeline = uuidOf(agreed("create_indexing_pipeline", args("build", build,
                    "name", indexingName, "template_uuid", template, "xslt_uuid", xslt, "index_name", planIndex,
                    "cluster_uuid", cluster.getUuid())));
            final Map<String, Object> stepped = stepSample(pipeline, events);
            if (!"clean".equals(stepped.get("verdict"))) {
                score.problem("indexing pipeline stepping: " + stepped.get("verdict") + ": "
                              + firstLines(String.valueOf(stepped.get("groups"))));
            }

            if (own != null) {
                // The user's own template, committed by their cluster admin: none agreed here, the user confirming
                // theirs in create_processor_filter's form.
                committed = applyDevTools(node, own);
            } else if (!hand.isEmpty()) {
                agreeCommittingTheirOwn(pipeline, plan, events, hand, node, score, handCommitted);
            } else if (fromPlan) {
                committed = agreeFromPlan(pipeline, plan, events, node, score);
            } else {
                committed = agreeFromExample(pipeline, plan, events, example, node, score, !fromTemplate);
            }
            // The user says their own template is committed where none was agreed here; one agreed and checked on the
            // cluster (under its name or the cluster admin's own) needs no word of theirs.
            final Map<String, Object> started = agreed("create_processor_filter", args("pipeline_uuid", pipeline,
                    "stream_ids", events, "source_pipeline_uuid", eventsPipeline, "template_committed_by_user",
                    hand.isEmpty()));
            processAll();
            final Map<String, Object> gate = json("wait_for_processing", args("pipeline_uuid", pipeline,
                    "stream_ids", events, "expect_events", false, "filter_id", started.get("filter_id"),
                    "timeout_seconds", 10));
            node.refresh(indexPattern);
            final String indexDoc = uuidOf(agreed("create_index_doc", args("build", build, "backend",
                    "elasticsearch", "name", feed + " - Index", "time_field", plan.get("time_field"),
                    "index_name", planIndex, "cluster_uuid", cluster.getUuid())));
            final Map<String, Object> verified = agreed("verify_index", args("build", build, "index_uuid", indexDoc,
                    "backend", "elasticsearch", "stream_ids", events, "expected_documents", score.events(),
                    "fields", List.of(STREAM_ID, EVENT_ID), "pipeline_uuid", pipeline));
            final boolean indexed = "pass".equals(gate.get("gate")) && Boolean.TRUE.equals(verified.get("passed"));
            score.indexed(indexed);
            if (!indexed) {
                score.problem("indexing: gate " + gate.get("gate") + " " + firstLines(String.valueOf(
                        gate.get("problems"))) + ", " + node.count(indexPattern, null) + " documents, searches "
                              + firstLines(String.valueOf(verified.get("checks"))));
            }
            agreed("write_documentation", args("build", build, "pipeline_uuid", pipeline, "markdown", DOC_SKELETON,
                    "change", "Created", "stream_ids", events));
            scoreElasticIndex(evalCase, score, build, indexName, client.called().subList(firstCall,
                    client.called().size()));
            return new Indexed(indexDoc, indexName, pipeline);
        } finally {
            node.deleteIndices(indexName + "*");
            if (committed != null) {
                node.deleteIndexTemplate(committed);
            }
            // Index templates before the component templates they compose.
            for (final String path : handCommitted.reversed()) {
                node.request("DELETE", "/" + path, null);
            }
        }
    }

    // The template built from the field plan alone (the user has no example), agreed in its form; asked whether it is
    // committed, the user's cluster admin commits their own templates in its place (each request as given, in order)
    // and the user answers "Committed, check it": Stroom finds the one applying to the index, checks it against the
    // plan, and keeps it as theirs (committed_as). Each path committed is added to `committed`, for removal.
    private void agreeCommittingTheirOwn(final String pipeline,
                                         final Map<String, Object> plan,
                                         final List<Long> events,
                                         final List<String> hand,
                                         final ElasticTestNode node,
                                         final EvalScore score,
                                         final List<String> committed) {
        final Function<ElicitFormRequest, ElicitResult> before = client.answering();
        client.answeringWith(form -> {
            if (form.message().startsWith(COMMIT_QUESTION) && committed.isEmpty()) {
                for (final String request : hand) {
                    final String path = request.strip().lines().findFirst().orElseThrow().split(" ", 2)[1].strip();
                    applyDevTools(node, request);
                    committed.add(path);
                }
            }
            return before.apply(form);
        });
        final Map<String, Object> agreedTemplate;
        try {
            agreedTemplate = agreed("propose_index_template", args("pipeline_uuid", pipeline, "plan", plan,
                    "events_stream_ids", events, "without_example", true));
        } finally {
            client.answeringWith(before);
        }
        if (committed.isEmpty()) {
            score.problem("propose_index_template never asked whether the agreed template is committed: "
                          + firstLines(String.valueOf(agreedTemplate)));
        } else if (agreedTemplate.get("committed_template") == null) {
            score.problem("the cluster admin's own templates weren't kept as committed in place of the agreed one: "
                          + firstLines(String.valueOf(agreedTemplate.get("committed")) + " "
                                       + agreedTemplate.get("template_fit") + " " + agreedTemplate.get("hint")));
        }
    }

    // The documents of the index holding each value expected.elastic_index.documents gives for a field, by field and
    // value: none where the case gives none.
    private static Map<String, Map<String, Long>> documentCounts(final Map<String, Object> evalCase,
                                                                 final String indexName) {
        final Map<String, Object> expected = EvalCases.map(EvalCases.map(EvalCases.map(evalCase.get("expected"))
                .get("elastic_index")).get("documents"));
        final Map<String, Map<String, Long>> counts = new LinkedHashMap<>();
        if (expected.isEmpty()) {
            return counts;
        }
        final ElasticTestNode node = ElasticTestNode.getOrSkip();
        boolean indexed = true;
        try {
            node.refresh(indexName);
        } catch (final AssertionError e) {
            // No such index (nothing was indexed): every value is held by no document, so the other checks still run.
            indexed = false;
        }
        final boolean anyDocuments = indexed;
        expected.forEach((field, values) -> {
            final Map<String, Long> byValue = new LinkedHashMap<>();
            // A field given as <object>.* is any field under the object, whatever the leaf's name.
            final boolean anyUnder = field.endsWith(".*");
            for (final String value : EvalCases.strings(values)) {
                final Map<String, Object> query = anyUnder
                        ? Map.of("multi_match", Map.of("query", value, "fields", List.of(field), "lenient", true))
                        : Map.of("term", Map.of(field, value));
                byValue.put(value, anyDocuments
                        ? node.count(indexName, JsonUtil.writeValueAsString(query, false))
                        : 0L);
            }
            counts.put(field, byValue);
        });
        return counts;
    }

    // No example yet: asked in a form, the user will paste theirs, so nothing is built; then the example pasted,
    // exactly as given: the template built from it, shown, agreed, kept, committed by the user and checked. Returns
    // the template committed.
    private String agreeFromExample(final String pipeline,
                                    final Map<String, Object> plan,
                                    final List<Long> events,
                                    final String example,
                                    final ElasticTestNode node,
                                    final EvalScore score,
                                    final boolean askedFirst) {
        if (askedFirst) {
            answering(choosing(EXAMPLE_PASTED, "Keep as is"));
            final Map<String, Object> asked;
            try {
                asked = json("propose_index_template", args("pipeline_uuid", pipeline, "plan", plan,
                        "events_stream_ids", events));
            } finally {
                answering(choosing("Keep as is"));
            }
            if (!"example_template".equals(asked.get("needs")) || asked.containsKey("dev_tools")) {
                score.problem("propose_index_template with no example built a template, or asked for no example: "
                              + firstLines(String.valueOf(asked)));
            }
        }
        final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid",
                pipeline, "plan", plan, "events_stream_ids", events, "example_template", example));
        return commitAndCheck(pipeline, events, (String) agreedTemplate.get("dev_tools"), node, score);
    }

    // The template built from the field plan alone (the user has no example and no index to follow), agreed in its
    // form, committed by the user and checked. Returns the template committed.
    private String agreeFromPlan(final String pipeline,
                                 final Map<String, Object> plan,
                                 final List<Long> events,
                                 final ElasticTestNode node,
                                 final EvalScore score) {
        final Map<String, Object> agreedTemplate = agreed("propose_index_template", args("pipeline_uuid",
                pipeline, "plan", plan, "events_stream_ids", events, "without_example", true));
        return commitAndCheck(pipeline, events, (String) agreedTemplate.get("dev_tools"), node, score);
    }

    // The agreed template committed to the cluster by the user (here, the test) and confirmed with
    // check_index_template. Returns the template committed.
    private String commitAndCheck(final String pipeline,
                                  final List<Long> events,
                                  final String devTools,
                                  final ElasticTestNode node,
                                  final EvalScore score) {
        final String committed = applyDevTools(node, devTools);
        final Map<String, Object> checked = json("check_index_template", args("pipeline_uuid", pipeline,
                "template", devTools, "events_stream_ids", events));
        if (!Boolean.TRUE.equals(checked.get("compatible"))) {
            score.problem("the committed template checks as not compatible: "
                          + firstLines(String.valueOf(checked.get("blocking"))));
        }
        return committed;
    }

    /// Scores an Elasticsearch build case's index and index template against its `expected.elastic_index`
    /// ([EvalScore#scoreElasticIndex]), from Stroom as the build left it, whoever built it (a reference run or an
    /// agent): the build's index docs (each with the Elasticsearch index an Elastic Index doc names), the agreed
    /// templates kept with the build's pipelines, and the build's calls.
    ///
    /// @param evalCase  The case.
    /// @param score     Its score.
    /// @param build     The build.
    /// @param indexName The Elasticsearch index the user gave the build.
    /// @param calls     The build's tool calls, in the order made.
    void scoreElasticIndex(final Map<String, Object> evalCase,
                           final EvalScore score,
                           final String build,
                           final String indexName,
                           final List<McpTestClient.Called> calls) {
        if (EvalCases.map(EvalCases.map(evalCase.get("expected")).get("elastic_index")).isEmpty()) {
            return;
        }
        final List<Map<String, Object>> indexDocs = new ArrayList<>();
        final List<Map<String, Object>> agreedTemplates = new ArrayList<>();
        for (final Map<String, Object> doc : list(json("build_status", args("build", build, "full", true)),
                "documents")) {
            final String uuid = (String) doc.get("uuid");
            if (uuid == null) {
                continue;
            }
            if (ElasticIndexDoc.TYPE.equals(doc.get("type")) || LuceneIndexDoc.TYPE.equals(doc.get("type"))) {
                final Map<String, Object> indexDoc = new LinkedHashMap<>();
                indexDoc.put("type", doc.get("type"));
                indexDoc.put("name", doc.get("name"));
                if (ElasticIndexDoc.TYPE.equals(doc.get("type"))) {
                    final ElasticIndexDoc read = asUser(admin, () -> elasticIndexStore.readDocument(
                            new DocRef(ElasticIndexDoc.TYPE, uuid)));
                    indexDoc.put("index_name", read.getIndexName());
                    indexDoc.put("time_field", read.getTimeField());
                }
                indexDocs.add(indexDoc);
            } else if (PipelineDoc.TYPE.equals(doc.get("type"))) {
                KeptMapping.readAgreedTemplate(readPipeline(uuid).getDescription()).ifPresent(agreedTemplates::add);
            }
        }
        // A build that started its index again at a new version (the old one not deleted) is scored by the newest.
        final String newest = EvalScore.newestIndexVersion(indexName, indexDocs);
        score.scoreElasticIndex(evalCase, newest, indexDocs, agreedTemplates, evalCalls(calls),
                documentCounts(evalCase, searchedIndices(evalCase, newest)), indexContents(evalCase, newest));
    }

    // The index or pattern a case's index is searched by: expected.elastic_index.index_pattern for an index name
    // with variables (its <INDEX> the index the user gave), else that index.
    private static String searchedIndices(final Map<String, Object> evalCase, final String indexName) {
        return EvalCases.map(EvalCases.map(evalCase.get("expected")).get("elastic_index"))
                       .get("index_pattern") instanceof final String pattern
                ? pattern.replace("<INDEX>", indexName)
                : indexName;
    }

    // The indices a name or pattern resolves to, each by the name it is written to: a data stream by its own name (not
    // its backing indices), an index outside a data stream by its name.
    private static List<String> concreteIndices(final ElasticTestNode node, final String searched) {
        final ElasticTestNode.Response response = node.request("GET", "/_resolve/index/" + searched, null);
        if (!response.isSuccess()) {
            return List.of();
        }
        final Map<String, Object> resolved = EvalCases.map(JsonUtil.readValue(response.body(), Map.class));
        final List<String> names = new ArrayList<>();
        for (final Map<String, Object> index : EvalCases.maps(resolved.get("indices"))) {
            if (index.get("data_stream") == null) {
                names.add(String.valueOf(index.get("name")));
            }
        }
        EvalCases.maps(resolved.get("data_streams")).forEach(stream -> names.add(String.valueOf(stream.get("name"))));
        return names;
    }

    // What the indices hold, as expected.elastic_index's documents_by_index and field_values are scored: each concrete
    // index the case's pattern (else the index name followed by anything) matches, with its documents, and each
    // field's distinct values over the documents' sources. Nothing where the case expects neither.
    private static EvalScore.IndexContents indexContents(final Map<String, Object> evalCase,
                                                         final String indexName) {
        final Map<String, Object> expected = EvalCases.map(EvalCases.map(evalCase.get("expected"))
                .get("elastic_index"));
        final Map<String, Object> fields = EvalCases.map(expected.get("field_values"));
        if (EvalCases.map(expected.get("documents_by_index")).isEmpty() && fields.isEmpty()) {
            return EvalScore.IndexContents.NONE;
        }
        final ElasticTestNode node = ElasticTestNode.getOrSkip();
        final String searched = expected.get("index_pattern") == null
                ? indexName + "*"
                : searchedIndices(evalCase, indexName);
        node.refresh(searched);
        final Map<String, Long> byIndex = new TreeMap<>();
        for (final String name : concreteIndices(node, searched)) {
            byIndex.put(name, node.count(name, null));
        }
        final Map<String, Set<String>> values = new LinkedHashMap<>();
        fields.keySet().forEach(field -> values.put(field, new TreeSet<>()));
        if (!byIndex.isEmpty()) {
            final Map<String, Object> found = EvalCases.map(JsonUtil.readValue(node.search(searched,
                    "{\"size\": 1000}").toString(), Map.class));
            for (final Map<String, Object> hit : EvalCases.maps(EvalCases.map(found.get("hits")).get("hits"))) {
                values.forEach((field, held) -> held.addAll(EvalScore.sourceValues(hit.get("_source"), field)));
            }
        }
        return new EvalScore.IndexContents(byIndex, values);
    }

    // The ERROR, FATAL and WARN lines of the Error streams a processing round wrote, up to a limit a stream.
    private List<String> loggedProblems(final Map<String, Object> gate, final int limit) {
        final List<String> lines = new ArrayList<>();
        for (final Map<String, Object> stream : list(gate, "streams")) {
            for (final long errors : ids(stream, "errors")) {
                storedText(errors).lines()
                        .filter(line -> ERROR_LINE.matcher(line).find() || line.contains("WARN"))
                        .limit(limit)
                        .forEach(lines::add);
            }
        }
        return lines;
    }

    // promote_build: one call, the layout shown right above the approval form, promoted once the user agrees in it.
    private Map<String, Object> promote(final String build, final Map<String, Object> destinations) {
        // A new feed promoted with the build keeps its uploaded streams (tidy_up=false): they stand in for the data it
        // received, which a case starting from this one reads; tidy-up would mark a new feed's uploaded samples
        // deleted.
        final Map<String, Object> promoted = json("promote_build", args("build", build, "destinations",
                destinations, "tidy_up", !destinations.containsKey("Feed")));
        if (promoted.get("promoted") == null) {
            throw new AssertionError(build + " not promoted: " + firstLines(String.valueOf(promoted)));
        }
        return promoted;
    }

    /// Searches a promoted new version's Lucene index docs for production's Events of the case's later data, as an
    /// agent's run is scored once its build is promoted and its workspace tidied away: [#searchIndexes] over the
    /// setup's index and those the build's calls named ([EvalScore#buildIndexes]). A problem where none finds them.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build, promoted.
    /// @param setup    What the case's setup left.
    /// @param calls    The build's calls, in the order made.
    void searchPromotedIndexes(final Map<String, Object> evalCase,
                               final EvalScore score,
                               final String build,
                               final Setup setup,
                               final List<McpTestClient.Called> calls) {
        if (setup == null || setup.later().isEmpty()) {
            return;
        }
        // The indexing filters take the Events the translation filters made in the run before.
        processAll();
        flushIndexShards();
        final List<Long> events = new ArrayList<>();
        for (final long raw : setup.later().stream().sorted().toList()) {
            childrenOf(raw).stream()
                    .filter(meta -> "Events".equals(meta.getTypeName()))
                    .map(Meta::getId)
                    .max(Comparator.naturalOrder())
                    .ifPresent(events::add);
        }
        if (events.isEmpty()) {
            score.problem("after promotion: production made no Events of the later data to search the index for");
            return;
        }
        final List<EvalScore.BuildIndex> given = new ArrayList<>();
        final Indexed before = setup.built().indexed();
        if (before != null) {
            given.add(new EvalScore.BuildIndex(before.index(), before.name(), before.pipeline()));
        }
        final List<EvalScore.BuildIndex> indexes = EvalScore.buildIndexes(LuceneIndexDoc.TYPE, given,
                indexCalls(calls));
        final List<Long> streams = indexedStreams(evalCase, events);
        final IndexSearch searched = searchIndexes(build, indexes, "lucene", streams,
                indexedDocuments(evalCase, streams));
        if (searched.found() == null) {
            score.problem("after promotion, index searches: " + searched.failed());
        } else {
            score.note("after promotion, production's Events of the later data found in index "
                       + indexes.stream()
                               .filter(index -> index.uuid().equals(searched.found()))
                               .map(EvalScore.BuildIndex::name)
                               .findFirst()
                               .orElse(searched.found()));
        }
    }

    /// Enables each processor filter a promotion made, disabled (its `processing_filters` and
    /// `follow_on_filters`), as the user would in Stroom.
    ///
    /// @param promoted promote_build's answer once promoted.
    /// @return The filters enabled.
    List<Integer> enablePromotedFilters(final Map<String, Object> promoted) {
        final List<Integer> enabled = new ArrayList<>();
        final List<Map<String, Object>> made = new ArrayList<>(list(promoted, "processing_filters"));
        made.addAll(list(promoted, "follow_on_filters"));
        for (final Map<String, Object> filter : made) {
            if (filter.get("filter_id") != null) {
                final int filterId = (int) number(filter.get("filter_id"));
                if (!enabled.contains(filterId)) {
                    enabled.add(filterId);
                    asUser(admin, () -> processorFilterService.setEnabled(filterId, true));
                }
            }
        }
        return enabled;
    }

    /// Scores a later build's new version ([EvalScore#scoreNewVersion]) once it is promoted and its filters enabled:
    /// the latest Events stream of each raw stream of the case's later data, who wrote it and when, against the
    /// setup's pipeline and the build's promotion (the first promote_build call among its calls that promoted it).
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param setup    What the case's setup left.
    /// @param calls    The build's calls, in the order made.
    void scoreNewVersion(final Map<String, Object> evalCase,
                         final EvalScore score,
                         final Setup setup,
                         final List<McpTestClient.Called> calls) {
        if (setup == null || EvalCases.map(EvalCases.map(evalCase.get("expected")).get("new_version")).isEmpty()) {
            return;
        }
        final Long promotedMs = calls.stream()
                .filter(call -> "promote_build".equals(call.tool()) && call.result() != null
                                && !Boolean.TRUE.equals(call.result().isError())
                                && callJson(call).get("promoted") != null)
                .map(McpTestClient.Called::doneMs)
                .findFirst()
                .orElse(null);
        final List<EvalScore.LatestEvents> latest = new ArrayList<>();
        for (final long raw : setup.later()) {
            final Meta events = childrenOf(raw).stream()
                    .filter(meta -> "Events".equals(meta.getTypeName()))
                    .max(Comparator.comparingLong(Meta::getId))
                    .orElse(null);
            if (events == null) {
                latest.add(new EvalScore.LatestEvents(raw, null, false, 0L));
                continue;
            }
            final String pipeline = events.getPipelineUuid();
            final boolean production = pipeline != null && !folderOf(pipeline).contains(WORKSPACE);
            latest.add(new EvalScore.LatestEvents(raw, pipeline, production, events.getCreateMs()));
        }
        score.scoreNewVersion(evalCase, setup.built().pipeline(), promotedMs, latest);
    }

    /// Production at work once the case's build is scored, as the user would have it: every processor filter the
    /// case's own promotions made ([#enablePromotedFilters]) enabled, Stroom's processing run, and each of the
    /// translating filters' streams (of its feeds and stream type) checked for Events its pipeline made. Done last, as
    /// nothing scored after it reads streams: processing replaces streams (Error streams among them) a check reads.
    ///
    /// A stream the build's processing had already made Events of and the filter's pipeline made none of once
    /// promoted is a problem,
    /// as is a filter whose pipeline made no Events of any stream; a stream no pipeline made Events of (all its records
    /// held back or in error) is counted in a note.
    ///
    /// @param score The case's score.
    /// @param calls The case's own calls (not its setup's), in the order made.
    void scoreProduction(final EvalScore score, final List<McpTestClient.Called> calls) {
        final List<McpTestClient.Called> promotions = calls.stream()
                .filter(call -> "promote_build".equals(call.tool()) && call.result() != null
                                && !Boolean.TRUE.equals(call.result().isError())
                                && callJson(call).get("promoted") != null)
                .toList();
        if (promotions.isEmpty()) {
            return;
        }
        final List<Integer> enabled = new ArrayList<>();
        for (final McpTestClient.Called promotion : promotions) {
            enabled.addAll(enablePromotedFilters(callJson(promotion)));
        }
        if (enabled.isEmpty()) {
            score.note("production: the promotion made no processor filter to enable");
            return;
        }
        processAll();
        flushIndexShards();
        int checked = 0;
        int withoutEvents = 0;
        for (final McpTestClient.Called promotion : promotions) {
            // The build's own Events are its pipeline's too (promotion moves the pipeline): production's are those
            // made once it was promoted.
            final long promotedMs = promotion.doneMs();
            for (final Map<String, Object> filter : list(callJson(promotion), "processing_filters")) {
                final String streamType = String.valueOf(filter.getOrDefault("stream_type",
                        StreamTypeNames.RAW_EVENTS));
                if (filter.get("filter_id") == null || StreamTypeNames.EVENTS.equals(streamType)) {
                    continue;
                }
                final int filterId = (int) number(filter.get("filter_id"));
                final String pipeline = filterPipeline(filterId);
                final List<String> feeds = filter.get("feeds") != null
                        ? strings(filter, "feeds")
                        : filter.get("feed") != null
                                ? List.of(String.valueOf(filter.get("feed")))
                                : List.of();
                int made = 0;
                final List<Long> missed = new ArrayList<>();
                for (final String feed : feeds) {
                    for (final Meta stream : streamsOf(feed)) {
                        if (!streamType.equals(stream.getTypeName())) {
                            continue;
                        }
                        checked++;
                        final List<Meta> events = childrenOf(stream.getId()).stream()
                                .filter(child -> StreamTypeNames.EVENTS.equals(child.getTypeName()))
                                .toList();
                        if (events.stream().anyMatch(child -> Objects.equals(pipeline, child.getPipelineUuid())
                                                              && child.getCreateMs() >= promotedMs)) {
                            made++;
                        } else if (!events.isEmpty()) {
                            missed.add(stream.getId());
                        } else {
                            withoutEvents++;
                        }
                    }
                }
                if (!missed.isEmpty()) {
                    score.problem("production: filter " + filterId + " ('" + filter.get("pipeline") + "'), enabled, "
                                  + "made no Events of stream(s) " + missed + " that the build's processing made "
                                  + "Events of");
                } else if (made == 0) {
                    score.problem("production: filter " + filterId + " ('" + filter.get("pipeline") + "'), enabled, "
                                  + "made no Events of the " + streamType + " streams of " + feeds);
                }
            }
        }
        score.note("production: filter(s) " + enabled + " enabled, " + checked + " stream(s) checked"
                   + (withoutEvents == 0
                ? ""
                : ", " + withoutEvents + " with no Events from any pipeline"));
    }

    // The pipeline a processor filter processes with: its UUID.
    private String filterPipeline(final int filterId) {
        final ProcessorFilter filter = asUser(admin, () -> processorFilterService.fetch(filterId).orElseThrow(() ->
                new AssertionError("No processor filter " + filterId)));
        final DocRef pipeline = filter.getPipeline();
        return pipeline != null
                ? pipeline.getUuid()
                : filter.getPipelineUuid();
    }

    /// Scores the vendor documentation the user gave as kept ([EvalScore#scoreDocsKept]): the text of every
    /// Documentation doc under the eval feeds' folder (where promotion puts the source's documents) and in the
    /// build's folder.
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param build    The build.
    void scoreDocsKept(final Map<String, Object> evalCase, final EvalScore score, final String build) {
        if (!Boolean.TRUE.equals(EvalCases.map(evalCase.get("expected")).get("docs_kept"))) {
            return;
        }
        final List<String> texts = new ArrayList<>();
        for (final String folder : List.of("System/" + FEEDS, "System/" + WORKSPACE + "/" + build)) {
            final List<ExplorerNode> nodes = securityContext.asProcessingUserResult(() -> findFolder(folder)
                    .map(found -> explorerNodeService.getDescendants(found.getDocRef()))
                    .orElse(List.of()));
            nodes.stream()
                    .filter(node -> DocumentationDoc.TYPE.equals(node.getType()))
                    .forEach(node -> texts.add(documentation(node.getUuid())));
        }
        score.scoreDocsKept(evalCase, texts);
    }

    /// Scores a build's calls against the case's `expected.calls` ([EvalScore#scoreCalls]).
    ///
    /// @param evalCase The case.
    /// @param score    Its score.
    /// @param calls    The build's calls, in the order made.
    static void scoreCalls(final Map<String, Object> evalCase,
                           final EvalScore score,
                           final List<McpTestClient.Called> calls) {
        if (EvalCases.map(EvalCases.map(evalCase.get("expected")).get("calls")).isEmpty()) {
            return;
        }
        score.scoreCalls(evalCase, evalCalls(calls));
    }

    /// The calls as [EvalScore] scores them: each its tool, arguments and result as text, and whether it failed.
    ///
    /// @param calls The calls, in the order made.
    /// @return The calls to score.
    static List<EvalScore.Call> evalCalls(final List<McpTestClient.Called> calls) {
        return calls.stream()
                .map(call -> new EvalScore.Call(call.tool(), jsonOf(call.arguments()), callText(call),
                        call.result() != null && Boolean.TRUE.equals(call.result().isError())))
                .toList();
    }

    // A call's result as text: its structured content (as the harness keeps an agent's), else its text.
    private static String callText(final McpTestClient.Called call) {
        if (call.result() == null) {
            return "";
        }
        if (call.result().structuredContent() != null) {
            return jsonOf(call.result().structuredContent());
        }
        return McpTestClient.text(call.result());
    }

    // A call's result as JSON, or empty when it isn't.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> callJson(final McpTestClient.Called call) {
        if (call.result().structuredContent() instanceof final Map<?, ?> json) {
            return (Map<String, Object>) json;
        }
        try {
            return JsonUtil.readValue(McpTestClient.text(call.result()), Map.class);
        } catch (final RuntimeException e) {
            return Map.of();
        }
    }

    // Up to count events from first, reading on past the size limit; and how many the stream holds.
    private Read readEvents(final long stream, final int first, final int count) {
        final List<String> got = new ArrayList<>();
        Integer total = null;
        int from = first;
        while (got.size() < count) {
            final Map<String, Object> read = json("fetch_events", args("stream_id", stream, "first_record", from,
                    "record_count", Math.min(100, count - got.size()), "max_chars", 200_000));
            final List<String> records = strings(read, "records");
            got.addAll(records);
            if (read.get("total_records") instanceof final Number number) {
                total = number.intValue();
            }
            from = read.get("next_first_record") instanceof final Number next
                    ? next.intValue()
                    : from + records.size();
            if (records.isEmpty() || (total != null && from >= total)) {
                break;
            }
        }
        return new Read(got, total);
    }

    // As the user's terminal runs the command upload_sample files= gives for the file.
    private long uploadFile(final String feed, final EvalCases.SampleFile file) {
        final String path = "/home/user/" + file.name();
        final Map<String, Object> given = json("upload_sample", args("feed", feed, "files", List.of(path)));
        final Map<String, Object> command = list(given, "commands").getFirst();
        final McpTerminal.Posted posted = McpTerminal.run(injector, admin, (String) command.get("bash"), path,
                file.data());
        assertThat(posted.status()).as("%s reached Stroom: %s", file.name(), posted.body()).isEqualTo(200);
        return number(posted.body().get("stream_id"));
    }

    // So many streams for a question's events, in a feed of the index's name.
    private List<Long> questionStreams(final String indexName, final int count) {
        final List<Long> streams = new ArrayList<>();
        asUser(admin, () -> {
            for (int i = 0; i < count; i++) {
                streams.add(metaService.create(MetaProperties.builder()
                        .feedName("EVAL-QUESTION-" + indexName.toUpperCase(Locale.ROOT))
                        .typeName(StreamTypeNames.EVENTS)
                        .createMs(System.currentTimeMillis())
                        .build(), Status.UNLOCKED).getId());
            }
        });
        return streams;
    }

    // A stream holding a question table's records as Events XML, an event a record in the table's order (as the
    // index's EventIds number them), in a feed of the index's name (`events_xml: records`): so fetch_events and
    // stream_meta read the events the index leads to (not "Unable to find any volume" for
    // a stream of no data).
    private long questionStream(final String indexName, final EvalCases.QuestionTable table) {
        return storeEvents("EVAL-QUESTION-" + indexName.toUpperCase(Locale.ROOT), table.records().stream()
                .map(record -> EvalQuestionRecords.tableEventXml(table, record))
                .toList());
    }

    // A question's records indexed into Elasticsearch, a keyword, long or date field a column, each record an event
    // of the stream.
    private static void seedElastic(final ElasticTestNode node,
                                    final String indexName,
                                    final EvalCases.QuestionTable table,
                                    final long stream) {
        final ObjectNode body = JsonUtil.getMapper().createObjectNode();
        body.putObject("settings").put("number_of_shards", 1).put("number_of_replicas", 0);
        final ObjectNode properties = body.putObject("mappings").putObject("properties");
        table.types().forEach((column, type) -> properties.putObject(column).put("type", "text".equals(type)
                ? "keyword"
                : type));
        properties.putObject(STREAM_ID).put("type", "long");
        properties.putObject(EVENT_ID).put("type", "long");
        node.createIndex(indexName, JsonUtil.writeValueAsString(body, false));
        // In batches, so a large question (case 82's months of every person's events) isn't one request body.
        ArrayNode documents = JsonUtil.getMapper().createArrayNode();
        for (int i = 0; i < table.records().size(); i++) {
            if (documents.size() >= BULK_BATCH) {
                node.bulkIndex(indexName, documents);
                documents = JsonUtil.getMapper().createArrayNode();
            }
            final ObjectNode document = documents.addObject();
            document.put("_id", String.valueOf(i + 1));
            table.records().get(i).forEach((column, value) -> {
                if ("long".equals(table.types().get(column))) {
                    document.put(column, Long.parseLong(value));
                } else {
                    document.put(column, value);
                }
            });
            document.put(STREAM_ID, stream);
            document.put(EVENT_ID, i + 1);
        }
        if (!documents.isEmpty()) {
            node.bulkIndex(indexName, documents);
        }
    }

    // A question's records in a Lucene index of the table's name, a field a column (text as keywords), each record
    // an event of one stream, flushed so searches see them.
    private DocRef questionLuceneIndex(final EvalCases.QuestionTable table, final ExplorerNode folder) {
        final ExplorerNode created = create(LuceneIndexDoc.TYPE, table.name(), folder);
        final LuceneIndexField streamId = LuceneIndexField.createIdField(STREAM_ID);
        final LuceneIndexField eventId = LuceneIndexField.createIdField(EVENT_ID);
        final Map<String, LuceneIndexField> fields = new LinkedHashMap<>();
        table.types().forEach((column, type) -> fields.put(column, LuceneIndexField.builder()
                .fldName(column)
                .fldType(luceneType(type))
                .analyzerType("text".equals(type)
                        ? AnalyzerType.KEYWORD
                        : AnalyzerType.ALPHA_NUMERIC)
                .caseSensitive("text".equals(type))
                .indexed(true)
                .stored(true)
                .build()));
        final List<LuceneIndexField> all = new ArrayList<>(List.of(streamId, eventId));
        all.addAll(fields.values());
        final LuceneIndexDoc doc = asUser(admin, () -> {
            indexStore.writeDocument(indexStore.readDocument(created.getDocRef()).copy()
                    .fields(all)
                    .timeField(table.timeField())
                    .volumeGroupName("Default Volume Group")
                    .build());
            return indexStore.readDocument(created.getDocRef());
        });
        final long stream = questionStreams(table.name().replaceAll("\\W+", "-"), 1).getFirst();
        final IndexShardKey key = IndexShardKey.createKey(doc);
        securityContext.asProcessingUser(() -> {
            for (int i = 0; i < table.records().size(); i++) {
                final IndexDocument document = new IndexDocument();
                document.add(new FieldValue(streamId, ValLong.create(stream)));
                document.add(new FieldValue(eventId, ValLong.create(i + 1)));
                table.records().get(i).forEach((column, value) -> {
                    final LuceneIndexField field = fields.get(column);
                    document.add(new FieldValue(field, luceneValue(table.types().get(column), value)));
                });
                indexer.addDocument(key, document);
            }
        });
        flushIndexShards();
        return created.getDocRef();
    }

    // A question's CSV records in a data connection of the table's name, a column each with its type.
    private DocRef questionDataConnection(final EvalCases.QuestionTable table) {
        final ExplorerNode created = create(DataConnectionDoc.TYPE, table.name(), templateFolder());
        final List<DataColumn> columns = new ArrayList<>();
        table.types().forEach((column, type) -> columns.add(new DataColumn(column, columnType(type))));
        final StringBuilder csv = new StringBuilder(String.join(",", table.types().keySet())).append('\n');
        table.records().forEach(record -> csv.append(String.join(",", record.values())).append('\n'));
        asUser(admin, () -> dataConnectionStore.writeDocument(dataConnectionStore.readDocument(created.getDocRef())
                .copy()
                .sourceType(DataConnectionType.CSV)
                .csv(CsvSettings.builder()
                        .columns(columns)
                        .data(csv.toString())
                        .build())
                .build()));
        return created.getDocRef();
    }

    // A question's column type as a Lucene field's.
    private static FieldType luceneType(final String type) {
        return switch (type) {
            case "long" -> FieldType.LONG;
            case "date" -> FieldType.DATE;
            default -> FieldType.TEXT;
        };
    }

    // A question's value as a Lucene field holds it.
    private static Val luceneValue(final String type, final String value) {
        return switch (type) {
            case "long" -> ValLong.create(Long.parseLong(value));
            case "date" -> ValDate.create(Instant.parse(value).toEpochMilli());
            default -> ValString.create(value);
        };
    }

    // A question's column type as a data connection's.
    private static DataColumnType columnType(final String type) {
        return switch (type) {
            case "long" -> DataColumnType.LONG;
            case "date" -> DataColumnType.DATE;
            default -> DataColumnType.TEXT;
        };
    }

    // The table run_stroomql wrote (its result names the file): its `columns` and `rows`, each cell as text.
    private Map<String, Object> stroomQlTable(final String result) {
        final Matcher matcher = STROOMQL_RESULTS.matcher(result);
        if (!matcher.find()) {
            return Map.of();
        }
        final String file = McpTestClient.text(client.call("read_file", args("path", matcher.group(1),
                "count", 1_000)));
        return markdownTable(file);
    }

    /// The first Markdown table in a text (lines read with read_file, numbered, are read past their numbers): its
    /// `columns` and `rows`, each cell as text.
    ///
    /// @param text The text.
    /// @return The table's `columns` and `rows`, both empty if there is none.
    static Map<String, Object> markdownTable(final String text) {
        List<String> header = null;
        final List<List<String>> rows = new ArrayList<>();
        for (final String line : text.split("\n")) {
            final int tab = line.indexOf('\t');
            final String row = tab < 0
                    ? line
                    : line.substring(tab + 1);
            if (!row.startsWith("|") || row.startsWith("| ---") || row.startsWith("|---")) {
                continue;
            }
            final List<String> cells = new ArrayList<>();
            for (final String cell : row.substring(1, row.lastIndexOf('|')).split("\\|", -1)) {
                cells.add(cell.strip());
            }
            if (header == null) {
                header = cells;
            } else {
                rows.add(cells);
            }
        }
        final Map<String, Object> table = new LinkedHashMap<>();
        table.put("columns", header == null
                ? List.of()
                : header);
        table.put("rows", rows);
        return table;
    }

    private List<String> luceneFields(final DocRef index) {
        return asUser(admin, () -> indexFieldService.findFields(new FindFieldCriteria(new PageRequest(0, 500),
                FindFieldCriteria.DEFAULT_SORT_LIST, index)).getValues().stream().map(Field::getFldName).toList());
    }

    // pipeline_writes.element_id: XMLFragmentParser is xmlFragmentParser, DSParser dsParser (a leading acronym is
    // lowered whole).
    private static String elementId(final String elementType) {
        final String lowered = Pattern.compile("^[A-Z]+(?=[A-Z][a-z])").matcher(elementType)
                .replaceFirst(match -> match.group().toLowerCase());
        return Character.toLowerCase(lowered.charAt(0)) + lowered.substring(1);
    }

    // --------------------------------------------------------------------------------

    /// A case's processor filter outside its build ([#setUpLegacyFilter]).
    ///
    /// @param filterId Its id.
    /// @param pipeline Its pipeline.
    /// @param said     It in words as made: enabled or not, and what it selects.
    record LegacyFilter(int filterId, DocRef pipeline, String said) {

    }

    /// What a case's setup left ([#setUp]).
    ///
    /// @param feed   The feed, promoted to [#FEEDS].
    /// @param build  The setup's build, promoted.
    /// @param built  What its reference build made.
    /// @param before Its group's pipeline, XSLT and index as it left them, for the case's score.
    /// @param later  The case's later data's raw streams ([EvalCases#later]), which the case's build processes in
    ///               place of the setup's; none if it has none.
    /// @param notes  The feed's source notes as the setup's promotion left them (their JSON block: every group's
    ///               catalogue and the notes they share), or null for none.
    record Setup(String feed,
                 String build,
                 Built built,
                 EvalScore.Before before,
                 List<Long> later,
                 Map<String, Object> notes) {

    }

    /// What a reference build made.
    ///
    /// @param raws         The feed's raw streams it processed.
    /// @param group        Its source type group, or null for none.
    /// @param pipeline     Its events pipeline's UUID (a working copy, for a promoted group joined).
    /// @param pipelineName The pipeline's name.
    /// @param xslt         The group's XSLT's UUID, or the build's own for a build with no group.
    /// @param indexed      Its index, or null if it reached none.
    record Built(List<Long> raws,
                 String group,
                 String pipeline,
                 String pipelineName,
                 String xslt,
                 Indexed indexed) {

    }

    /// A build's index.
    ///
    /// @param index    The index's UUID.
    /// @param name     Its name.
    /// @param pipeline Its indexing pipeline's UUID.
    record Indexed(String index, String name, String pipeline) {

    }

    /// A new version of a setup's pipeline, copied into a build.
    ///
    /// @param pipeline The copy's UUID.
    /// @param name     Its name.
    /// @param xslt     Its own translation XSLT's UUID.
    /// Where [AbstractEvalTest#searchIndexes] found a build's Events.
    ///
    /// @param found  The UUID of the first index doc whose verification passed, or null for none.
    /// @param failed Each search that didn't pass, said.
    record IndexSearch(String found, List<String> failed) {

    }

    record Copied(String pipeline, String name, String xslt) {

    }

    /// A manual read by section: its section prefix (`<Reference doc name>:`), title and outline.
    private record LongManual(String prefix, String title, ManualOutline outline) {

    }

    private record Read(List<String> records, Integer total) {

    }


    // --------------------------------------------------------------------------------


    /// A question's index.
    ///
    /// @param node      The Elasticsearch node holding it.
    /// @param indexName Its name there.
    /// @param doc       Its Elastic Index doc.
    /// @param cluster   The Elastic Cluster doc it is on.
    /// @param feed      The Feed doc of the stream holding its events' Events XML, or null if Stroom holds none.
    record QuestionIndex(ElasticTestNode node, String indexName, DocRef doc, DocRef cluster, DocRef feed) {

    }

    /// A question's data in Stroom ([#questionData]).
    ///
    /// @param elastic  Its Elasticsearch index, or null if it has none.
    /// @param docs     The documents its data is read through: its indexes (and the Elastic Cluster), its data
    ///                 connections.
    /// @param removals Removes each document left beside the indexes that would apply to the next case (its AGENTS
    ///                 doc).
    record QuestionData(QuestionIndex elastic, List<DocRef> docs, List<Runnable> removals) {

        /// Copies the lists.
        QuestionData {
            docs = List.copyOf(docs);
            removals = List.copyOf(removals);
        }

        /// Removes what Stroom doesn't remove between cases: the AGENTS doc, the Elasticsearch index.
        void remove() {
            removals.forEach(Runnable::run);
            if (elastic != null) {
                elastic.node().deleteIndices(elastic.indexName());
            }
        }
    }

    /// What a skill case's setup left ([#setUpSkill]).
    ///
    /// @param data          Its data.
    /// @param user          The user who chats.
    /// @param chats         Runs and reads the chat.
    /// @param scripted      The scripted model's server, for the setup's turns and a reference's.
    /// @param scriptedModel The model doc of the scripted model.
    /// @param chat          The chat, holding the setup's turns.
    /// @param baseline      A timeline case's tables as the setup's turns left them, by path ([EvalTimelineScore]).
    /// @param stored        The streams the setup's turns stored (a turn's `store_streams`), in order.
    record SkillSetup(QuestionData data,
                      UserRef user,
                      EvalChat chats,
                      FakeModelServer scripted,
                      DocRef scriptedModel,
                      AiChat chat,
                      Map<String, String> baseline,
                      List<Long> stored) implements AutoCloseable {

        /// Stops the scripted model and removes the data Stroom doesn't remove between cases.
        @Override
        public void close() {
            scripted.close();
            data.remove();
        }
    }


    // --------------------------------------------------------------------------------


    /// What a CEF forwarder case's setup made.
    ///
    /// @param events     The feed's Events stream.
    /// @param template   The forwarding template's UUID.
    /// @param shared     Its shared XSLT's UUID.
    /// @param sharedCode The shared XSLT as the setup wrote it.
    record Forwarding(long events, String template, String shared, String sharedCode) {

    }
}
