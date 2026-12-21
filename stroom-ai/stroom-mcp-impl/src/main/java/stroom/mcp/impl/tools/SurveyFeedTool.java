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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiSamplingConfig;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.IntegerSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.catalogue.KindGroups;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.draft.NameClashes;
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.ai.impl.tools.sample.FeedSampling.SurveyRecord;
import stroom.ai.impl.tools.sample.FieldBlocks;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.KindEntries;
import stroom.ai.impl.tools.sample.KindFields;
import stroom.ai.impl.tools.sample.KindValues;
import stroom.ai.impl.tools.sample.PartSampler;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.sample.SourceTypeEvidence;
import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.sample.SourceTypeHeaders;
import stroom.ai.impl.tools.sample.SourceTypeMeta;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeReading;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.StroomInput;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.UnreadItems;
import stroom.ai.impl.tools.streams.RecordPicks;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamReader.RawHead;
import stroom.ai.impl.tools.streams.StreamReader.StreamReadException;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.ai.shared.AiToolCategory;
import stroom.data.shared.StreamTypeNames;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;
import stroom.util.shared.UserRef;
import stroom.util.time.StroomDuration;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.LongFunction;
import java.util.function.LongUnaryOperator;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/// `survey_feed` - samples a feed's streams spread over its lifetime and groups their records into shapes (kinds of
/// event), keeping the survey in a build's survey doc when given a build. It reads streams as the user, and writes only
/// the survey doc, through [WriteGuard].
///
/// It is heavy (a run slot over `/mcp`): it stops between streams when its thread is interrupted, and at the
/// session's time limit for a call it stops reading and returns what it has read, for the next call to carry on
/// from.
class SurveyFeedTool extends AbstractBuiltInTool implements FeedParts {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SurveyFeedTool.class);

    /// The result's key saying the source type field changed and the survey started afresh under it.
    static final String FIELD_CHANGED_KEY = "source_type_field_changed";
    /// The result's key for the text fields whose values list items written `word:value` that no pairs reading
    /// reads ([UnreadItems]).
    static final String UNREAD_ITEMS = "unread_items";
    /// The result's key for the note naming the record fields that are one name once white space is normalised
    /// ([NameClashes#surveyNote]).
    static final String NAME_CLASHES = "field_name_clashes";
    static final String FEED_ARG = "feed";
    static final String STREAM_TYPE_ARG = "stream_type";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String MAX_STREAMS_ARG = "max_streams";
    static final String SKIP_STREAM_IDS_ARG = "skip_stream_ids";
    static final String KNOWN_KINDS_ARG = "known_kinds";
    /// The result's key for how many streams were left out as still being written (Locked).
    static final String BEING_WRITTEN = "being_written";
    /// Said when a stream's delimited records hold quoted values over several lines (otherwise a Data Splitter built
    /// from the first lines, which held none, splits each such record into pieces in processing).
    static final String QUOTED_NEWLINES_NOTE = "Some quoted values in streams {streams} run over several lines. "
                                               + "The Data Splitter must read a record to its end outside quotes "
                                               + "(build_data_splitter spec quoted_newlines=true, saved over the "
                                               + "converter), or processing splits each such record into pieces: "
                                               + "the first translated with fields missing, the rest unmatched.";
    static final String MAX_CHARS_ARG = "max_chars_per_stream";
    /// The most windows read from further into a part than its head, spread to its end.
    static final int WINDOWS = 8;
    // How many times the records a call reads a head is split into, for those read to be spread over them.
    static final int SPLIT_MORE = 4;
    /// The most characters in a window.
    static final int WINDOW_CHARS = 250_000;
    // Further examples a shape shows where they differ, for how many shapes, and how long each.
    private static final int MORE_EXAMPLES = 2;
    private static final int SHAPES_WITH_MORE = 20;
    private static final int MORE_EXAMPLE_CHARS = 300;
    // The records that may list word:value items each shape keeps for the unread_items note first, the most all keep
    // past them together, and the most kept in all, however many shapes (Shapes#keepListing).
    private static final int LISTING_EACH = 5;
    private static final int LISTING_MORE = UnreadItems.MAX_VALUES;
    private static final int LISTING_MOST = 2_000;
    // Formats of one record a line, read from a window as from the head; not XML, a JSON document, or records of
    // several lines, whose records a window can't be started in. Lines of mixed formats too (otherwise a NetScaler
    // stream read to its 10,000th record is never offered deeper, and kinds only further in are found at processing),
    // and syslog (otherwise a mail gateway's 30,000-line streams can only be stopped at, "can't be read further in a
    // call").
    private static final Set<String> WINDOWED = Set.of(RecordSplitter.DELIMITED, RecordSplitter.JSON_LINES,
            SampleProfiler.KEY_VALUE_FORMAT, SampleProfiler.CEF_FORMAT, SampleProfiler.CRI,
            RecordSplitter.UNKNOWN_TEXT, SampleProfiler.MIXED_LINES, SampleProfiler.SYSLOG_3164_FORMAT,
            SampleProfiler.SYSLOG_5424_FORMAT);
    // Formats whose records may run over several lines, so a window can be started in one only when none does.
    private static final Set<String> LINES_UNLESS_SEEN = Set.of(SampleProfiler.MIXED_LINES,
            SampleProfiler.SYSLOG_3164_FORMAT, SampleProfiler.SYSLOG_5424_FORMAT);
    static final String MAX_PARTS_ARG = "max_parts_per_stream";
    /// The most streams the source type candidates are read from by default: the first of those picked, spread over
    /// the feed's life (newest, oldest, the middle...), so sources that write only now and then are seen.
    static final int CANDIDATE_STREAMS = 5;
    // A text's name as SampleStreamTexts names it: `stream <id>` or `stream <id> part <part>`.
    private static final Pattern TEXT_NAME = Pattern.compile("stream (\\d+)(?: part (\\d+))?");
    // The most source type values a census reply lists (every one is in the survey state, and record_source_types
    // lists them all).
    private static final int CENSUS_VALUES_SAID = 30;
    // The most parts whose headers are read for the source type field candidates, over the streams whose heads are
    // read: each part's meta, and (only where a header could be format-backed) the start of its records.
    private static final int HEADER_PARTS = 60;
    // The characters of a part read to tell its records' format, and the records split from them.
    private static final int FORMAT_CHARS = 8_000;
    private static final int FORMAT_RECORDS = 40;
    /// What streams picked from the whole feed are spread over, in words.
    static final String FEED_LIFE = "the feed's life";
    /// The most records the source type candidates are read from by default, shared by their streams: the records a
    /// feed's stream head was split into for them before (FeedSampling.FEED_RECORDS times SPLIT_MORE), a quick look
    /// before the question, now spread over the streams.
    static final int CANDIDATE_RECORDS = FeedSampling.FEED_RECORDS * SPLIT_MORE;
    /// Why a stream read only in part can't be read further, in its `per_stream` entry.
    static final String NOT_READ_FURTHER = "not_read_further";
    /// The parts of a stream of several read, in its `per_stream` entry.
    static final String PARTS_READ = "parts_read";
    /// The most parts of a stream read.
    static final int MAX_PARTS = 20;
    /// The parts of each of a feed's streams read by default when it is sampled across its life.
    static final int FEED_PARTS = 3;
    static final String MAX_RECORDS_ARG = "max_records_per_stream";
    static final String READ_DEEPER_ARG = "read_deeper";
    static final String KIND_FIELD_ARG = "kind_field";
    static final String ACCEPT_ARG = "accept_as_is";
    /// The result's key saying accept_as_is was set aside, nothing having been read.
    static final String ACCEPT_SET_ASIDE_KEY = "accept_as_is_set_aside";
    // The answers to going ahead with the survey as it is, and to streams that can't be read further in a call.
    static final String ACCEPT = "Go ahead with the survey as it is";
    static final String KEEP_SURVEYING = "Keep surveying";
    // The answers in the go-ahead form, each said whole, that go ahead with the survey as it is.
    private static final List<String> GO_AHEAD_ANSWERS = Stream.concat(Stream.of(ACCEPT),
            Consent.YES_ANSWERS.stream()).toList();
    // The answers in the go-ahead form, each said whole, that keep on surveying.
    private static final List<String> KEEP_SURVEYING_ANSWERS = List.of(KEEP_SURVEYING, "no", "keep going",
            "carry on surveying", "survey more");
    // The question of the form that asks which field says each record's source.
    static final String SOURCE_FIELD_QUESTION = "Which field says which source a record came from?";
    // The answers in that form, each said whole, that say the feed is one source.
    private static final List<String> ONE_SOURCE_ANSWERS = List.of(SourceTypeFields.NOT_AGGREGATED, "none", "no",
            "one source", "not aggregated", "not an aggregated feed", "-");
    // The question asked before going ahead with the survey as it is.
    static final String ACCEPT_QUESTION = "Go ahead with the survey as it is?";
    // The question asked of streams read only in part that can't be read further.
    private static final String STOP_QUESTION = "Stop and accept them as read, or step records further in first?";
    static final String STOP_THERE = "Stop and accept them as read";
    static final String STEP_FURTHER = "Step records further in first";
    // The share of a part's budget its windows take when it is read in order from its start: a quarter.
    private static final int WINDOW_SHARE = 4;
    // How many more records than the budget a build's scope may have split from a head or window to find its own: a
    // scope of a tenth of the records gets its budget from the text a whole-feed survey reads.
    static final int SCOPE_SPREAD = 10;
    static final String EXAMPLES_ARG = "examples_per_kind";
    // The most kinds whose new fields a call names.
    private static final int MOST_NEW_FIELD_KINDS = 20;
    // The examples a kind keeps by default, chosen to cover its fields.
    static final int DEFAULT_EXAMPLES = 3;
    static final String BUILD_ARG = "build";
    static final String SOURCE_TYPE_FIELD_ARG = "source_type_field";
    /// The result's key saying a step written as an XML entity was read as `>`.
    static final String ESCAPED_STEP_KEY = "source_type_field_note";
    /// What the result says of a step written as an XML entity.
    static final String ESCAPED_STEP_NOTE = "source_type_field's '&gt;' was read as the step '>': write '>' plainly.";
    static final String AGGREGATED_ARG = "aggregated";
    static final String WHOLE_FEED_ARG = "whole_feed";
    static final String FIND_ARG = "find";
    /// The most of a feed's streams, newest first, a call with `find` picks from (those surveyed before left out).
    static final int FIND_STREAMS = 500;
    // The most source type values said where a find's streams held none of the row's records.
    private static final int VALUES_SAID = 5;

    // How often a wait for a worker's stream looks at the call's stop, and how long the workers are waited for to
    // end once the call does.
    private static final Duration STOP_POLL = Duration.ofMillis(100);
    // A syslog priority at a head's start (after any white space and byte order mark): lines, not XML.
    private static final Pattern SYSLOG_PRIORITY = Pattern.compile("^[\\s\uFEFF]*<\\d{1,3}>");
    // The characters of a part read to tell whether it begins as a JSON array.
    private static final int PROBE_CHARS = 1000;
    private static final Duration WORKERS_END = Duration.ofSeconds(10);
    /// The most characters read of a part, asked for.
    static final int MAX_CHARS = 5_000_000;
    // The most streams (or parts) said in a refusal for nothing readable, and the most characters of each one's
    // error.
    private static final int MOST_SAID_STREAMS = 5;
    private static final int MOST_SAID_CHARS = 200;
    // Who chose a source type field taken from the feed's registry.
    private static final String REGISTRY = "registry";
    /// The most fields naming the kind of event summed in `kinds`.
    static final int MAX_KIND_FIELDS = 5;
    /// The most values of each listed in `kinds`, commonest first: the survey doc lists them all.
    static final int MAX_KIND_VALUES = 100;
    /// The result's (and survey state's) key for the build's sample as the reply says it.
    static final String SAMPLE = SurveyDoc.SAMPLE;
    // The most stream ids of a sample found in one search.
    private static final int IDS_A_FIND = 500;
    // The most streams a call picks spread over the feed's life by searching slices of its time one at a time: more
    // are listed and spread in memory.
    private static final int MOST_SPREAD_BY_SLICES = 100;

    private final StreamReader streamReader;
    private final FeedNames feedNames;
    private final WriteGuard guard;
    private final SurveyDocuments surveyDocuments;
    private final Consent consent;
    private final FewerStreams fewerStreams;
    private final DocumentAccess documentAccess;
    private final AiAuditLog auditLog;
    private final SourceTypeRegistries besideFeed;
    private final Provider<BuildRecords> buildRecords;
    private final Provider<BuildPlan> plan;
    private final Provider<AiConfig> aiConfigProvider;
    private final SecurityContext securityContext;
    // Reads a build's records at its translation's input; none in tests that make the tool themselves.
    private Provider<TranslationInputs> translationInputs;
    // Stroom's tasks, whose child tasks the survey's workers are when the call runs as one; none in tests that make
    // the tool themselves.
    private TaskContextFactory taskContextFactory;
    // Chooses a build's sample (and keeps how fast surveys read); none in tests that make the tool themselves, whose
    // builds are surveyed as before samples were chosen.
    private SurveySamples samples;
    // Reads records where the source type census located them; none in tests that make the tool themselves.
    private Provider<SampleStreamTexts> sampleStreamTexts;

    @Inject
    SurveyFeedTool(final StreamReader streamReader,
                   final FeedNames feedNames,
                   final WriteGuard guard,
                   final SurveyDocuments surveyDocuments,
                   final Consent consent,
                   final FewerStreams fewerStreams,
                   final DocumentAccess documentAccess,
                   final AiAuditLog auditLog,
                   final SourceTypeRegistries besideFeed,
                   final Provider<BuildRecords> buildRecords,
                   final Provider<BuildPlan> plan,
                   final Provider<AiConfig> aiConfigProvider,
                   final SecurityContext securityContext) {
        super(ToolName.SURVEY_FEED);
        this.streamReader = streamReader;
        this.feedNames = feedNames;
        this.guard = guard;
        this.surveyDocuments = surveyDocuments;
        this.consent = consent;
        this.fewerStreams = fewerStreams;
        this.documentAccess = documentAccess;
        this.auditLog = auditLog;
        this.besideFeed = besideFeed;
        this.buildRecords = buildRecords;
        this.plan = plan;
        this.aiConfigProvider = aiConfigProvider;
        this.securityContext = securityContext;
    }

    /// Where a build's records are read at its translation's input (set by injection; none in tests that make the tool
    /// themselves): a pipeline described in place whose translation a pre-processor feeds is surveyed at what the
    /// pre-processor writes, not the parser.
    ///
    /// @param inputs The translation's inputs.
    @Inject
    void setTranslationInputs(final Provider<TranslationInputs> inputs) {
        this.translationInputs = inputs;
    }

    /// Stroom's tasks (set by injection; none in tests that make the tool themselves): where a call runs as a
    /// Stroom task (a chat run's), the streams its workers read are child tasks of it, shown under it in Server
    /// Tasks and stopped when it is terminated.
    ///
    /// @param taskContextFactory Stroom's task contexts.
    @Inject
    void setTaskContextFactory(final TaskContextFactory taskContextFactory) {
        this.taskContextFactory = taskContextFactory;
    }

    /// How a build's sample is chosen (set by injection; none in tests that make the tool themselves): asked on the
    /// build's first survey call, or named by it.
    ///
    /// @param samples Chooses a build's sample.
    @Inject
    void setSurveySamples(final SurveySamples samples) {
        this.samples = samples;
    }

    /// Reads records where the source type census located them (set by injection; none in tests that make the tool
    /// themselves): the values the first look at an aggregated feed didn't see are profiled from a few of their records
    /// before the user chooses the build's group.
    ///
    /// @param texts Reads a sample's records at their locations.
    @Inject
    void setSampleStreamTexts(final Provider<SampleStreamTexts> texts) {
        this.sampleStreamTexts = texts;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.PROCESSING;
    }

    @Override
    public boolean isReadOnly() {
        // With a build, it keeps the survey doc in it.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public boolean isReadOnly(final ToolCall call) {
        // Without a build it only reads.
        return stringArg(call, BUILD_ARG) == null;
    }

    @Override
    public boolean hasReadOnlyCalls() {
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It reads many streams.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .requires(AppPermission.VIEW_DATA_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW)
                .note("The feed's streams are read as the user, who needs View on the feed; with a build, the "
                      + "survey doc is made in (or changed in) the build's folder as the user.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description("Sample a feed's streams spread over its lifetime (newest, oldest, then the middle, "
                             + "then the quarters...) and group their records into kinds of event: by the values of "
                             + "the fields that name the event for structured data (else by their fields), by masked "
                             + "message templates for syslog and other text. Only the head of each stream's parts is "
                             + "read (max_chars_per_stream a part; max_parts_per_stream parts, spread through a stream "
                             + "of more from its first to its last), so multi-GB streams cost the same as small "
                             + "ones; a sample's streams (stream_ids), and a feed's last streams "
                             + "(fewer left than max_streams), are read whole up to 2,000,000 characters a part "
                             + "(unless configured), and coverage says when one wasn't (the feed is then not "
                             + "covered). Every call reads "
                             + "all max_streams streams it picks (a quiet feed's rare kinds of event can sit behind "
                             + "several streams with nothing new). The feed counts as "
                             + "covered (saturated) when a call with known_kinds reads a full max_streams "
                             + "with nothing new (no new kind; with a build, no new field of a kind either), or when "
                             + "every stream has been read. Returns each kind with its count, share, fields and "
                             + "examples (chosen to cover its fields), and where each example is (stream, part, "
                             + "record) for step_records. Call again with skip_stream_ids (all streams read so far) "
                             + "and known_kinds to read further streams for kinds of event not seen yet. With a "
                             + "build, the results are kept in (and continued from) the build's survey doc; for an "
                             + "aggregated feed, calls first count the source type field over the whole sample (the "
                             + "census), and once the build's scope over its source types is chosen "
                             + "(record_source_types), only the scope's records are surveyed, the others counted by "
                             + "source type. stream_coverage says when the streams read were made (days, hours of "
                             + "the day) and which are quiet against the busiest. Every build has a sample: its "
                             + "first call on an existing feed asks the user which (a number of streams, or the "
                             + "latest hours, with a recommended cap), unless max_streams or a window (or both) "
                             + "gives it; a feed the build made, or of 20 streams or fewer, has all its streams. "
                             + "The build's survey reads only its sample, call by call, each stream to the sample's "
                             + "depth; it is covered (and processing can go ahead) once every one is read so, and "
                             + "the catalogue and processing work from it. Reads only, apart from that doc.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(FEED_ARG, "The feed that already holds the raw data.")
                        .addStringProperty(STREAM_TYPE_ARG, "Stream type to sample.")
                        .addProperty(STREAM_IDS_ARG, streamIdsSchema("Survey exactly these streams instead of picking "
                                                               + "from the feed: the sample streams an onboarding "
                                                               + "uploaded (one per file), to see every kind of "
                                                               + "event they hold and where. Not to pick an "
                                                               + "existing feed's streams: leave that to "
                                                               + "max_streams (fewer than 10 of them, by id, is "
                                                               + "confirmed by the user in a form)."))
                        .addIntegerProperty(MAX_STREAMS_ARG, "Streams to read, spread over the feed's lifetime: "
                                                             + "only a number the user gives. With build, the "
                                                             + "build's sample of that many (with a window, spread "
                                                             + "over it), taking the place of any before, said; "
                                                             + "left out, the user chooses the sample in a form. "
                                                             + "Without build, fewer than 10 is confirmed by the "
                                                             + "user in a form.")
                        .addProperty(SKIP_STREAM_IDS_ARG, streamIdsSchema("Streams already read (streams_read from "
                                                                    + "earlier calls): this call picks others."))
                        .addProperty(KNOWN_KINDS_ARG, stringArraySchema("Kinds from earlier calls (each "
                                                                        + "kind's `kind`); locations then only "
                                                                        + "cover new kinds."))
                        .addIntegerProperty(MAX_CHARS_ARG, "Read at most this many characters from the start of "
                                                           + "each part read (each part its own); big streams are "
                                                           + "only sampled at their head. Default 250,000, or "
                                                           + "2,000,000 (unless configured) for stream_ids and a "
                                                           + "feed's last streams (read whole).")
                        .addIntegerProperty(MAX_PARTS_ARG, "Parts of a stream to read (a stream of several files "
                                                           + "received at once has one each), not records: "
                                                           + "max_records_per_stream counts records. Default 3, "
                                                           + "or all (up to 20) for stream_ids and a feed's last "
                                                           + "streams; a stream of more has them chosen spread "
                                                           + "through it, its first and last among them.")
                        .addIntegerProperty(MAX_RECORDS_ARG, "Records read from each part of a stream: default 1,000, "
                                                             + "or 10,000 for stream_ids and a feed's last streams "
                                                             + "(read in order from the start, so the user can have "
                                                             + "a part read deeper).")
                        .addStringProperty(READ_DEEPER_ARG, "Only when the client shows no forms: what the user "
                                                            + "said, in the chat, when asked whether to read the "
                                                            + "parts read in part deeper ('stop', a number of "
                                                            + "records more, or 'to the end').")
                        .addStringProperty(KIND_FIELD_ARG, "A field whose values tell the records apart (e.g. "
                                                           + "'msg_act'; two as 'a, b'), a hint for the survey's "
                                                           + "coverage only (event types are catalogued by "
                                                           + "catalogue_event_types); a different one starts the "
                                                           + "survey afresh.")
                        .addStringProperty(ACCEPT_ARG, "Only after the user has said they want to stop the build's "
                                                       + "survey where it is, before it is covered (never to survey "
                                                       + "on, nor before any of it is read): 'true' (they confirm in "
                                                       + "a form), or, when the client shows no forms, what they said "
                                                       + "in the chat. Reads nothing: the survey is then covered as "
                                                       + "far as the user chose, and processing can go ahead.")
                        .addProperty(EXAMPLES_ARG, new IntegerSchema(null))
                        .addStringProperty(BUILD_ARG, "Keep the survey record in this build: a Documentation doc "
                                                      + "'<feed> - Survey' with the kinds of event, examples and "
                                                      + "survey state. An existing record is continued: its "
                                                      + "streams are skipped and its kinds are known. It stays "
                                                      + "in the build at promotion, so a later build surveys the "
                                                      + "feed afresh.")
                        .addStringProperty(SOURCE_TYPE_FIELD_ARG, "Only what the user said: the field that says "
                                                                  + "which source each record of an aggregated "
                                                                  + "feed came from (e.g. 'sourcetype', "
                                                                  + "'event.Workload'), a reading into a field "
                                                                  + "holding JSON, XML, a syslog header or "
                                                                  + "key=value ('event>logger_name'; readings "
                                                                  + "tried in turn joined by ' | ', e.g. "
                                                                  + "'event>logger_name | event>xml:@logger'; "
                                                                  + "'event>#format', by format alone, only as "
                                                                  + "their last resort), 'meta:<Attribute>' for a "
                                                                  + "stream meta attribute (a header each part of a "
                                                                  + "stream carries, as stroom:meta reads it), or "
                                                                  + "'none' when they say the feed is one source. "
                                                                  + "Unasked, the build's survey finds a candidate "
                                                                  + "itself and asks them (never a meta attribute); "
                                                                  + "given before they were asked, it is only "
                                                                  + "suggested in that form.")
                        .addBooleanProperty(AGGREGATED_ARG, "True when the user says the feed aggregates several "
                                                            + "sources: the survey looks harder for the field "
                                                            + "that tells them apart, and asks the user.")
                        .addBooleanProperty(WHOLE_FEED_ARG, "True when the user chooses to translate an "
                                                            + "aggregated feed whole, in no source type group: "
                                                            + "after the census the survey reads every record.")
                        .addStringProperty(SurveyWindow.TIME_FROM_ARG, "A window of time to survey instead of a "
                                                                       + "spread over the feed's life (ISO, e.g. "
                                                                       + "2026-11-22T00:00:00Z; time_to its end). "
                                                                       + "With build, the build's sample: its "
                                                                       + "recommended cap of streams spread over it "
                                                                       + "(max_streams for the user's own number). "
                                                                       + "Without, every stream created in it (past "
                                                                       + "the most a sample reads, that many spread "
                                                                       + "over it; more than "
                                                                       + SurveyWindow.ASKED_ABOVE + " confirmed by "
                                                                       + "the user in a form first). Read as many a "
                                                                       + "call as its time allows.")
                        .addStringProperty(SurveyWindow.TIME_TO_ARG, "The window's end (see time_from).")
                        .addIntegerProperty(SurveyWindow.LATEST_HOURS_ARG, "A window of the N hours before the "
                                                                           + "feed's newest stream (not before "
                                                                           + "now), read as time_from is.")
                        .addStringProperty(FIND_ARG, "With build: a source type registry row's name (e.g. one the "
                                                     + "user nominated that the survey hasn't met). Reads the "
                                                     + "feed's streams not surveyed yet, newest first (or just "
                                                     + "stream_ids), for that row's records until it has a few, "
                                                     + "and counts them into the build's survey; says which "
                                                     + "streams held them.")
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        // When the call started, before its own work: a table shown within ShownAgain.SHOWN_FRESH_MS of it is in view
        // for the form that follows.
        final long startedMs = System.currentTimeMillis();
        try {
            final Request request = request(call);
            if (!documentAccess.canViewData()) {
                throw new ToolRefusal("You don't have permission to view data, so the feed's streams can't be "
                                      + "read.");
            }
            refuseWindowWith(request);
            final List<Meta> chosen = metas(request.streamIds());
            final String feed = feed(call, context, request, chosen);
            // A search for one source type's records reads as many streams as it takes: no fewer to agree to.
            final Integer fewer = request.find() == null
                    ? confirmFewerStreams(call, context, feed, request, chosen)
                    : null;
            // One sentinel per build for a field separator: the build's, else the first chosen, recorded.
            final Map<String, Object> surveyed = SeparatorSentinels.recording(buildRecords, request.build(),
                    List.of(feed), List.of(), () -> withinTimeLimit(context, () -> survey(call, context, request, feed,
                            chosen, fewer, startedMs)));
            // A build's survey is a step of its plan (surveyed, then covered for an existing feed): what comes next.
            final Map<String, Object> result = new LinkedHashMap<>(request.build() == null || request.find() != null
                    ? surveyed
                    : plan.get().withNext(context, request.build(), surveyed));
            // A client outside Stroom takes only so much of a result; Stroom AI's chat keeps a large result itself,
            // and gives its model the outline in the result's stub.
            final String key = LargeResults.keyOf(request.build(), feed);
            final Map<String, Object> chatOutline = LargeResults.forCaller(context.caller(), result,
                    (caller, said, limit) -> SurveyOutline.outlineIfLarge(caller, context.workspace(), key, said,
                            limit));
            return JsonResults.of(result).withChatOutline(chatOutline);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final ToolTimeoutException e) {
            return JsonResults.refused(Thread.currentThread().isInterrupted()
                    ? "The survey was stopped: the call was cancelled."
                    : "The survey ran past this session's time limit for a call (" + limitText(context) + ") "
                      + "before it had read a stream: call again.");
        }
    }

    // The arguments, checked.
    private Request request(final ToolCall call) {
        final Integer maxChars = bounded(call, MAX_CHARS_ARG, 1000, MAX_CHARS);
        final Integer maxRecords = bounded(call, MAX_RECORDS_ARG, 10, FeedSampling.SAMPLE_RECORDS);
        // More than the most a sample reads is cut to it, and said.
        final Integer asked = bounded(call, MAX_STREAMS_ARG, 1, Integer.MAX_VALUE, "a whole number of 1 or more");
        final Integer maxStreams = asked == null
                ? null
                : Math.min(asked, sampling().getSurveyMaxStreams());
        return new Request(
                stringArg(call, FEED_ARG),
                NullSafe.nonBlankStringElse(stringArg(call, STREAM_TYPE_ARG), StreamTypeNames.RAW_EVENTS),
                StartOnboardingTool.streamIds(call, STREAM_IDS_ARG),
                orDefault(maxStreams, FeedSampling.SURVEY_STREAMS),
                StartOnboardingTool.streamIds(call, SKIP_STREAM_IDS_ARG),
                stringListArg(call, KNOWN_KINDS_ARG),
                maxChars,
                bounded(call, MAX_PARTS_ARG, 1, MAX_PARTS),
                maxRecords,
                orDefault(bounded(call, EXAMPLES_ARG, 1, 10), DEFAULT_EXAMPLES),
                stringArg(call, BUILD_ARG),
                stringArg(call, READ_DEEPER_ARG),
                stringArg(call, KIND_FIELD_ARG),
                stringArg(call, ACCEPT_ARG),
                // Named as the tools name a record's fields: white space normalised (FieldNames).
                FieldNames.normalise(stringArg(call, SOURCE_TYPE_FIELD_ARG)),
                "true".equalsIgnoreCase(NullSafe.string(stringArg(call, AGGREGATED_ARG)).strip()),
                "true".equalsIgnoreCase(NullSafe.string(stringArg(call, WHOLE_FEED_ARG)).strip()),
                NullSafe.isBlankString(stringArg(call, FIND_ARG))
                        ? null
                        : stringArg(call, FIND_ARG).strip(),
                maxStreams != null,
                stringArg(call, SurveyWindow.TIME_FROM_ARG),
                stringArg(call, SurveyWindow.TIME_TO_ARG),
                bounded(call, SurveyWindow.LATEST_HOURS_ARG, 1, SurveyWindow.MOST_HOURS),
                asked);
    }

    private AiSamplingConfig sampling() {
        return NullSafe.getOrElseGet(aiConfigProvider.get(), AiConfig::getSampling, AiSamplingConfig::new);
    }

    // The streams named, by id.
    private List<Meta> metas(final List<Long> streamIds) {
        final List<Meta> metas = new ArrayList<>();
        for (final long streamId : streamIds) {
            try {
                metas.add(streamReader.meta(streamId));
            } catch (final StreamReadException e) {
                throw new ToolRefusal(e.getMessage());
            }
        }
        return metas;
    }

    // The feed named, as Stroom spells it (the user picks the feed they meant in a form), or the first stream's.
    private String feed(final ToolCall call,
                        final ToolCallContext context,
                        final Request request,
                        final List<Meta> chosen) {
        if (request.feed() == null) {
            if (chosen.isEmpty()) {
                throw new ToolRefusal("Give feed, or stream_ids");
            }
            return chosen.getFirst().getFeedName();
        }
        return feedNames.resolve(request.feed(), ToolName.SURVEY_FEED.id(), call.id(), context);
    }

    // A survey call reading fewer than SURVEY_STREAMS streams is the user's to ask for, confirmed in a form (otherwise
    // an agent may survey a live feed 3 streams at a time, leaving the user to ask for a larger sample). The answer
    // holds for that feed and count, so later calls go on unasked: kept in the build's survey record (in node memory
    // alone it is lost on a restart and after four hours), and in this node's memory for a survey with no build.
    // Returns the count agreed, or null when there was nothing to agree.
    private Integer confirmFewerStreams(final ToolCall call,
                                        final ToolCallContext context,
                                        final String feed,
                                        final Request request,
                                        final List<Meta> chosen) {
        if (request.build() != null && samples != null) {
            // A build's survey reads its sample: a number of streams is the sample's, not a call's.
            return null;
        }
        if (chosen.isEmpty() && request.maxStreams() < FeedSampling.SURVEY_STREAMS
            && holdsMore(feed, request.streamType(), request.maxStreams())) {
            return askFewerStreams(call, context, feed, request.build(), request.maxStreams());
        } else if (!chosen.isEmpty() && chosen.size() < FeedSampling.SURVEY_STREAMS && !inABuild(feed)
                   && holdsMore(feed, request.streamType(), chosen.size())) {
            // A few of an existing feed's streams, by id: as few as a smaller max_streams, so the user's to confirm too
            // (e.g. an existing feed onboarded from 5 streams). A sample uploaded to a build's feed is read as it is.
            return askFewerStreams(call, context, feed, request.build(), chosen.size());
        }
        return null;
    }

    private Integer askFewerStreams(final ToolCall call,
                                    final ToolCallContext context,
                                    final String feed,
                                    final String build,
                                    final int count) {
        if (agreedInRecord(build, feed, count) || fewerStreams.agreed(feed, count)) {
            return count;
        }
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("feed", feed);
        details.put("streams a call", count);
        details.put("default", FeedSampling.SURVEY_STREAMS);
        details.put("fewer streams", "rarer kinds of event are less likely to be found in a call; the survey still "
                                     + "goes on until it is covered");
        consent.require(call, context.formTitled("Survey size"), Consent.Request.confirmation(ToolName.SURVEY_FEED.id(),
                "Survey feed '" + feed + "' only " + count + " stream(s) a call (the default is "
                + FeedSampling.SURVEY_STREAMS + ")", details));
        fewerStreams.agree(feed, count);
        return count;
    }

    // Whether the build's survey record says the user agreed to survey the feed this many streams a call.
    private boolean agreedInRecord(final String build, final String feed, final int count) {
        if (build == null) {
            return false;
        }
        try {
            return surveyDocuments.load(build, feed)
                    .map(record -> SurveyDoc.readState(record.text()))
                    .map(state -> state.get(SurveyDoc.FEWER_STREAMS) instanceof final Number agreed
                                  && agreed.intValue() == count)
                    .orElse(false);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No survey record read for {}: {}", feed, e.getMessage()));
            return false;
        }
    }

    // Whether the feed holds more streams of the type than a call would read: if not, reading fewer than the default is
    // no choice (e.g. a feed of one stream: the user isn't asked to agree to survey only that one). True when it can't
    // be told.
    private boolean holdsMore(final String feed, final String streamType, final int count) {
        try {
            // Deleted streams left out, as the survey reads none (otherwise a feed of 2 streams surveyed 2 a call asks
            // the user to agree to fewer, its 4 deleted streams counted); and those still being written.
            final ExpressionOperator terms = ExpressionOperator.builder().op(Op.AND)
                    .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, streamType)
                    .addOperator(FeedSampling.available())
                    .build();
            return find(terms, count + 1, true).size() > count;
        } catch (final RuntimeException e) {
            return true;
        }
    }

    // Whether a feed is one a build made (its uploaded samples, a test feed); not for an existing feed. True when
    // it can't be told.
    private boolean inABuild(final String feed) {
        try {
            return feedNames.feedsNamed(feed).stream().anyMatch(ref -> guard.buildOf(ref).isPresent());
        } catch (final RuntimeException e) {
            return true;
        }
    }

    private Map<String, Object> survey(final ToolCall call,
                                       final ToolCallContext context,
                                       final Request request,
                                       final String feed,
                                       final List<Meta> chosen,
                                       final Integer fewer,
                                       final long startedMs) {
        final String build = request.build();
        final SurveyRecord record = build == null
                ? null
                : surveyDocuments.load(build, feed).orElse(null);
        // Only the build's own survey doc is carried on from: a survey doc left beside the feed by an earlier promotion
        // (before survey docs stayed in their build) is ignored, and the survey starts afresh. A pipeline described in
        // place (or copied) whose translation a pre-processor feeds: its records are read where the translation reads
        // them, and a survey of the raw records before that no longer counts: surveyed again from the start.
        final boolean atInput = translationInputs != null && translationInputs.get().forBuild(build).isPresent();
        final Map<String, Object> stored = record == null
                ? null
                : SurveyDoc.readState(record.text());
        final Map<String, Object> read = atInput && stored != null
                                         && !SurveyDoc.AT_TRANSLATION_INPUT.equals(stored.get(SurveyDoc.READ_AT))
                ? null
                : stored;
        // Streams deleted since they were surveyed: their shapes are found again where the data is now.
        final Set<Long> gone = read == null
                ? Set.of()
                : GoneStreams.of(streamReader, SurveyDoc.streams(read));
        final Map<String, Object> surveyed = read == null
                ? null
                : SurveyDoc.withoutStreams(read, gone);
        // The kind field the user gives now, and the one the survey kept: another one starts the survey afresh, as
        // every kind of event it found was told apart by the other.
        final List<String> givenKinds = KindFields.parse(request.kindField());
        final Map<String, Object> keptKinds = surveyed == null
                ? Map.of()
                : JsonValues.mapOrEmpty(surveyed.get(SurveyDoc.KIND_FIELDS));
        final boolean kindsChanged = givenKinds != null && !keptKinds.isEmpty()
                                     && !givenKinds.equals(JsonValues.strings(keptKinds.get("fields")));
        // The source type field given differs from the one the survey kept: the build's sample is surveyed again under
        // it from the start, as for another kind field, even where every stream of it was read (otherwise a field
        // switched from event.logger_name to event.appender_ref is ignored, the sample all read, and the old field's
        // scope and group stand).
        final Map<String, Object> sourcesBefore = surveyed == null
                ? Map.of()
                : JsonValues.mapOrEmpty(surveyed.get(SourceTypeProfiles.STATE_KEY));
        final boolean fieldChanged = sourceTypeFieldChanged(request.sourceTypeField(), sourcesBefore);
        final Map<String, Object> state = kindsChanged || fieldChanged
                ? null
                : surveyed;
        final Map<String, Object> keptSources = withRegistryScope(build, feed, surveyed == null
                ? Map.of()
                : JsonValues.mapOrEmpty(surveyed.get(SourceTypeProfiles.STATE_KEY)));
        final Set<String> dropped = read == null || state == null
                ? Set.of()
                : droppedShapes(read, state);
        if (request.find() != null) {
            if (givenKinds != null || request.sourceTypeField() != null) {
                throw new ToolRefusal(FIND_ARG + " reads with the build's survey's own kind field and source type "
                                      + "field: call " + ToolName.SURVEY_FEED.id() + " without " + KIND_FIELD_ARG
                                      + " and "
                                      + SOURCE_TYPE_FIELD_ARG + ".");
            }
            return findSourceType(context, request, feed, chosen, new Surveyed(record, surveyed, keptSources,
                    keptKinds, gone, dropped));
        }
        if (request.acceptAsIs() != null) {
            if (build == null || !nothingRead(state)) {
                return acceptAsIs(call, context, request, feed, record, state, fewer);
            }
            // Nothing read yet (none surveyed, or only the source type census): no survey to go ahead with, so the
            // survey reads on, as the agent meant to (otherwise the user is asked to go ahead with nothing).
            final Map<String, Object> surveyedNow = new LinkedHashMap<>(survey(call, context,
                    request.withoutAcceptAsIs(), feed, chosen, fewer, startedMs));
            surveyedNow.put(ACCEPT_SET_ASIDE_KEY, "accept_as_is was set aside: nothing of the survey had been read "
                                                  + "yet, so there was nothing to go ahead with. The survey read on "
                                                  + "instead; pass accept_as_is only once the user says they want "
                                                  + "to stop it where it is.");
            return surveyedNow;
        }
        final Set<Long> skip = new TreeSet<>(request.skipStreamIds());
        final Set<String> known = new LinkedHashSet<>(request.knownSignatures());
        known.removeAll(dropped);
        // A build's scope over an aggregated feed's source types: only its records make shapes. A stream read before
        // for other source types (a narrower scope, or another build's) is read again for those it wasn't read for.
        final Map<String, Object> keptScope = JsonValues.mapOrEmpty(keptSources.get(SourceTypeProfiles.SCOPE));
        final SourceTypeScope scope = build == null || keptScope.isEmpty()
                ? null
                : SourceTypeScope.of(keptSources, build, JsonValues.listOrEmpty(keptScope.get(SourceTypeScope.ROWS))
                        .isEmpty()
                        ? registryRows(build, feed)
                        : List.of()).orElse(null);
        final SourceTypeScope reader = scope != null
                ? scope
                : readerOf(keptSources, build, feed);
        final Map<Long, List<String>> readAgain = new LinkedHashMap<>();
        if (state != null) {
            JsonValues.listOrEmpty(state.get("streams_read")).forEach(id -> {
                final long stream = ((Number) id).longValue();
                final List<String> signed = SurveyDoc.readFor(state, stream);
                if (reader == null || reader.covers(signed)) {
                    skip.add(stream);
                } else {
                    readAgain.put(stream, signed);
                }
            });
            JsonValues.mapOrEmpty(state.get("shapes")).keySet().forEach(signature -> known.add(String.valueOf(
                    signature)));
        }
        final CallProgress progress = CallProgress.of(context);
        // A stream Stroom couldn't read is tried again once its status has changed (written since, say).
        final Map<Long, String> unreadableBefore = unreadableIn(state);
        final Set<Long> again = statusChanged(unreadableBefore);
        skip.removeAll(again);
        unreadableBefore.keySet().removeAll(again);
        // The build's sample (every build has one): its streams only are read.
        final CallSample sampled = sample(call, context, feed, request, progress);
        final SurveySamples.Kept sampleKept = sampled == null
                ? null
                : sampled.kept();
        if (sampleKept != null) {
            // A stream of the sample a call's time cut short is read again, while calls make progress on it.
            skip.removeAll(cutShortIn(state));
        }
        if (sampleKept != null && !chosen.isEmpty() && !madeBy(build, feed)) {
            // A feed the build made holds only the samples uploaded to it: every one of its streams is the build's.
            refuseOutside(sampleKept, chosen, feed, build);
        }
        final WindowRead windowRead = sampleKept != null && chosen.isEmpty()
                ? pinnedRead(feed, request, skip, unreadableBefore.keySet(), sampled, progress)
                : windowRead(call, context, feed, request, skip, unreadableBefore.keySet(), progress);
        final List<Meta> streams;
        final Map<String, String> span;
        final int beingWritten;
        if (windowRead != null) {
            streams = windowRead.batch();
            span = windowRead.span();
            beingWritten = windowRead.beingWritten();
        } else if (!chosen.isEmpty()) {
            // Streams named are read, even ones the build's survey record read before (in part, say): only the
            // ones the call says to skip are not.
            streams = chosen.stream().filter(meta -> !request.skipStreamIds().contains(meta.getId())).toList();
            span = span(chosen);
            beingWritten = 0;
        } else {
            final ExpressionOperator terms = ExpressionOperator.builder().op(Op.AND)
                    .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, request.streamType())
                    .build();
            final FeedSampling.Spread spread = request.maxStreams() > MOST_SPREAD_BY_SLICES
                    ? spreadListed(terms, request.maxStreams(), skip, progress)
                    : FeedSampling.pickSpread(this::find, terms, request.maxStreams(), skip, finding(progress));
            streams = spread.picked();
            span = spread.span();
            beingWritten = spread.beingWritten();
        }
        // Fewer streams left than a call reads: the feed's last ones, so each is read whole where it can be, as a
        // sample's are. Otherwise a 750 KB sample read only to its 108th record of 1,000 hides most of its kinds of
        // event, and a one-stream feed read to its 334th record of 1,000 is called covered. A window's streams are read
        // whole, as a feed's last ones are: every one of them is the survey's.
        final boolean exhausted = windowRead != null
                ? windowRead.last()
                : chosen.isEmpty() && streams.size() < request.maxStreams();
        final Limits limits = limits(request, !chosen.isEmpty() || exhausted || windowRead != null);
        final SurveyRecords kept = new SurveyRecords(build, record, state, request.examples(), fewer);
        if (windowRead != null && streams.isEmpty()) {
            buildRecords.get().forgetWindowGoAhead(build, feed);
            final Map<String, Object> result = windowAllRead(feed, windowRead);
            noteBeingWritten(result, beingWritten);
            noteSampleRead(result, windowRead, state, false);
            return keep(context, kept, result, Map.of());
        }
        if (streams.isEmpty() && !skip.isEmpty()) {
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("feed", feed);
            result.put("streams_read", List.of());
            result.put("records_read", 0);
            result.put("saturated", true);
            result.put("kinds", List.of());
            result.put("new_kinds", 0);
            result.put("locations", List.of());
            result.put("time_range", span);
            final List<Long> inPart = unsettled(state);
            if (state != null && state.get(SurveyDoc.ACCEPTED) != null) {
                // The user went ahead with the survey as it is: it stays covered as far as they chose.
                result.put("coverage", "covered as far as the user chose: they went ahead with the survey as it is");
                result.put("hint", "The user went ahead with the survey as it is: go on with the plan (build_status).");
            } else if (inPart.isEmpty()) {
                result.put("hint", "Every stream in the feed has been read: the survey is complete.");
            } else {
                // Otherwise a stream read to its 10,000th record of many more, then a call with no streams left to
                // pick, says the survey is complete, and kinds only further in are found at processing.
                result.put("saturated", false);
                result.put("coverage", "NOT COVERED: stream(s) " + inPart + " read only in part");
                result.put("hint", "Every stream in the feed has been read, but " + inPart + " only in part: call "
                                   + ToolName.SURVEY_FEED.id() + " with stream_ids " + inPart
                                   + " to read them further (the user is "
                                   + "asked how far).");
            }
            noteGone(result, gone, dropped);
            noteBeingWritten(result, beingWritten);
            return keep(context, kept, result, Map.of());
        }
        if (streams.isEmpty()) {
            throw new ToolRefusal("No " + request.streamType() + " streams in feed '" + feed + "'" + (beingWritten > 0
                    ? " written yet: " + beingWritten + " still being written; survey it once they are written"
                    : ""));
        }
        final Shapes shapes = new Shapes(new ArrayList<>(known), request.examples());
        // A build's survey knows its kinds' fields, so a field new to a kind is something new, as a new kind is.
        if (build != null) {
            shapes.seed(state);
        }
        shapes.keepListing(LISTING_EACH, LISTING_MORE, LISTING_MOST);
        // Fields an earlier call found no kind fields (each record's own values): records aren't signed by them.
        shapes.notKinds(state == null
                ? null
                : JsonValues.strings(state.get(SurveyDoc.NOT_KINDS)));
        // The heads of the first streams picked (spread over the feed's life), read to choose the source type and
        // kind fields, each read once: the survey reads on from them.
        final Map<Long, RawHead> peeked = new LinkedHashMap<>();
        // A pipeline described in place whose translation a pre-processor feeds: each stream read where the
        // translation reads it, its records stepped there, as the head the survey reads.
        peeked.putAll(translationInputHeads(context, build, streams));
        // In the build's sample, the candidates' streams are as many as a share of its reading budget holds: an
        // indication, the census reading the field of the whole sample after.
        final Integer bySize = windowRead != null && windowRead.pinned()
                ? SurveySamples.candidateStreams(candidateBytes(streams, limits), sampling().getSurveyBudgetMb(),
                streams.size())
                : null;
        final CandidateRead candidateRead = candidateRead(request, streams, spreadOver(chosen, windowRead),
                chosen.isEmpty() && !exhausted, windowRead != null, bySize);
        final Heads heads = new Heads(reading -> peekRecords(reading, limits, peeked), candidateRead, streams);
        // An aggregated feed's source type field first: the kinds of event are told apart within its source types.
        final PartAttributes attributes = new PartAttributes(streamReader);
        final SourceDecision sources = withWholeFeed(decideSources(call, context, request, feed, keptSources, heads,
                new Asked(streams.stream().map(Meta::getId).toList(), limits.maxParts(), attributes), startedMs),
                request.wholeFeed());
        if (sources.early() != null) {
            return sources.early();
        }
        if (sources.changed() && state != null) {
            // Another field (or none): the source types counted by the old one go.
            state.remove(SourceTypeProfiles.STATE_KEY);
        }
        // An aggregated feed in a build with a sample, its group not chosen yet: the source type census reads the whole
        // sample for the field's values first, and the full survey then reads it for the chosen group only. The user
        // chose to translate the feed whole, no group: once the census is done, the survey reads every record of the
        // sample, no scope, in the same call.
        final boolean wholeFeed = sources.field() != null && (request.wholeFeed() || !sources.changed()
                                                                                    && keptSources.get(
                SourceTypeProfiles.WHOLE_FEED) != null);
        Map<String, Object> censusCarried = null;
        if (build != null && sampleKept != null && sources.field() != null
            && !(scope != null && scope.field().equals(sources.field()) && !sources.changed())) {
            // The sample's streams as found for this call, not found again (the call's time may be up by now).
            final List<Meta> sampleNow = windowRead != null && windowRead.kept() != null
                    ? windowRead.live()
                    : SurveySamples.streamsOf(this::find, feed, sampleKept);
            final Map<String, Object> censusKinds = givenKinds == null && !"user".equals(keptKinds.get("by"))
                    ? SurveyDoc.kindsWithinSourceTypes(sources.field())
                    : null;
            final Census census = new Census(feed, sampleKept, sampleNow, sources, attributes, state, peeked, kept,
                    limits, censusKinds, heads);
            final Map<String, Object> next = readCensus(context, progress, census);
            if (!wholeFeed || !SourceTypeCensus.complete(next)) {
                final Map<String, Object> reply = new LinkedHashMap<>(censusReply(context, census, next,
                        profileBeforeGroup(census, next)));
                if (fieldChanged) {
                    reply.put(FIELD_CHANGED_KEY, fieldChangedSaid(sourcesBefore, sources.field()));
                }
                return reply;
            }
            censusCarried = next;
        }
        final Map<String, Object> kinds;
        if (givenKinds != null) {
            kinds = kindsKept(asTheRecordsSpellThem(givenKinds, kindChoice(heads, sources.field())), "user");
        } else if (sources.field() != null && !"user".equals(keptKinds.get("by"))) {
            // An aggregated feed: no kind field is chosen over every source type's records together, nor asked for
            // (otherwise, e.g. with 65 source types, only the times they share are put to the user). The event types
            // are told apart within each source type, by catalogue_event_types over the build's scope.
            kinds = SurveyDoc.kindsWithinSourceTypes(sources.field());
        } else if (!keptKinds.isEmpty() && !SurveyDoc.withinSourceTypes(keptKinds)) {
            kinds = keptKinds;
        } else {
            // Not once the call is stopped: nothing more is read.
            final Optional<KindFields.Choice> choice = Thread.currentThread().isInterrupted()
                    ? Optional.empty()
                    : kindChoice(heads, sources.field());
            if (choice.isEmpty()) {
                kinds = null;
            } else if (choice.get().certain() && choice.get().fields().isEmpty()) {
                // No field to tell kinds apart in this head: chosen again from a later call's, not fixed by one.
                kinds = null;
            } else {
                // A hint for the survey's own coverage, never asked of the user: the event types are told apart by
                // catalogue_event_types, by conditions on any of the records' fields (stroom-ai/DESIGN.md, Event
                // type catalogue).
                kinds = kindsKept(choice.get().fields(), "tool");
            }
        }
        if (kinds != null && !SurveyDoc.withinSourceTypes(kinds)) {
            shapes.useKindFields(JsonValues.strings(kinds.get("fields")));
        }
        final SourceTypeProfiles profiles = sources.field() == null
                ? null
                : new SourceTypeProfiles(sources.field());
        if (profiles != null) {
            shapes.observe(profiles.observer());
            keepSourceValues(shapes, sources.field(), attributes);
        }
        // The scope chosen for another field, or before the field changed, isn't this survey's.
        final boolean scoped = scope != null && scope.field().equals(sources.field()) && !sources.changed();
        final StreamScopes scopes = new StreamScopes(shapes, scoped
                ? scope
                : null, reader != null && reader.field().equals(sources.field()) && !sources.changed()
                ? reader
                : null, readAgain, profiles);
        // Parts the user had read deeper that a call's time cut short: read on from where they stopped, not read again
        // from their start (which would count their records twice). Not in a build's sample: it is read to the sample's
        // depth, and no deeper.
        final Map<String, SurveyDepth.Part> earlier = sampleKept != null
                ? Map.of()
                : depthOf(state);
        final List<SurveyDepth.Part> pending = earlier.values().stream()
                .filter(part -> !part.settled() && part.target() > part.readTo())
                .filter(part -> streams.stream().anyMatch(meta -> meta.getId() == part.stream()))
                .toList();
        final Set<Long> continuing = new TreeSet<>();
        pending.forEach(part -> continuing.add(part.stream()));
        final long readFrom = System.currentTimeMillis();
        final Reading reading = read(context, progress, feed, streams.stream()
                .filter(meta -> !continuing.contains(meta.getId()))
                .toList(), shapes, limits, peeked, profiles, scopes, new SurveyFormats(seededFormat(state,
                scopes.scope, keptSources)), done -> false, true);
        if (samples != null) {
            // How fast this node reads, for the time a sample form estimates.
            samples.paced(reading.bytesRead, System.currentTimeMillis() - readFrom);
        }
        if (reading.firstChunk() == null && pending.isEmpty()) {
            // A window's call whose time ran out after trying only streams Stroom couldn't read says them, so the next
            // reads on (a window's calls are bounded by their time, not 100 streams).
            if (reading.stopped() && (windowRead == null || reading.streamsRead().isEmpty())) {
                throw new ToolTimeoutException();
            }
            final String why = whyNothingReadable(reading);
            if (windowRead != null && (windowRead.left() > reading.streamsRead().size() || readBefore(state))) {
                // Not the survey's end: the window has more to read, or the survey read others before. The streams
                // tried are said unreadable and not read again (left to read again, they would end every later call in
                // "Nothing readable").
                final Map<String, Object> result = windowUnreadable(feed, windowRead, reading);
                final List<Long> unreadableNow = unreadable(reading.perStream);
                noteWindow(result, windowRead, reading.streamsRead().size(), unreadableNow);
                noteUnreadable(result, unreadableNow, streams);
                forgetWindowOnceRead(build, feed, windowRead, reading);
                noteSampleRead(result, windowRead, state, reading.stopped());
                return keep(context, kept, result, Map.of());
            }
            // Kept in the build's record (not this node's memory: a restart, or another node, still sees it), so
            // catalogue_event_types can go on without the survey, saying why it had none.
            buildRecords.get().rememberUnreadableSurvey(request.build(), feed, why);
            throw new ToolRefusal("Nothing readable in the sampled streams of '" + feed + "': " + why);
        }
        // Read now: an earlier survey's note that nothing was readable no longer holds.
        buildRecords.get().forgetUnreadableSurvey(request.build(), feed);
        // A build's sample is read to the sample's depth: no question to read deeper, nor to stop there.
        final List<SurveyDepth.Part> depth = limits.whole() && sampleKept == null
                ? deepen(call, context, request, feed, reading, shapes, pending, earlier)
                : List.of();
        final Map<String, Object> result = result(new Outcome(feed, span, chosen, exhausted, !known.isEmpty(),
                state, streams.size(), request.maxStreams(), limits, request.build() != null,
                request.build() != null && request.find() == null), reading, shapes,
                context, scopes.scope != null
                ? scopes.scope
                : scopes.reader);
        noteDepth(result, reading, depth);
        noteScope(result, scopes, reading, depth, keptSources, profiles);
        if (sampleKept != null) {
            noteCutShort(result, reading, state);
        }
        if (sampleKept == null) {
            settleInPart(call, context, request, result, reading, depth, state, !chosen.isEmpty() || exhausted
                                                                                 || windowRead != null);
        }
        noteGone(result, gone, dropped);
        if (sampleKept == null) {
            noteGoAhead(result, state);
        }
        final List<Long> unreadableNow = unreadable(reading.perStream);
        if (windowRead != null) {
            // The coverage as noteScope said it, its scope kept with the sample's coverage.
            final Object scopeCoverage = result.get("coverage");
            noteWindow(result, windowRead, reading.streamsRead().size(), unreadableNow);
            forgetWindowOnceRead(build, feed, windowRead, reading);
            if (scopeCoverage != null && windowRead.kept() != null) {
                result.put("coverage", scopeCoverage);
            }
            noteSampleRead(result, windowRead, state, reading.stopped());
        } else if (sampleKept != null) {
            // Streams of the sample named by id: what the sample came to, as for a call reading on through it.
            noteSampleRead(result, sampleKept, SurveySamples.streamsOf(this::find, feed, sampleKept), null, state,
                    reading.stopped());
        }
        noteUnreadable(result, unreadableNow, streams);
        noteBeingWritten(result, beingWritten);
        // When the streams read were made, and which are quiet: not for a build's own samples, made when uploaded.
        // A stream Stroom couldn't read isn't one: it has no records to be quiet in.
        if (chosen.isEmpty() || !inABuild(feed)) {
            StreamCoverage.of(reading.perStream.stream()
                            .filter(entry -> !unreadableNow.contains(idOf(entry.get("stream"))))
                            .toList())
                    .ifPresent(coverage -> result.put(StreamCoverage.KEY, coverage));
        }
        if (atInput) {
            result.put(SurveyDoc.READ_AT, SurveyDoc.AT_TRANSLATION_INPUT);
        }
        if (SourceTypeReading.hasEscapedStep(request.sourceTypeField())) {
            result.put(ESCAPED_STEP_KEY, ESCAPED_STEP_NOTE);
        }
        if (kinds != null) {
            result.put(SurveyDoc.KIND_FIELDS, kinds);
        }
        if (censusCarried != null) {
            result.put(SurveyDoc.CENSUS, censusCarried);
        }
        if (fieldChanged) {
            result.put(FIELD_CHANGED_KEY, fieldChangedSaid(sourcesBefore, sources.field()));
        }
        if (kindsChanged) {
            result.put("kind_field_changed", "The user's kind field differs from the one the survey kept ("
                                             + keptKinds.get("fields") + "): the survey started afresh, every "
                                             + "stream read again and the kinds of event found again.");
        }
        if (sources.decision() != null) {
            final Map<String, Object> counted = new LinkedHashMap<>(sources.decision());
            if (profiles != null) {
                counted.putAll(profiles.toState(partSizes(profiles)));
            }
            if (scoped) {
                // The build's scope, kept in the survey state with the field it reads (seeded from the build's
                // registry when record_source_types came before the survey).
                counted.put(SourceTypeProfiles.SCOPE, keptSources.get(SourceTypeProfiles.SCOPE));
            }
            result.put(SourceTypeProfiles.STATE_KEY, counted);
        } else if (build == null) {
            noteAggregated(result, feed, heads);
        }
        noteNotKinds(result, shapes);
        final Map<String, Object> keptResult = keep(context, kept, result, shapes.shapes());
        if (sources.decision() != null) {
            // Kept with the survey now: the answer held in the build's record until then is dropped.
            buildRecords.get().forgetSourceTypeAnswer(build, feed);
        }
        return withSourcesSaid(keptResult, build, feed);
    }

    // The source type census (SourceTypeCensus): the sample's streams it hasn't done with read field-only, on the
    // survey's workers and to the survey's depth, as far as the call's time allows; each stream's values counted
    // into the census, which is returned. Nothing else of the survey changes: no shapes or kinds.
    private Map<String, Object> readCensus(final ToolCallContext context,
                                           final CallProgress progress,
                                           final Census census) {
        final String field = census.sources().field();
        final Map<String, Object> before = SourceTypeCensus.of(census.state(), field);
        final List<Meta> live = census.streams().stream()
                .filter(FeedSampling::isAvailable)
                .toList();
        final Set<Long> done = SourceTypeCensus.done(before);
        final List<Meta> toRead = live.stream().filter(meta -> !done.contains(meta.getId())).toList();
        final Map<Long, SourceTypeCensus.StreamCount> counted = new LinkedHashMap<>();
        final Set<Long> unreadable = new TreeSet<>();
        if (!toRead.isEmpty()) {
            progress.say("Counting the source types of " + toRead.size() + " stream(s) of the build's sample of "
                         + census.feed() + " (by " + field + ")");
            final Reading reading = read(context, progress, census.feed(), toRead, census.limits(), census.peeked(),
                    null, StreamScopes.fieldOnly(new Shapes(List.of(), 1)), new SurveyFormats(seededFormat(
                            census.state(), null, Map.of())), any -> false, true,
                    (read, meta, fetch) -> countSourceTypes(read, meta, fetch, census, counted, unreadable));
            if (counted.isEmpty() && unreadable.isEmpty() && reading.stopped()) {
                throw new ToolTimeoutException();
            }
        }
        return SourceTypeCensus.next(before, field, counted, unreadable, live.stream().map(Meta::getId).toList());
    }

    // A census call's reply, the census kept in the survey state: how far it has read, and what to do next.
    private Map<String, Object> censusReply(final ToolCallContext context,
                                            final Census census,
                                            final Map<String, Object> next,
                                            final Map<String, Object> profiled) {
        final String field = census.sources().field();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", census.feed());
        result.put("streams_read", List.of());
        result.put("records_read", 0);
        result.put("saturated", false);
        result.put(SurveyDoc.CENSUS, next);
        if (census.sources().decision() != null || profiled != null) {
            final Map<String, Object> sources = new LinkedHashMap<>(Objects.requireNonNullElse(
                    census.sources().decision(), Map.of()));
            if (profiled != null) {
                sources.putAll(profiled);
            }
            result.put(SourceTypeProfiles.STATE_KEY, sources);
        }
        result.put(SAMPLE, census.sample().reply());
        if (census.kinds() != null) {
            // The kinds of event are told apart within the source types: a decision by the field alone, nothing read.
            result.put(SurveyDoc.KIND_FIELDS, census.kinds());
        }
        final boolean complete = SourceTypeCensus.complete(next);
        final String build = census.records().build();
        result.put("coverage", "NOT COVERED: the source type census reads the build's sample first ("
                               + SourceTypeCensus.progressSaid(next) + "), then the survey reads it for the build's "
                               + "group");
        result.put("hint", complete
                ? "The source type census has read the build's sample: call record_source_types build='" + build
                  + "' feed='" + census.feed() + "' to show the user every source type it found (rare ones "
                  + "flagged) and ask which go in this build's group; then " + ToolName.SURVEY_FEED.id()
                  + " reads the sample for that "
                  + "group."
                : "The source type census (only the field " + field + " of each record) has read "
                  + SourceTypeCensus.progressSaid(next) + ": call " + ToolName.SURVEY_FEED.id() + " build='" + build
                  + "' feed='"
                  + census.feed() + "' again to read on. record_source_types waits for it.");
        final Map<String, Object> keptResult = keep(context, census.records(), result, Map.of());
        if (census.sources().decision() != null) {
            buildRecords.get().forgetSourceTypeAnswer(build, census.feed());
        }
        // The reply says the census, not its state (each value's streams kept for record_source_types).
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("field", field);
        said.put("complete", complete);
        said.put("read", SourceTypeCensus.progressSaid(next));
        final List<Map<String, Object>> values = SourceTypeCensus.listed(next);
        said.put("values_found", values.size());
        said.put("values", values.subList(0, Math.min(CENSUS_VALUES_SAID, values.size())));
        keptResult.put(SurveyDoc.CENSUS, said);
        final Map<String, Object> out = withSourcesSaid(keptResult, build, census.feed());
        if (out.get(SourceTypeProfiles.STATE_KEY) instanceof final Map<?, ?> sourcesSaid
            && sourcesSaid.containsKey("records_read_by_value")) {
            // Each value's records as the census counted them over the sample, not this call's profiles (none).
            final Map<String, Object> bySample = new LinkedHashMap<>(JsonValues.mapOrEmpty(sourcesSaid));
            final Map<String, Long> top = new LinkedHashMap<>();
            SourceTypeCensus.valueCounts(next).entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(CENSUS_VALUES_SAID)
                    .forEach(entry -> top.put(entry.getKey(), entry.getValue()));
            bySample.put("records_read_by_value", top);
            final Map<String, String> envelopes = SourceTypeCensus.envelopeByValue(next);
            if (new HashSet<>(envelopes.values()).size() > 1) {
                // Source types in envelopes of more than one format: each one's, as one pipeline parses one.
                final Map<String, String> byValue = new LinkedHashMap<>();
                top.keySet().stream().filter(envelopes::containsKey).forEach(value -> byValue.put(value,
                        envelopes.get(value)));
                bySample.put("formats_by_value", byValue);
            }
            out.put(SourceTypeProfiles.STATE_KEY, bySample);
        }
        return out;
    }

    // The source types profiled before the user chooses the build's group, with the survey's own profiling: the records
    // of the first form's candidate streams, read already; and, once the census is complete, a few records of each
    // value they didn't hold, read where the census located them (each part read once), the rarest first, up to
    // ai.sampling.censusProfiledValues values. Marked as made before the group: the group's own survey replaces them.
    // Null when nothing was profiled.
    private Map<String, Object> profileBeforeGroup(final Census census, final Map<String, Object> next) {
        final SourceTypeProfiles profiles = new SourceTypeProfiles(census.sources().field());
        final Set<String> seen = new LinkedHashSet<>(SourceTypeProfiles.valueCounts(JsonValues.mapOrEmpty(
                census.state() == null
                        ? null
                        : census.state().get(SourceTypeProfiles.STATE_KEY))).keySet());
        boolean any = false;
        if (census.heads() != null && census.heads().peekedAlready()) {
            for (final SourceValueCounts.Head head : census.heads().streamHeads) {
                if (head.chunk() == null) {
                    continue;
                }
                final long stream = head.stream().getId();
                profiles.streamCreated(stream, head.stream().getCreateMs());
                any |= profileRecords(profiles, head.chunk(), census, new At(stream, 0, index -> index), seen, null);
            }
        }
        if (SourceTypeCensus.complete(next) && next.get(SourceTypeCensus.LOCATED_PROFILED) == null) {
            any |= profileLocated(profiles, census, next, seen);
        }
        if (!any) {
            return null;
        }
        final Map<String, Object> out = profiles.toState(partSizes(profiles));
        out.put(SourceTypeProfiles.BEFORE_GROUP, true);
        return out;
    }

    // The values of the census no profile holds yet, profiled from the records it located for them (the rarest
    // first, up to the most profiled); the census says how many weren't. True if any record was profiled.
    private boolean profileLocated(final SourceTypeProfiles profiles,
                                   final Census census,
                                   final Map<String, Object> next,
                                   final Set<String> seen) {
        final List<String> todo = SourceTypeCensus.valueCounts(next).entrySet().stream()
                .filter(entry -> !seen.contains(entry.getKey()))
                .sorted(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .toList();
        final int most = Math.max(0, sampling().getCensusProfiledValues());
        final Set<String> taken = new LinkedHashSet<>(todo.subList(0, Math.min(most, todo.size())));
        next.put(SourceTypeCensus.LOCATED_PROFILED, true);
        next.put(SourceTypeCensus.NOT_PROFILED, todo.size() - taken.size());
        if (taken.isEmpty() || sampleStreamTexts == null) {
            return false;
        }
        // Each part read once, for every record located in it.
        final Map<Long, Map<Integer, Set<Long>>> where = new TreeMap<>();
        JsonValues.mapOrEmpty(next.get(SourceTypeCensus.VALUES)).forEach((value, said) -> {
            if (taken.contains(value)) {
                JsonValues.maps(JsonValues.mapOrEmpty(said).get(SourceTypeCensus.LOCATIONS)).forEach(at -> where
                        .computeIfAbsent(((Number) at.get("stream")).longValue(), k -> new TreeMap<>())
                        .computeIfAbsent(((Number) at.get("part")).intValue(), k -> new TreeSet<>())
                        .add(((Number) at.get("record")).longValue()));
            }
        });
        final SampleStreamTexts.Texts texts;
        try {
            texts = sampleStreamTexts.get().readRecords(where);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Located records of feed {} not read: {}", census.feed(),
                    e.getMessage()));
            return false;
        }
        boolean any = false;
        for (final Map.Entry<String, String> text : texts.texts().entrySet()) {
            final Matcher named = TEXT_NAME.matcher(text.getKey());
            if (!named.matches()) {
                continue;
            }
            final long stream = Long.parseLong(named.group(1));
            final int part = named.group(2) == null
                    ? 0
                    : Integer.parseInt(named.group(2));
            final List<Long> indexes = new ArrayList<>(where.getOrDefault(stream, Map.of()).getOrDefault(part,
                    Set.of()));
            final RecordSplitter.Chunk chunk;
            try {
                chunk = RecordSplitter.split(text.getValue(), Math.max(1, indexes.size()) * SPLIT_MORE, false);
            } catch (final RuntimeException e) {
                continue;
            }
            any |= profileRecords(profiles, chunk, census, new At(stream, part, index -> index < indexes.size()
                    ? indexes.get((int) index)
                    : -1), null, taken);
        }
        return any;
    }

    // A chunk's records counted into the profiles, each with its part's meta laid over it: those of the values to
    // profile only (or every one, where null); each value counted noted in `seen` (where given). True if any was.
    private static boolean profileRecords(final SourceTypeProfiles profiles,
                                          final RecordSplitter.Chunk chunk,
                                          final Census census,
                                          final At at,
                                          final Set<String> seen,
                                          final Set<String> only) {
        final String field = census.sources().field();
        final Map<String, Object> partFields = SourceTypeMeta.isMeta(field)
                ? census.attributes().fields(field, at.stream(), at.part())
                : Map.of();
        boolean any = false;
        for (int index = 0; index < chunk.records().size(); index++) {
            final Map<String, Object> parsed = SourceTypeMeta.withPart(chunk.parsedAt(index), partFields);
            final String value = Objects.requireNonNullElse(SourceTypeFields.valueOf(parsed, field),
                    SourceTypeCensus.NO_VALUE);
            if (only != null && !only.contains(value)) {
                continue;
            }
            profiles.add(profiles.observe(parsed, chunk.records().get(index)), chunk.format(), at.stream(),
                    at.part(), at.record().applyAsLong(index));
            if (seen != null) {
                seen.add(value);
            }
            any = true;
        }
        return any;
    }

    // One stream read for the census: each part's records (its head as the survey splits it, and windows further in
    // where the survey reads them) counted by the field's value, and the envelope format of the part.
    private void countSourceTypes(final Reading reading,
                                  final Meta meta,
                                  final StreamFetch fetch,
                                  final Census census,
                                  final Map<Long, SourceTypeCensus.StreamCount> counted,
                                  final Set<Long> unreadable) {
        reading.peeked.remove(meta.getId());
        final String field = census.sources().field();
        final Map<String, Long> values = new LinkedHashMap<>();
        final Map<String, Map<String, Long>> envelopes = new LinkedHashMap<>();
        final Map<String, List<List<Long>>> located = new LinkedHashMap<>();
        int parts = 0;
        long records = 0;
        int windows = 0;
        boolean cut = fetch.timedOut();
        for (final PartFetch fetched : fetch.fetched()) {
            if (fetched.unreadable() != null) {
                reading.perStream.add(entry("stream", meta.getId(), "part", fetched.part(), "error",
                        fetched.unreadable()));
                if (parts == 0) {
                    unreadable.add(meta.getId());
                    return;
                }
                break;
            }
            final RecordSplitter.Chunk chunk = fetched.chunk();
            if (chunk == null) {
                continue;
            }
            parts++;
            if (reading.firstChunk == null && !chunk.records().isEmpty()) {
                reading.firstChunk = chunk;
            }
            final Map<String, Object> partFields = SourceTypeMeta.isMeta(field)
                    ? census.attributes().fields(field, meta.getId(), fetched.part())
                    : Map.of();
            final List<Long> leftOut = fetched.leftOut();
            records += countValues(chunk, field, partFields, new Counts(values, envelopes, located), index -> List.of(
                    meta.getId(), (long) fetched.part(), inPart(index, leftOut)));
            if (fetched.truncated() && windowable(chunk)) {
                if (timeIsUp()) {
                    cut = true;
                    continue;
                }
                final List<StreamReader.Window> more;
                try {
                    more = streamReader.readWindows(meta.getId(), fetched.part(), fetched.headBytes(), WINDOWS,
                            WINDOW_CHARS);
                } catch (final StreamReadException e) {
                    continue;
                }
                for (final StreamReader.Window window : more) {
                    if (timeIsUp()) {
                        cut = true;
                        break;
                    }
                    final RecordSplitter.Chunk split;
                    try {
                        split = RecordSplitter.splitAs(chunk.format(), chunk.header() == null
                                ? window.text()
                                : chunk.header() + "\n" + window.text(), census.limits().maxRecords() * SPLIT_MORE,
                                false);
                    } catch (final RuntimeException e) {
                        continue;
                    }
                    if (!split.format().equals(chunk.format()) || !Objects.equals(split.header(), chunk.header())) {
                        continue;
                    }
                    windows++;
                    final long firstRecord = window.firstLine() - (chunk.header() == null
                            ? 0
                            : 1);
                    records += countValues(split, field, partFields, new Counts(values, envelopes, located),
                            index -> List.of(meta.getId(), (long) fetched.part(), firstRecord + index));
                }
            }
        }
        if (fetch.timedOut()) {
            reading.stop();
        }
        reading.recordsRead += records;
        reading.perStream.add(entry("stream", meta.getId(), "records", records));
        counted.put(meta.getId(), new SourceTypeCensus.StreamCount(values, envelopes, parts, records, windows, cut,
                located));
    }

    @Override
    public List<Meta> newest(final String feed, final String streamType, final Long below, final int most) {
        final ExpressionOperator.Builder terms = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, streamType)
                .addOperator(FeedSampling.available());
        if (below != null) {
            terms.addIdTerm(MetaFields.ID, Condition.LESS_THAN, below);
        }
        return find(terms.build(), most, true);
    }

    @Override
    public FeedParts.Read read(final ToolCallContext context,
                               final String feed,
                               final List<Meta> streams,
                               final String sourceTypeField,
                               final FeedParts.Visitor visitor) {
        final AiSamplingConfig sampling = NullSafe.getOrElseGet(aiConfigProvider.get(), AiConfig::getSampling,
                AiSamplingConfig::new);
        // As a build's sample is read: every part (up to the most), each to the most characters of a stream's
        // sample, then windows further in where its records are a line each.
        final Limits limits = new Limits(sampling.getMaxCharsPerStream(), MAX_PARTS, FeedSampling.SAMPLE_RECORDS,
                true, sampling.getMaxEventChars());
        final PartAttributes attributes = new PartAttributes(streamReader);
        final List<Long> read = new ArrayList<>();
        final Reading reading = read(context, CallProgress.of(context), feed, streams, limits, Map.of(), null,
                StreamScopes.fieldOnly(new Shapes(List.of(), 1)), new SurveyFormats(null), any -> false, true,
                (one, meta, fetch) -> {
                    visitParts(one, meta, fetch, limits, SourceTypeMeta.isMeta(sourceTypeField)
                            ? part -> attributes.fields(sourceTypeField, meta.getId(), part)
                            : part -> Map.of(), visitor);
                    read.add(meta.getId());
                });
        return new FeedParts.Read(List.copyOf(read), reading.stopped());
    }

    // One stream read for the documented search: each part's head as the survey splits it, then its windows further
    // in where the survey reads them, given to the visitor with where each record is in its part.
    private void visitParts(final Reading reading,
                            final Meta meta,
                            final StreamFetch fetch,
                            final Limits limits,
                            final IntFunction<Map<String, Object>> partFields,
                            final FeedParts.Visitor visitor) {
        reading.peeked.remove(meta.getId());
        long records = 0;
        for (final PartFetch fetched : fetch.fetched()) {
            if (fetched.unreadable() != null) {
                reading.perStream.add(entry("stream", meta.getId(), "part", fetched.part(), "error",
                        fetched.unreadable()));
                break;
            }
            final RecordSplitter.Chunk chunk = fetched.chunk();
            if (chunk == null || chunk.records().isEmpty()) {
                continue;
            }
            final Map<String, Object> fields = partFields.apply(fetched.part());
            final List<Long> leftOut = fetched.leftOut();
            visitor.records(new FeedParts.PartRecords(meta.getId(), fetched.part(), chunk, fetched.container(),
                    fields, index -> inPart(index, leftOut)));
            records += chunk.records().size();
            if (!fetched.truncated() || !windowable(chunk) || timeIsUp()) {
                continue;
            }
            final List<StreamReader.Window> more;
            try {
                more = streamReader.readWindows(meta.getId(), fetched.part(), fetched.headBytes(), WINDOWS,
                        WINDOW_CHARS);
            } catch (final StreamReadException e) {
                continue;
            }
            for (final StreamReader.Window window : more) {
                if (timeIsUp()) {
                    break;
                }
                final RecordSplitter.Chunk split;
                try {
                    split = RecordSplitter.splitAs(chunk.format(), chunk.header() == null
                            ? window.text()
                            : chunk.header() + "\n" + window.text(), limits.maxRecords() * SPLIT_MORE, false);
                } catch (final RuntimeException e) {
                    continue;
                }
                if (!split.format().equals(chunk.format()) || !Objects.equals(split.header(), chunk.header())
                    || split.records().isEmpty()) {
                    continue;
                }
                final long firstRecord = window.firstLine() - (chunk.header() == null
                        ? 0
                        : 1);
                visitor.records(new FeedParts.PartRecords(meta.getId(), fetched.part(), split, null, fields,
                        index -> firstRecord + index));
                records += split.records().size();
            }
        }
        if (fetch.timedOut()) {
            reading.stop();
        }
        reading.recordsRead += records;
    }

    // The container a part's records are written back in, where they are held in one (a JSON array, an object
    // wrapping one, an XML document's root); null for records that stand alone.
    private static String containerOf(final String text, final RecordSplitter.Chunk chunk) {
        final String format = chunk.format();
        if (!RecordSplitter.JSON_ARRAY.equals(format) && !RecordSplitter.JSON_OBJECT.equals(format)
            && !RecordSplitter.XML.equals(format)) {
            return null;
        }
        try {
            return RecordSplitter.container(text, chunk);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // A part's records counted by the field's value (no value under SourceTypeCensus.NO_VALUE), and by the part's
    // envelope format, the first few of each value's located (stream, part, record in the part, as `at` gives it);
    // how many there were.
    private static int countValues(final RecordSplitter.Chunk chunk,
                                   final String field,
                                   final Map<String, Object> partFields,
                                   final Counts counts,
                                   final LongFunction<List<Long>> at) {
        final int size = chunk.records().size();
        for (int index = 0; index < size; index++) {
            final String value = Objects.requireNonNullElse(SourceTypeFields.valueOf(SourceTypeMeta.withPart(
                    chunk.parsedAt(index), partFields), field), SourceTypeCensus.NO_VALUE);
            counts.values().merge(value, 1L, Long::sum);
            counts.envelopes().computeIfAbsent(value, k -> new LinkedHashMap<>()).merge(chunk.format(), 1L,
                    Long::sum);
            final List<List<Long>> located = counts.located().computeIfAbsent(value, k -> new ArrayList<>());
            if (located.size() < SourceTypeCensus.LOCATIONS_KEPT) {
                located.add(at.apply(index));
            }
        }
        return size;
    }

    // The streams of a build's sample a call's time cut short and calls still make progress on (CutShort): to read
    // again.
    private static Set<Long> cutShortIn(final Map<String, Object> state) {
        final Set<Long> out = new TreeSet<>();
        if (state != null) {
            JsonValues.mapOrEmpty(state.get(SurveyDoc.CUT_SHORT)).keySet().forEach(id -> {
                try {
                    out.add(Long.parseLong(id));
                } catch (final NumberFormatException e) {
                    // Not a stream id: passed over.
                }
            });
        }
        return out;
    }

    // The streams of a build's sample the call's time cut short: each still to read while calls make progress on it,
    // else read as far as a call can (CutShort), in the result for the state.
    private static void noteCutShort(final Map<String, Object> result,
                                     final Reading reading,
                                     final Map<String, Object> state) {
        if (reading.cutByTime.isEmpty()) {
            return;
        }
        final Map<String, Object> before = state == null
                ? Map.of()
                : JsonValues.mapOrEmpty(state.get(SurveyDoc.CUT_SHORT));
        final Map<String, Object> stillToRead = new LinkedHashMap<>();
        final Map<String, Object> asFarAsCan = new LinkedHashMap<>();
        reading.cutByTime.forEach((stream, depth) -> {
            final String id = String.valueOf(stream);
            final CutShort.Judged judged = CutShort.judge(CutShort.entry(before.get(id)), depth);
            (judged.asFarAsCan()
                    ? asFarAsCan
                    : stillToRead).put(id, judged.entry());
        });
        if (!stillToRead.isEmpty()) {
            result.put(SurveyDoc.CUT_SHORT, stillToRead);
        }
        if (!asFarAsCan.isEmpty()) {
            result.put(SurveyDoc.AS_FAR_AS_A_CALL_CAN, asFarAsCan);
        }
    }

    // A window of time is given in place of the streams to read, or of how many: not with them.
    private static void refuseWindowWith(final Request request) {
        if (request.from() == null && request.to() == null && request.latestHours() == null) {
            return;
        }
        // In a build, a window with max_streams is a sample of that many streams spread over it (e.g. "100 streams over
        // the last 24 hours").
        if (!request.streamIds().isEmpty() || request.find() != null
            || (request.maxStreamsGiven() && request.build() == null)) {
            throw new ToolRefusal("A window of time (" + SurveyWindow.TIME_FROM_ARG + "/" + SurveyWindow.TIME_TO_ARG
                                  + " or " + SurveyWindow.LATEST_HOURS_ARG + ") reads every stream created in it: "
                                  + "give it without " + STREAM_IDS_ARG + " or " + FIND_ARG + ", and without "
                                  + MAX_STREAMS_ARG + " outside a build (in a build, both name its sample: that "
                                  + "many streams spread over the window).");
        }
    }

    // The build's sample (SurveySamples; every build has one): the one kept in its record, unless the call names
    // another (max_streams, a window of time, or both), which takes its place, said; else, on the build's first call,
    // every stream of a feed the build made or of a feed of few streams, pinned by the build, or the one the user
    // chooses in a form. Null where the survey goes on as without a build (no build, find, or a tool made in a test
    // with no samples).
    private CallSample sample(final ToolCall call,
                           final ToolCallContext context,
                           final String feed,
                           final Request request,
                           final CallProgress progress) {
        final String build = request.build();
        if (build == null || samples == null || request.find() != null) {
            return null;
        }
        final SurveySamples.Kept before = buildRecords.get().surveySample(build, feed)
                .map(SurveySamples.Kept::of)
                .orElse(null);
        final SurveySamples.Choice named = request.streamIds().isEmpty()
                ? named(feed, request)
                : null;
        final ExpressionOperator live = liveTerms(feed, request.streamType());
        final SurveySamples.Choice choice;
        final String how;
        final SurveySamples.Scope whole;
        if (named == null) {
            if (before != null) {
                return new CallSample(before, null);
            }
            if (madeBy(build, feed)) {
                // The build's own feed: its uploaded samples, every one of them, those uploaded later too.
                return new CallSample(pinAll(build, feed, request.streamType(), List.of()), null);
            }
            progress.say("Counting the streams of feed '" + feed + "'");
            whole = samples.measure(live);
            if (whole.streams() >= 0 && whole.streams() <= SurveySamples.FLOOR) {
                // Few enough to read every one: no sample to choose. Pinned as they are now: a stream arriving later
                // is the feed's later data, as for any sample.
                return new CallSample(pinAll(build, feed, request.streamType(), find(ExpressionOperator.builder()
                        .op(Op.AND)
                        .addOperator(feedTerms(feed, request.streamType()))
                        .addOperator(FeedSampling.notDeleted())
                        .build(), SurveySamples.FLOOR + 1, false)), null);
            }
            final SurveySamples.Scope period = samples.measure(ExpressionOperator.builder().op(Op.AND)
                    .addOperator(live)
                    .addOperator(latestHours(feed, request.streamType(), SurveySamples.DEFAULT_HOURS).terms(
                            feedTerms(feed, request.streamType())))
                    .build());
            choice = samples.ask(call, context, consent, feed, whole, period, sampling());
            how = SurveySamples.CHOSEN;
        } else {
            if (before != null && before.sameAs(named)) {
                return new CallSample(before, null);
            }
            progress.say("Counting the streams of feed '" + feed + "'");
            whole = samples.measure(live);
            choice = named;
            how = SurveySamples.NAMED;
        }
        final SurveySamples.Kept chosen = chosen(build, feed, request, choice, how, whole, live, progress);
        return new CallSample(chosen, before == null
                ? null
                : "The build's sample of feed '" + feed + "' was " + before.said() + "; it is now " + chosen.said()
                  + ": the survey reads only the new sample, and the streams it read before stay read.");
    }

    // The sample the call names: a window of time (that many streams spread over it, given max_streams too; else
    // its recommended cap), or a number of streams spread over the feed's life; null when it names none.
    private SurveySamples.Choice named(final String feed, final Request request) {
        final boolean windowGiven = request.from() != null || request.to() != null || request.latestHours() != null;
        final Integer streams = request.maxStreamsGiven()
                ? request.maxStreamsAsked()
                : null;
        if (!windowGiven) {
            return streams == null
                    ? null
                    : new SurveySamples.Choice(SurveySamples.STREAMS, streams, null);
        }
        if (request.latestHours() != null) {
            return new SurveySamples.Choice(SurveySamples.PERIOD, streams, request.latestHours());
        }
        return new SurveySamples.Choice(SurveySamples.PERIOD, streams, null, SurveyWindow.of(request.from(),
                request.to(), null, () -> null));
    }

    // Every stream of the feed, pinned as the build's sample: a feed the build made (its streams as they are at each
    // call, no ids), or one of few streams (those there now, by id).
    private SurveySamples.Kept pinAll(final String build,
                                      final String feed,
                                      final String streamType,
                                      final List<Meta> streams) {
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put(SurveySamples.KIND, SurveySamples.ALL);
        kept.put(SurveySamples.HOW, SurveySamples.PINNED);
        kept.put(SurveySamples.SAID, SurveySamples.ALL_SAID);
        kept.put(SurveySamples.STREAM_TYPE, streamType);
        if (!streams.isEmpty()) {
            kept.put(SurveySamples.IDS, streams.stream().map(Meta::getId).toList());
        }
        buildRecords.get().rememberSurveySample(build, feed, kept);
        return SurveySamples.Kept.of(kept);
    }

    // The sample chosen, its streams picked (a number of them spread over the feed's life, or a period's spread over
    // it), kept in the build's record.
    private SurveySamples.Kept chosen(final String build,
                                      final String feed,
                                      final Request request,
                                      final SurveySamples.Choice choice,
                                      final String how,
                                      final SurveySamples.Scope whole,
                                      final ExpressionOperator live,
                                      final CallProgress progress) {
        final AiSamplingConfig sampling = sampling();
        final int ceiling = sampling.getSurveyMaxStreams();
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put(SurveySamples.KIND, choice.kind());
        kept.put(SurveySamples.HOW, how);
        kept.put(SurveySamples.STREAM_TYPE, request.streamType());
        if (choice.streams() != null) {
            kept.put(SurveySamples.ASKED, choice.streams());
        }
        final List<Meta> picked;
        if (SurveySamples.STREAMS.equals(choice.kind())) {
            final int asked = choice.streams();
            final int read = Math.min(asked, ceiling);
            progress.say("Picking " + read + " streams of feed '" + feed + "' spread over its life");
            picked = SurveySamples.pick(this::find, live, read, finding(progress));
            kept.put(SurveySamples.COUNT, picked.size());
            kept.put(SurveySamples.IN_SCOPE, whole.streams());
            kept.put(SurveySamples.RECOMMENDED, SurveySamples.cap(whole, sampling));
            kept.put(SurveySamples.SAID, String.format(Locale.ROOT, "%,d streams spread over the feed's life",
                    picked.size()));
            kept.put(SurveySamples.COST, samples.cost(picked.size(), whole, sampling));
        } else {
            final ExpressionOperator feedTerms = feedTerms(feed, request.streamType());
            final SurveyWindow measured = choice.window() != null
                    ? choice.window()
                    : latestHours(feed, request.streamType(), choice.hours());
            final ExpressionOperator inWindow = ExpressionOperator.builder().op(Op.AND)
                    .addOperator(live)
                    .addOperator(measured.terms(feedTerms))
                    .build();
            final List<Meta> newest = find(inWindow, 1, true);
            if (newest.isEmpty()) {
                throw new ToolRefusal("No " + request.streamType() + " streams of feed '" + feed + "' were created "
                                      + "in " + measured.said() + ": give a window within the feed's streams' "
                                      + "times (a survey without a window says their time_range).");
            }
            // Its end fixed where it was open: the sample is the streams there when it was chosen.
            final SurveyWindow window = measured.fixedTo(newest.getFirst().getCreateMs());
            final SurveySamples.Scope period = samples.measure(inWindow);
            // The recommended cap unless the user names a number.
            final int most = Math.max(1, choice.streams() != null
                    ? Math.min(choice.streams(), ceiling)
                    : SurveySamples.cap(period, sampling));
            progress.say("Picking up to " + most + " streams of feed '" + feed + "' created in " + window.said());
            final List<Meta> spread = SurveySamples.pick(this::find, inWindow, most, finding(progress));
            // The period's streams still being written are its too: read once written, as a window's were.
            final List<Meta> writing = find(ExpressionOperator.builder().op(Op.AND)
                    .addOperator(notDeletedTerms(feed, request.streamType()))
                    .addOperator(window.terms(feedTerms))
                    .build(), SurveySamples.MOST_LISTED, true).stream()
                    .filter(meta -> !FeedSampling.isAvailable(meta))
                    .toList();
            picked = new ArrayList<>(spread);
            picked.addAll(writing);
            kept.put(SurveySamples.COUNT, picked.size());
            kept.put(SurveySamples.IN_SCOPE, period.streams() < 0
                    ? picked.size()
                    : period.streams());
            kept.put(SurveySamples.RECOMMENDED, SurveySamples.cap(period, sampling));
            kept.put(SurveySamples.SAID, window.said());
            kept.put(SurveySamples.COST, samples.cost(picked.size(), period, sampling));
            if (choice.hours() != null) {
                kept.put(SurveySamples.HOURS, choice.hours());
            }
            kept.put(SurveySamples.WINDOW_KEY, choice.window() != null
                    ? choice.window().key()
                    : SurveyWindow.LATEST_HOURS_ARG + "=" + choice.hours());
            kept.put(SurveySamples.ENDS, window.ends());
        }
        if (choice.streams() != null && choice.streams() > ceiling) {
            kept.put(SurveySamples.CUT, String.format(Locale.ROOT, "%,d asked for: cut to the most a sample reads "
                                                                   + "(%,d, ai.sampling.surveyMaxStreams)",
                    choice.streams(), ceiling));
        }
        kept.put(SurveySamples.IDS, picked.stream().map(Meta::getId).toList());
        buildRecords.get().rememberSurveySample(build, feed, kept);
        return SurveySamples.Kept.of(kept);
    }

    // Stream ids named in a build with a sample: only the sample's are read; changing the sample is a step of its own,
    // said.
    private static void refuseOutside(final SurveySamples.Kept sample,
                                      final List<Meta> chosen,
                                      final String feed,
                                      final String build) {
        final List<Long> outside = chosen.stream()
                .filter(meta -> SurveySamples.ALL.equals(sample.kind()) && sample.ids().isEmpty()
                        ? !feed.equalsIgnoreCase(meta.getFeedName())
                        : !sample.ids().contains(meta.getId()))
                .map(Meta::getId)
                .toList();
        if (outside.isEmpty()) {
            return;
        }
        throw new ToolRefusal("Stream(s) " + SampleGate.named(outside) + " are outside build '" + build + "''s "
                              + "sample of feed '" + feed + "' (" + sample.said() + "): within a build the survey "
                              + "reads only its sample. To read other streams, the user changes the sample: call "
                              + ToolName.SURVEY_FEED.id() + " build=" + build + " feed=" + feed + " with "
                              + MAX_STREAMS_ARG + "=<streams>, "
                              + SurveyWindow.LATEST_HOURS_ARG + "=<hours>, or both, which replaces it (the reply "
                              + "says so). Nothing was read.");
    }

    // A window of the latest hours before the feed's newest stream.
    private SurveyWindow latestHours(final String feed, final String streamType, final int hours) {
        return SurveyWindow.of(null, null, hours, () -> {
            final List<Meta> newest = find(ExpressionOperator.builder().op(Op.AND)
                    .addOperator(feedTerms(feed, streamType))
                    .addOperator(FeedSampling.notDeleted())
                    .build(), 1, true);
            return newest.isEmpty()
                    ? null
                    : newest.getFirst().getCreateMs();
        });
    }

    private static ExpressionOperator feedTerms(final String feed, final String streamType) {
        return ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, streamType)
                .build();
    }

    // The feed's streams of the type, deleted ones left out (those still being written in).
    private static ExpressionOperator notDeletedTerms(final String feed, final String streamType) {
        return ExpressionOperator.builder().op(Op.AND)
                .addOperator(feedTerms(feed, streamType))
                .addOperator(FeedSampling.notDeleted())
                .build();
    }

    // The feed's streams of the type there to read.
    private static ExpressionOperator liveTerms(final String feed, final String streamType) {
        return ExpressionOperator.builder().op(Op.AND)
                .addOperator(feedTerms(feed, streamType))
                .addOperator(FeedSampling.available())
                .build();
    }

    // The streams of the build's sample: those not read yet, oldest first, as many a call as its time allows. Its
    // streams are those picked when it was chosen (or every one of the feed's now, for a sample of them all).
    private WindowRead pinnedRead(final String feed,
                                  final Request request,
                                  final Set<Long> skip,
                                  final Set<Long> unreadableBefore,
                                  final CallSample sampled,
                                  final CallProgress progress) {
        final SurveySamples.Kept sample = sampled.kept();
        progress.say("Finding the streams of the build's sample of feed '" + feed + "' (" + sample.said() + ")");
        final List<Meta> found = SurveySamples.streamsOf(this::find, feed, sample);
        if (found.isEmpty()) {
            throw new ToolRefusal(SurveySamples.ALL.equals(sample.kind())
                    ? "No " + sample.streamType() + " streams in feed '" + feed + "'"
                    : "None of the " + sample.ids().size() + " streams of the build's sample of feed '" + feed
                      + "' is there any more: call " + ToolName.SURVEY_FEED.id() + " with " + MAX_STREAMS_ARG
                      + " (a number of "
                      + "streams) or " + SurveyWindow.LATEST_HOURS_ARG + " to choose another sample.");
        }
        final List<Meta> in = found.stream()
                .filter(FeedSampling::isAvailable)
                .toList();
        if (in.isEmpty()) {
            throw new ToolRefusal("The " + found.size() + " " + sample.streamType() + " stream(s) of the build's "
                                  + "sample of feed '" + feed + "' are still being written: survey them once they "
                                  + "are written.");
        }
        final List<Meta> left = in.stream()
                .filter(meta -> !skip.contains(meta.getId()) && !unreadableBefore.contains(meta.getId()))
                .toList();
        final List<Long> unreadable = in.stream()
                .map(Meta::getId)
                .filter(unreadableBefore::contains)
                .toList();
        final SurveyWindow window = new SurveyWindow(null, false, null, "the build's sample (" + sample.said() + ")",
                null);
        return new WindowRead(window, in.size(), left.size(), left.subList(0, Math.min(SurveyWindow.STREAMS_A_CALL,
                left.size())), span(in), unreadable, found.size() - in.size(), in.size(), sample.reply(), true,
                found, sample, sampled.replaced());
    }

    // Streams spread over the feed's life listed and spread in memory, for a call reading more than slices of time
    // are searched for one at a time; by slices where the feed holds more than are listed.
    private FeedSampling.Spread spreadListed(final ExpressionOperator terms,
                                             final int count,
                                             final Set<Long> skip,
                                             final CallProgress progress) {
        final ExpressionOperator live = ExpressionOperator.builder().op(Op.AND)
                .addOperator(terms)
                .addOperator(FeedSampling.available())
                .build();
        final List<Meta> listed = find(live, SurveySamples.MOST_LISTED + 1, false);
        if (listed.size() > SurveySamples.MOST_LISTED) {
            return FeedSampling.pickSpread(this::find, terms, count, skip, finding(progress));
        }
        final List<Meta> unread = listed.stream()
                .filter(meta -> FeedSampling.isAvailable(meta) && !skip.contains(meta.getId()))
                .toList();
        final Map<String, String> span = new LinkedHashMap<>();
        if (!listed.isEmpty()) {
            span.put("oldest", FeedSampling.iso(listed.getFirst().getCreateMs()));
            span.put("newest", FeedSampling.iso(listed.getLast().getCreateMs()));
        }
        return new FeedSampling.Spread(SurveySamples.spread(unread, count), span,
                FeedSampling.beingWritten(this::find, terms));
    }

    // The window's streams to read in this call, for a survey outside a build's sample (a build's window is its sample,
    // pinnedRead): those created in it not read yet, oldest first, up to a call's worth. More than a call reads are put
    // to the user first, in a form, before any is read. Null without a window. A window holding more than a sample
    // reads (ai.sampling.surveyMaxStreams) has that many read, spread over it.
    private WindowRead windowRead(final ToolCall call,
                                  final ToolCallContext context,
                                  final String feed,
                                  final Request request,
                                  final Set<Long> skip,
                                  final Set<Long> unreadableBefore,
                                  final CallProgress progress) {
        final ExpressionOperator feedTerms = feedTerms(feed, request.streamType());
        final SurveyWindow measured = SurveyWindow.of(request.from(), request.to(), request.latestHours(), () -> {
            final List<Meta> newest = find(ExpressionOperator.builder().op(Op.AND)
                    .addOperator(feedTerms)
                    .addOperator(FeedSampling.notDeleted())
                    .build(), 1, true);
            return newest.isEmpty()
                    ? null
                    : newest.getFirst().getCreateMs();
        });
        if (measured == null) {
            return null;
        }
        // The window the user agreed to read over several calls keeps the ends it had then: its later calls read
        // the streams agreed to, not those arriving since. Without a build nothing is kept.
        final String build = request.build();
        final boolean goAhead = build != null && buildRecords.get().windowGoAhead(build, feed)
                .filter(measured.key()::equals)
                .isPresent();
        SurveyWindow window = !goAhead
                ? measured
                : buildRecords.get().windowGoAheadEnds(build, feed).map(measured::at).orElse(measured);
        final int most = sampling().getSurveyMaxStreams();
        progress.say("Finding the streams of feed '" + feed + "' created in " + window.said());
        List<Meta> found = find(window.terms(feedTerms), SurveySamples.MOST_LISTED + 1, false);
        long inWindow = found.size();
        final int beingWritten;
        if (found.size() > SurveySamples.MOST_LISTED) {
            // Too many to list at once: listed a page at a time and spread in memory, those there to read only.
            final ExpressionOperator live = ExpressionOperator.builder().op(Op.AND)
                    .addOperator(window.terms(feedTerms))
                    .addOperator(FeedSampling.available())
                    .build();
            inWindow = samples == null
                    ? -1
                    : samples.count(live);
            found = SurveySamples.pick(this::find, live, most, finding(progress));
            beingWritten = 0;
        } else {
            beingWritten = (int) found.stream().filter(meta -> !FeedSampling.isAvailable(meta)).count();
        }
        if (found.isEmpty()) {
            throw new ToolRefusal("No " + request.streamType() + " streams of feed '" + feed + "' were created in "
                                  + window.said() + ": give a window within the feed's streams' times (a survey "
                                  + "without a window says their time_range).");
        }
        // Streams still being written are left out (otherwise one is tried, fails, and is never read once written), and
        // counted: a later call of the window reads them once written.
        final List<Meta> available = found.stream().filter(FeedSampling::isAvailable).toList();
        if (available.isEmpty()) {
            throw new ToolRefusal("The " + found.size() + " " + request.streamType() + " stream(s) of feed '" + feed
                                  + "' created in " + window.said() + " are still being written: survey the window "
                                  + "once they are written.");
        }
        final long inScope = inWindow < 0 || found.size() <= SurveySamples.MOST_LISTED
                ? available.size()
                : inWindow;
        final List<Meta> in = SurveySamples.spread(available, most);
        final List<Meta> left = in.stream()
                .filter(meta -> !skip.contains(meta.getId()) && !unreadableBefore.contains(meta.getId()))
                .toList();
        final List<Long> unreadable = in.stream()
                .map(Meta::getId)
                .filter(unreadableBefore::contains)
                .toList();
        // Asked once a window, before its first call: the go-ahead is kept in the build's record with the window it
        // was given for and its ends, at once, so a call that keeps nothing (stopped before it read a stream) doesn't
        // have the user asked again. Another window is asked about again, as is this one once read (measured
        // afresh). Without a build nothing is kept: asked while none of the window has been read.
        final boolean agreed = build == null
                ? left.size() < in.size()
                : goAhead;
        final boolean spread = inScope > in.size();
        if (left.size() > SurveyWindow.ASKED_ABOVE && !agreed) {
            final Map<String, Object> details = new LinkedHashMap<>();
            details.put("feed", feed);
            details.put("window", window.said());
            details.put("streams", spread
                    ? String.format(Locale.ROOT, "%,d of its %,d, spread over them", in.size(), inScope)
                    : in.size());
            details.put("calls", "as many streams a call as its time allows, up to "
                                 + String.format(Locale.ROOT, "%,d", SurveyWindow.STREAMS_A_CALL));
            consent.require(call, context.formTitled("Survey streams"),
                    Consent.Request.confirmation(ToolName.SURVEY_FEED.id(), (spread
                    ? "Survey " + in.size() + " streams spread over the " + inScope + " streams of feed '" + feed
                      + "' created in " + window.said()
                    : "Survey every one of the " + in.size() + " streams of feed '" + feed + "' created in "
                      + window.said()) + ", over as many calls as it takes", details));
            // Kept under the window as asked for (its key), at the ends it has now.
            window = window.fixedTo(found.getLast().getCreateMs());
            buildRecords.get().rememberWindowGoAhead(build, feed, measured.key(), window.said(), window.ends());
        }
        return new WindowRead(window, in.size(), left.size(), left.subList(0, Math.min(SurveyWindow.STREAMS_A_CALL,
                left.size())), span(in), unreadable, beingWritten, inScope, null, false, List.of(), null, null);
    }

    // Whether a feed is one this build made (its uploaded samples, a test feed). True when it can't be told.
    private boolean madeBy(final String build, final String feed) {
        try {
            return feedNames.feedsNamed(feed).stream()
                    .anyMatch(ref -> guard.buildOf(ref).filter(build::equals).isPresent());
        } catch (final RuntimeException e) {
            return true;
        }
    }

    // Once a window's every stream is read (or tried), the user's go-ahead for it is done with: a later call of the
    // window is measured afresh.
    private void forgetWindowOnceRead(final String build,
                                      final String feed,
                                      final WindowRead windowRead,
                                      final Reading reading) {
        if (windowRead.left() <= reading.streamsRead().size() && !reading.stopped()) {
            buildRecords.get().forgetWindowGoAhead(build, feed);
        }
    }

    // The streams a survey's state says Stroom couldn't read, with the status each had then (null where none was
    // kept); none without a state.
    private static Map<Long, String> unreadableIn(final Map<String, Object> state) {
        final Map<Long, String> ids = new TreeMap<>();
        if (state != null) {
            final Map<String, Object> statuses = JsonValues.mapOrEmpty(state.get(SurveyDoc.UNREADABLE_STATUS));
            JsonValues.listOrEmpty(state.get(SurveyDoc.UNREADABLE)).forEach(id -> {
                if (id instanceof final Number number) {
                    ids.put(number.longValue(), NullSafe.get(statuses.get(String.valueOf(number.longValue())),
                            String::valueOf));
                }
            });
        }
        return ids;
    }

    // The streams Stroom couldn't read whose status has changed since, so they are there to read now (written
    // since, say): tried again. One whose status wasn't kept is tried again once it is there to read.
    private Set<Long> statusChanged(final Map<Long, String> unreadable) {
        final Set<Long> changed = new TreeSet<>();
        unreadable.forEach((id, then) -> {
            try {
                final Meta meta = streamReader.meta(id);
                if (FeedSampling.isAvailable(meta) && !meta.getStatus().getDisplayValue().equals(then)) {
                    changed.add(id);
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Unable to find the meta of stream {}: {}", id, e.getMessage()));
            }
        });
        return changed;
    }

    // The streams of a call Stroom couldn't read, kept with the status each had (so one is tried again once that
    // changes): a window's are said by noteWindow, with the window's earlier ones.
    private static void noteUnreadable(final Map<String, Object> result,
                                       final List<Long> unreadableNow,
                                       final List<Meta> streams) {
        if (unreadableNow.isEmpty()) {
            return;
        }
        if (!(result.get(SurveyDoc.UNREADABLE) instanceof List<?>)) {
            result.put(SurveyDoc.UNREADABLE, unreadableNow);
        }
        final Map<String, Object> statuses = new LinkedHashMap<>();
        streams.stream()
                .filter(meta -> unreadableNow.contains(meta.getId()) && meta.getStatus() != null)
                .forEach(meta -> statuses.put(String.valueOf(meta.getId()), meta.getStatus().getDisplayValue()));
        if (!statuses.isEmpty()) {
            result.put(SurveyDoc.UNREADABLE_STATUS, statuses);
        }
    }

    // How many streams were left out as still being written: said, so a later call reads them once written.
    private static void noteBeingWritten(final Map<String, Object> result, final int beingWritten) {
        if (beingWritten <= 0) {
            return;
        }
        result.put(BEING_WRITTEN, beingWritten);
        final String said = beingWritten + " stream(s) still being written left out (not read until written: survey "
                            + "again later to read them)";
        if (result.get("coverage") instanceof final String coverage) {
            result.put("coverage", coverage + "; " + said);
        }
        final Object hint = result.get("hint");
        result.put("hint", ((hint == null
                ? ""
                : hint + " ") + "Not read yet: " + said + ".").trim());
    }

    // Whether a survey's state says some stream was read.
    private static boolean readBefore(final Map<String, Object> state) {
        return state != null && !JsonValues.listOrEmpty(state.get("streams_read")).isEmpty();
    }

    // The streams of a call Stroom couldn't read: tried (so in streams_read, not read again), no record read, and
    // a part's read (or split) failed.
    private static List<Long> unreadable(final List<Map<String, Object>> perStream) {
        final Set<Long> failed = new TreeSet<>();
        final Set<Long> gaveRecords = new TreeSet<>();
        for (final Map<String, Object> entry : perStream) {
            final Long stream = idOf(entry.get("stream"));
            if (stream == null) {
                continue;
            }
            if (entry.get("error") != null) {
                failed.add(stream);
            }
            if (entry.get("records") instanceof final Number records && records.longValue() > 0) {
                gaveRecords.add(stream);
            }
        }
        failed.removeAll(gaveRecords);
        return List.copyOf(failed);
    }

    private static Long idOf(final Object id) {
        return id instanceof final Number number
                ? number.longValue()
                : null;
    }

    // A window's call none of whose streams Stroom could read, though the window has more to read or the survey
    // read others before: said, not refused.
    private static Map<String, Object> windowUnreadable(final String feed,
                                                        final WindowRead windowRead,
                                                        final Reading reading) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        result.put("streams_read", reading.streamsRead());
        result.put("records_read", 0);
        result.put("saturated", true);
        result.put("kinds", List.of());
        result.put("new_kinds", 0);
        result.put("locations", List.of());
        result.put("time_range", windowRead.span());
        result.put("per_stream", reading.perStream);
        return result;
    }

    // Every stream created in the window read before this call: nothing more to read in it.
    private static Map<String, Object> windowAllRead(final String feed, final WindowRead windowRead) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        result.put("streams_read", List.of());
        result.put("records_read", 0);
        result.put("saturated", true);
        result.put("kinds", List.of());
        result.put("new_kinds", 0);
        result.put("locations", List.of());
        result.put("time_range", windowRead.span());
        putWindowSaid(result, windowRead, windowSaid(windowRead, 0, windowRead.unreadable().size()));
        result.put("coverage", "covered: every one of the " + windowRead.total() + " stream(s) "
                               + windowRead.ofThem() + " has been read" + butUnreadable(windowRead
                .unreadable().size()));
        if (!windowRead.unreadable().isEmpty()) {
            result.put(SurveyDoc.UNREADABLE, windowRead.unreadable());
        }
        result.put("hint", "Every stream " + (windowRead.pinned()
                ? "of the sample"
                : "in the window") + " has been read: go on with the plan (build_status).");
        return result;
    }

    // What the window's streams came to: how many are read, how many Stroom couldn't read, and how many are left for
    // the next call; the survey isn't covered until every one is read or tried.
    private static void noteWindow(final Map<String, Object> result,
                                   final WindowRead windowRead,
                                   final int triedNow,
                                   final List<Long> unreadableNow) {
        final int leftAfter = Math.max(0, windowRead.left() - triedNow);
        final List<Long> unreadable = new ArrayList<>(windowRead.unreadable());
        unreadableNow.stream().filter(id -> !unreadable.contains(id)).forEach(unreadable::add);
        putWindowSaid(result, windowRead, windowSaid(windowRead, leftAfter, unreadable.size()));
        if (!unreadable.isEmpty()) {
            result.put(SurveyDoc.UNREADABLE, unreadable);
        }
        final String said = windowRead.ofThem();
        final String unreadableHint = unreadable.isEmpty()
                ? ""
                : " Stroom couldn't read stream(s) " + unreadable + " (unreadable; per_stream says why): say so to "
                  + "the user; they aren't read again.";
        if (leftAfter > 0) {
            result.put("saturated", false);
            result.put("coverage", "NOT COVERED: " + (windowRead.total() - leftAfter - unreadable.size()) + " of "
                                   + "the " + windowRead.total() + " streams " + said + " read"
                                   + (unreadable.isEmpty()
                    ? ""
                    : ", " + unreadable.size() + " unreadable") + "; " + leftAfter + " left");
            result.put("hint", "Call " + ToolName.SURVEY_FEED.id() + " again " + (windowRead.sample() != null
                    ? "with the build (no window or max_streams needed: the build keeps its sample)"
                    : "with the same window") + ": it reads on through the " + leftAfter + " left, as many as its "
                               + "time allows." + unreadableHint);
        } else if (Boolean.TRUE.equals(result.get("saturated"))) {
            result.put("coverage", "covered: every one of the " + windowRead.total() + " stream(s) " + said
                                   + " read" + butUnreadable(unreadable.size()));
            if (!unreadable.isEmpty()) {
                final Object hint = result.get("hint");
                result.put("hint", ((hint == null
                        ? ""
                        : String.valueOf(hint)) + unreadableHint).trim());
            }
        } else if (result.get("coverage") instanceof final String coverage) {
            result.put("coverage", coverage.replace("every stream in the feed", windowRead.pinned()
                    ? "every stream of the sample"
                    : "every stream in the window"));
        }
    }

    // What the window's (or sample's) streams came to, said: a window's as `window`, with the build's sample (what
    // was chosen, its cap and coverage) as `sample`; a sample of a number of streams as `sample` alone.
    private static void putWindowSaid(final Map<String, Object> result,
                                      final WindowRead windowRead,
                                      final Map<String, Object> said) {
        if (windowRead.pinned()) {
            final Map<String, Object> sample = new LinkedHashMap<>(NullSafe.map(windowRead.sample()));
            said.forEach((key, value) -> {
                if (!SurveyWindow.TIME_FROM_ARG.equals(key) && !SurveyWindow.TIME_TO_ARG.equals(key)
                    && !"said".equals(key)) {
                    sample.put(key, value);
                }
            });
            result.put(SAMPLE, sample);
            return;
        }
        result.put("window", said);
        if (windowRead.sample() != null) {
            result.put(SAMPLE, windowRead.sample());
        }
    }

    // The window's streams Stroom couldn't read, after its coverage.
    private static String butUnreadable(final int unreadable) {
        return unreadable == 0
                ? ""
                : " but the " + unreadable + " unreadable (Stroom couldn't read them)";
    }

    private static Map<String, Object> windowSaid(final WindowRead windowRead, final int left, final int unreadable) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("said", windowRead.window().said());
        said.put(SurveyWindow.TIME_FROM_ARG, windowRead.window().fromMs() == null
                ? null
                : FeedSampling.iso(windowRead.window().fromMs()));
        said.put(SurveyWindow.TIME_TO_ARG, windowRead.window().toMs() == null
                ? null
                : FeedSampling.iso(windowRead.window().toMs()));
        said.put("streams", windowRead.total());
        if (windowRead.inScope() > windowRead.total()) {
            said.put("streams_in_window", windowRead.inScope());
        }
        said.put("read", windowRead.total() - left - unreadable);
        if (unreadable > 0) {
            said.put(SurveyDoc.UNREADABLE, unreadable);
        }
        said.put("left", left);
        if (windowRead.beingWritten() > 0) {
            said.put(BEING_WRITTEN, windowRead.beingWritten());
        }
        return said;
    }

    // The user's go-ahead with the survey as it is, where they gave one: it stands while reading on finds no new kind
    // of event, and lapses once it finds one (SurveyDoc.merge keeps the state).
    private static void noteGoAhead(final Map<String, Object> result, final Map<String, Object> state) {
        if (state == null || state.get(SurveyDoc.ACCEPTED) == null
            || JsonValues.listOrEmpty(result.get("streams_read")).isEmpty()) {
            return;
        }
        final int found = result.get("new_kinds") instanceof final Number number
                ? number.intValue()
                : 0;
        if (found == 0) {
            result.put("saturated", true);
            result.put("coverage", "covered as far as the user chose: they went ahead with the survey as it is, and "
                                   + "reading on found no new kind of event");
            result.put("hint", "The user's go-ahead with the survey as it is still stands: go on with the plan "
                               + "(build_status).");
        } else {
            result.put("go_ahead", "The user's go-ahead with the survey as it is no longer stands: reading on found "
                                   + found + " new kind(s) of event, so the survey is covered or not by what it "
                                   + "reads now.");
        }
    }

    // What the build's sample came to: covered once every one of its streams is read as sampled (to the depth the
    // survey reads it, not whole), or the user stopped it early; a stream read short of it (a part skipped, or not
    // split) never counts as read. Said in the sample, with the sample it took the place of, where it did.
    private static void noteSampleRead(final Map<String, Object> result,
                                       final WindowRead windowRead,
                                       final Map<String, Object> state,
                                       final boolean stopped) {
        if (windowRead.kept() != null) {
            noteSampleRead(result, windowRead.kept(), windowRead.live(), windowRead.replaced(), state, stopped);
        }
    }

    // As above, for the sample, its streams now, and why it took another's place (or null).
    private static void noteSampleRead(final Map<String, Object> result,
                                       final SurveySamples.Kept kept,
                                       final List<Meta> live,
                                       final String replaced,
                                       final Map<String, Object> state,
                                       final boolean stopped) {
        final List<Map<String, Object>> states = new ArrayList<>();
        states.add(state);
        states.add(result);
        final SampleGate.Progress progress = SampleGate.progress(kept, states, live);
        // A build's scope over an aggregated feed's source types, said after the coverage (noteScope), stays said.
        final String before = result.get("coverage") instanceof final String said
                ? said
                : "";
        final int scopeAt = before.indexOf(" (within the scope: ");
        final String scopeSaid = scopeAt < 0
                ? ""
                : before.substring(scopeAt);
        final Map<String, Object> sample = new LinkedHashMap<>(result.get(SAMPLE) instanceof final Map<?, ?> said
                ? JsonValues.mapOrEmpty(said)
                : kept.reply());
        sample.put("read_as_sampled", progress.read().size());
        result.put(SAMPLE, sample);
        if (replaced != null) {
            result.put("sample_replaced", replaced);
        }
        if (progress.stoppedEarly()) {
            result.put("saturated", true);
            result.put("coverage", "covered as far as the user chose: " + progress.readSaid() + scopeSaid);
            result.put("hint", "The user stopped the build's sample early: go on with the plan (build_status).");
        } else if (progress.left().isEmpty()) {
            // A call stopped by its time leaves the stream it cut short to read (CutShort): with none left, covered.
            result.put("saturated", true);
            result.put("coverage", "covered: " + progress.readSaid() + scopeSaid);
        } else {
            result.put("saturated", false);
            result.put("coverage", "NOT COVERED: " + progress.readSaid() + scopeSaid);
            final List<Long> toRead = progress.left().stream()
                    .filter(id -> !progress.shortOf().contains(id) && !progress.beingWritten().contains(id))
                    .toList();
            if (toRead.isEmpty() && !stopped) {
                final String still = progress.beingWritten().isEmpty()
                        ? ""
                        : " Streams still being written are read once written: call again later.";
                result.put("hint", (progress.shortOf().isEmpty()
                        ? ""
                        : "The survey doesn't read stream(s) " + SampleGate.named(progress.shortOf()) + " again: "
                          + "say so to the user. If they want to go on without them, they stop the sample early: "
                          + ToolName.SURVEY_FEED.id() + " with the build and " + ACCEPT_ARG
                          + "=true (they confirm it).") + still);
            }
        }
    }

    // How much of each stream a call reads: a sample's streams, and a feed's last, read whole (up to the most
    // characters of a stream's sample, ai.sampling).
    private Limits limits(final Request request, final boolean whole) {
        final AiSamplingConfig sampling = NullSafe.getOrElseGet(aiConfigProvider.get(), AiConfig::getSampling,
                AiSamplingConfig::new);
        return new Limits(orDefault(request.maxChars(), whole
                ? sampling.getMaxCharsPerStream()
                : FeedSampling.FEED_CHARS), orDefault(request.maxParts(), whole
                // Streams read whole are read through every part (e.g. a feed's latest streams uploaded again as one
                // stream of five parts, which would otherwise be surveyed through three).
                ? MAX_PARTS
                : FEED_PARTS), orDefault(request.maxRecords(), whole
                ? FeedSampling.SAMPLE_RECORDS
                : FeedSampling.FEED_RECORDS), whole, sampling.getMaxEventChars());
    }

    // A search for one registry row's records (find=: a source type the user nominated, which the survey hadn't met,
    // has no other way to be found). The feed's streams not surveyed for the build yet, newest first (or just the
    // streams named), are read through a scope of that row alone, matched as the registry matches (the first row wins),
    // until a few of its records are found or the streams or the call's time run out. Its records count into the
    // build's survey as any survey reading does, so the row's profile fills in and its kinds of event can be
    // classified; each stream read is signed for the row alone, so a later survey reads it again for the others. It
    // asks nothing: the kind and source type fields are the survey's (or the registry's).
    private Map<String, Object> findSourceType(final ToolCallContext context,
                                               final Request request,
                                               final String feed,
                                               final List<Meta> chosen,
                                               final Surveyed surveyed) {
        final String build = request.build();
        if (build == null) {
            throw new ToolRefusal(FIND_ARG + " needs build: the build whose survey the records found count into.");
        }
        final List<SourceTypeRows.Row> rows = registryRows(build, feed);
        if (rows.isEmpty()) {
            throw new ToolRefusal("Feed '" + feed + "' has no source type registry (in build '" + build + "' or "
                                  + "beside the feed), so there is no row '" + request.find() + "' to find: "
                                  + "record_source_types writes the registry, with the rows the user names.");
        }
        final SourceTypeRows.Row row = rows.stream()
                .filter(candidate -> candidate.name().equals(request.find()))
                .findFirst()
                .or(() -> rows.stream().filter(candidate -> candidate.name().equalsIgnoreCase(request.find()))
                        .findFirst())
                .orElseThrow(() -> new ToolRefusal("Feed '" + feed + "''s source type registry has no row '"
                                                   + request.find() + "': its rows are " + rows.stream()
                                                           .map(SourceTypeRows.Row::name).toList() + ". Give "
                                                   + "one of them, or add the row with record_source_types "
                                                   + "first."));
        final String field = findField(build, feed, surveyed.sources());
        final Map<String, Object> state = surveyed.state();
        final Set<Long> before = new TreeSet<>(request.skipStreamIds());
        if (state != null) {
            JsonValues.listOrEmpty(state.get("streams_read")).forEach(id -> before.add(((Number) id).longValue()));
        }
        final boolean named = !chosen.isEmpty();
        final List<Meta> streams;
        final boolean older;
        if (named) {
            streams = chosen.stream().filter(meta -> !request.skipStreamIds().contains(meta.getId())).toList();
            older = false;
        } else {
            final ExpressionOperator live = ExpressionOperator.builder().op(Op.AND)
                    .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, request.streamType())
                    .addOperator(FeedSampling.available())
                    .build();
            final int most = before.size() + FIND_STREAMS;
            final List<Meta> newest = find(live, most, true);
            older = newest.size() >= most;
            streams = newest.stream()
                    .filter(meta -> !before.contains(meta.getId()))
                    .limit(FIND_STREAMS)
                    .toList();
        }
        final Map<String, Object> keptProfile = rowProfile(surveyed.sources(), Map.of(), rows, row);
        if (streams.isEmpty() && (named || before.isEmpty())) {
            throw new ToolRefusal("No " + request.streamType() + " streams in feed '" + feed + "' to search");
        }
        if (streams.isEmpty()) {
            return nothingLeftToSearch(feed, row, before.size(), keptProfile);
        }
        final Set<String> known = new LinkedHashSet<>(request.knownSignatures());
        if (state != null) {
            JsonValues.mapOrEmpty(state.get("shapes")).keySet().forEach(signature -> known.add(String.valueOf(
                    signature)));
        }
        known.removeAll(surveyed.dropped());
        final Shapes shapes = new Shapes(new ArrayList<>(known), request.examples());
        shapes.seed(state);
        shapes.keepListing(LISTING_EACH, LISTING_MORE, LISTING_MOST);
        shapes.notKinds(state == null
                ? null
                : JsonValues.strings(state.get(SurveyDoc.NOT_KINDS)));
        if (!surveyed.kinds().isEmpty() && !SurveyDoc.withinSourceTypes(surveyed.kinds())) {
            shapes.useKindFields(JsonValues.strings(surveyed.kinds().get("fields")));
        }
        final SourceTypeProfiles profiles = new SourceTypeProfiles(field);
        keepSourceValues(shapes, field, new PartAttributes(streamReader));
        final StreamScopes scopes = new StreamScopes(shapes, new SourceTypeScope(build, field, rows,
                List.of(row.name())), null, Map.of(), profiles);
        final Limits limits = limits(request, named);
        // The streams named are read whole; the feed's until the row has as many records as a shape keeps examples.
        final Reading reading = read(context, CallProgress.of(context), feed, streams, shapes, limits, Map.of(),
                profiles, scopes, new SurveyFormats(null), done -> !named && done.recordsRead >= request.examples(),
                false);
        if (reading.firstChunk() == null) {
            if (reading.stopped()) {
                throw new ToolTimeoutException();
            }
            throw new ToolRefusal("Nothing readable in the streams of '" + feed + "' searched for source type '"
                                  + row.name() + "': " + whyNothingReadable(reading));
        }
        final Map<String, Object> result = result(new Outcome(feed, span(streams), chosen, false, !known.isEmpty(),
                state, streams.size(), streams.size(), limits, true, false), reading, shapes, context, scopes.scope);
        // The survey's coverage is left as it was: a search for one source type doesn't judge it.
        result.remove("coverage");
        result.put("saturated", state != null && JsonValues.truthy(state.get("saturated")));
        if (state != null && state.get(SurveyDoc.ACCEPTED) != null) {
            result.put(SurveyDoc.ACCEPTED, state.get(SurveyDoc.ACCEPTED));
        }
        final Map<String, Object> signed = new LinkedHashMap<>();
        reading.streamsRead().forEach(stream -> signed.put(String.valueOf(stream), List.of(row.name())));
        if (!signed.isEmpty()) {
            result.put(SurveyDoc.SCOPE_READ, signed);
        }
        noteGone(result, surveyed.gone(), surveyed.dropped());
        final Map<String, Object> counts = profiles.toState(partSizes(profiles));
        final Map<String, Object> counted = new LinkedHashMap<>(sourcesKept(surveyed.sources(), field));
        counted.putAll(counts);
        if (field.equals(surveyed.sources().get(SourceTypeProfiles.FIELD))
            && surveyed.sources().get(SourceTypeProfiles.SCOPE) != null) {
            counted.put(SourceTypeProfiles.SCOPE, surveyed.sources().get(SourceTypeProfiles.SCOPE));
        }
        result.put(SourceTypeProfiles.STATE_KEY, counted);
        noteFoundOutsideSample(result, build, feed, reading.streamsRead());
        final Search search = new Search(row, named, older, shapes.passedOver());
        final Map<String, Object> found = found(search, reading, rowProfile(surveyed.sources(), counts, rows, row),
                counts);
        result.put(FIND_ARG, found);
        result.put("hint", findHint(feed, build, search, reading, found));
        noteNotKinds(result, shapes);
        final Map<String, Object> kept = keep(context, new SurveyRecords(build, surveyed.record(), state,
                request.examples(), null), result, shapes.shapes());
        return withSourcesSaid(kept, build, feed);
    }

    // The source type field a search reads by: the survey's, else the registry's; refused when there is neither, or
    // the user said the feed is one source.
    private String findField(final String build, final String feed, final Map<String, Object> sources) {
        if (sources.get(SourceTypeProfiles.FIELD) instanceof final String field && !field.isBlank()) {
            return field;
        }
        if (Boolean.FALSE.equals(sources.get("aggregated"))) {
            throw new ToolRefusal("The build's survey has feed '" + feed + "' as one source (no source type field), "
                                  + "so there is no source type to find. If the user says it aggregates several, "
                                  + "call " + ToolName.SURVEY_FEED.id() + " with " + SOURCE_TYPE_FIELD_ARG
                                  + " as they say first.");
        }
        return registryField(build, feed).orElseThrow(() -> new ToolRefusal(
                "No source type field is known for feed '" + feed + "': survey it with build='" + build + "' first "
                + "(the survey finds the field and asks the user), then " + FIND_ARG + "."));
    }

    // find= reads outside the build's sample too: the streams it read outside it are said, and neither the sample nor
    // its gate changes (a stream read for one source type isn't read as sampled for the group: SampleGate).
    private void noteFoundOutsideSample(final Map<String, Object> result,
                                        final String build,
                                        final String feed,
                                        final List<Long> read) {
        final Optional<SurveySamples.Kept> sample = buildRecords.get().surveySample(build, feed)
                .map(SurveySamples.Kept::of);
        if (sample.isEmpty() || SurveySamples.ALL.equals(sample.get().kind()) && sample.get().ids().isEmpty()) {
            return;
        }
        final List<Long> outside = read.stream().filter(id -> !sample.get().ids().contains(id)).toList();
        if (!outside.isEmpty()) {
            result.put("outside_sample", "Stream(s) " + SampleGate.named(outside) + " are outside the build's sample ("
                                         + sample.get().said() + "): their records count into this source type's "
                                         + "profile; the sample and its processing gate stay as they were.");
        }
    }

    // The source type decision the survey keeps (its field, who chose it, when), or the registry's field.
    private static Map<String, Object> sourcesKept(final Map<String, Object> sources, final String field) {
        if (!field.equals(sources.get(SourceTypeProfiles.FIELD))) {
            return sourcesChosen(field, REGISTRY);
        }
        final Map<String, Object> decision = new LinkedHashMap<>();
        for (final String key : List.of(SourceTypeProfiles.FIELD, "aggregated", SourceTypeProfiles.BY, "at",
                SourceTypeProfiles.WHOLE_FEED)) {
            if (sources.get(key) != null) {
                decision.put(key, sources.get(key));
            }
        }
        return decision;
    }

    // The row's profile from the survey's counts with this call's added: how many of its records were read, and what
    // that rests on.
    private static Map<String, Object> rowProfile(final Map<String, Object> kept,
                                                  final Map<String, Object> call,
                                                  final List<SourceTypeRows.Row> rows,
                                                  final SourceTypeRows.Row row) {
        final Map<String, Object> merged = SourceTypeProfiles.merge(kept.isEmpty()
                ? null
                : kept, call);
        final Map<String, Object> summary = SourceTypeProfiles.summarise(merged, rows).getOrDefault(row.name(),
                Map.of());
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("records_read", summary.getOrDefault("records_read", 0L));
        if (summary.get("records_estimate") != null) {
            out.put("records_estimate", summary.get("records_estimate"));
        }
        out.put("rests_on", merged.get("records") instanceof final Number records && records.longValue() > 0
                ? summary.get("rests_on")
                : "not seen: no survey records read");
        return out;
    }

    // Every stream the build hasn't surveyed was read before this call: none left to search.
    private static Map<String, Object> nothingLeftToSearch(final String feed,
                                                           final SourceTypeRows.Row row,
                                                           final int surveyed,
                                                           final Map<String, Object> profile) {
        final long records = ((Number) profile.get("records_read")).longValue();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        result.put("streams_read", List.of());
        result.put("records_read", 0);
        result.put(FIND_ARG, entry("source_type", row.name(), "match", row.said(), "found", records > 0,
                "streams_read", 0, "profile", profile));
        result.put("hint", "No stream of feed '" + feed + "' is left to search: the build's survey has read every "
                           + "one (" + surveyed + "), and met " + records + " record(s) of source type '"
                           + row.name() + "'." + (records > 0
                ? ""
                : " It may not have arrived in the feed yet: a discovery index, or a later survey, would show it "
                  + "once it does. Tell the user so."));
        return result;
    }

    // What the search found: the row, whether its records were found, the streams that held them (with when they
    // were made, and how many of its records each), and the row's profile now.
    private static Map<String, Object> found(final Search search,
                                             final Reading reading,
                                             final Map<String, Object> profile,
                                             final Map<String, Object> counts) {
        final List<Map<String, Object>> holding = reading.perStream.stream()
                .filter(stream -> stream.get("records") instanceof final Number records && records.longValue() > 0)
                .map(stream -> entry("stream", stream.get("stream"), "created", stream.get("created"), "records",
                        stream.get("records")))
                .toList();
        final Map<String, Object> out = entry("source_type", search.row().name(), "match", search.row().said(),
                "found", reading.recordsRead > 0, "records_found", reading.recordsRead, "streams_read",
                reading.streamsRead().size(), "records_of_other_source_types", search.passedOver());
        out.put("streams_holding", holding);
        if (reading.recordsRead == 0) {
            final Map<String, Long> values = SourceTypeProfiles.valueCounts(counts);
            final List<String> top = values.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(VALUES_SAID)
                    .map(value -> value.getKey() + " (" + value.getValue() + ")")
                    .toList();
            out.put("values_held", top);
        }
        out.put("profile", profile);
        return out;
    }

    // What the agent tells the user of a search, and does next, in plain words.
    private static String findHint(final String feed,
                                   final String build,
                                   final Search search,
                                   final Reading reading,
                                   final Map<String, Object> found) {
        final String name = search.row().name();
        final int read = reading.streamsRead().size();
        final long others = search.passedOver();
        if (reading.recordsRead > 0) {
            final List<Object> streams = JsonValues.maps(found.get("streams_holding")).stream()
                    .map(stream -> stream.get("stream"))
                    .toList();
            return "Found " + reading.recordsRead + " record(s) of source type '" + name + "' in stream(s) "
                   + streams + " (" + read + " stream(s) read). They now count in the build's survey, so '" + name
                   + "' can be classified and translated like the other source types: tell the user where they "
                   + "were found, then carry on with the build's plan.";
        }
        if (search.named()) {
            return "The stream(s) given hold no record of source type '" + name + "' (" + search.row().said() + ") in "
                   + "the " + others + " record(s) read; the source type values they hold are in "
                   + "find.values_held. Tell the user, and ask for a stream that holds it, or offer to search the "
                   + "feed for it: " + ToolName.SURVEY_FEED.id() + " feed='" + feed + "' build='" + build + "' "
                   + FIND_ARG + "='" + name
                   + "'.";
        }
        if (reading.stopped() || search.older()) {
            final String why = reading.stopped()
                    ? "this session's time limit for a call stopped the search"
                    : "the feed has older streams still to read";
            return "No record of source type '" + name + "' yet in the " + read + " stream(s) read, newest first ("
                   + others + " record(s) of other source types); " + why + ". Call " + ToolName.SURVEY_FEED.id()
                   + " feed='" + feed
                   + "' build='" + build + "' " + FIND_ARG + "='" + name + "' again to carry on: the streams read "
                   + "are skipped.";
        }
        return "Not found: none of the " + read + " stream(s) read (every stream of the feed the build hadn't "
               + "surveyed, " + others + " record(s)) holds a record of source type '" + name + "' ("
               + search.row().said() + "). It may not have arrived in the feed yet: a discovery index, or a later "
               + "survey, would show it once it does. Tell the user so.";
    }

    // Each shape keeps the source type field's values its records had; a field read from a part's meta has the
    // part's attributes laid over each of its records, so the profiles and scopes read it as a record's.
    private static void keepSourceValues(final Shapes shapes, final String field, final PartAttributes attributes) {
        shapes.keepSourceValues(parsed -> SourceTypeFields.valueOf(parsed, field));
        if (SourceTypeMeta.isMeta(field)) {
            shapes.usePartFields((stream, part) -> attributes.fields(field, stream, part));
        }
    }

    // The source type field, as the user chose it: given now (source_type_field), kept by the survey, or found in the
    // first stream's head and put to the user in a form (or, with no forms, a needs_source_type_field result: nothing
    // surveyed yet). A survey with no build only reads, so nothing is asked. A part's meta attribute (meta:<Attribute>)
    // is offered beside the records' fields where format-backed ([SourceTypeHeaders]), and one the agent gives is
    // checked against the parts of the streams to be read. A field given before the user was ever asked is the agent's
    // word, not theirs (otherwise an agent passing 'none' unasked for a feed of five workloads leaves no source type
    // put to the user): where the census finds a candidate, the form is shown with the given answer suggested first.
    private SourceDecision decideSources(final ToolCall call,
                                         final ToolCallContext context,
                                         final Request request,
                                         final String feed,
                                         final Map<String, Object> keptSources,
                                         final Heads heads,
                                         final Asked asked,
                                         final long startedMs) {
        final Map<String, Object> kept = withAnswer(keptSources, request.build(), feed);
        final String keptField = kept.get(SourceTypeProfiles.FIELD) instanceof final String field
                ? field
                : null;
        final boolean keptNone = Boolean.FALSE.equals(kept.get("aggregated"));
        final String given = request.sourceTypeField() == null
                ? null
                : request.sourceTypeField().strip();
        if (given != null && takenAsSaid(context, request, feed, given, keptField, keptNone)) {
            return givenDecision(given, heads, asked, keptField, keptNone);
        }
        if (keptField != null || keptNone && !request.aggregated()) {
            final Map<String, Object> decision = new LinkedHashMap<>();
            for (final String key : List.of(SourceTypeProfiles.FIELD, "aggregated", SourceTypeProfiles.BY, "at",
                    SourceTypeProfiles.ROWS_PROPOSED, SourceTypeProfiles.WHOLE_FEED)) {
                if (kept.get(key) != null) {
                    decision.put(key, kept.get(key));
                }
            }
            return new SourceDecision(decision, keptField, null, false);
        }
        if (request.build() == null || Thread.currentThread().isInterrupted()) {
            return new SourceDecision(null, null, null, false);
        }
        // A feed with a registry (promoted beside it by an earlier build) has its field settled: not chosen again from
        // this head (otherwise the newest stream, a fifth of its records given a new source type, may put Operation
        // before Workload, and the build's scope match none of the sample's records).
        final Optional<String> registered = registryField(request.build(), feed)
                .flatMap(field -> SourceTypeMeta.isMeta(field)
                        ? Optional.of(field)
                        : spelt(field, heads.get()));
        if (registered.isPresent()) {
            return new SourceDecision(sourcesChosen(registered.get(), REGISTRY), registered.get(), null, false);
        }
        final List<SourceTypeFields.Candidate> found = SourceTypeFields.candidates(heads.get(),
                request.aggregated());
        // A part's header the agent gives is only suggested, as a field is: spelt as the parts spell it, refused where
        // none carries it.
        final String givenHeader = SourceTypeMeta.isMeta(given)
                ? metaField(given, asked)
                : null;
        // The parts' headers, offered beside the records' fields where format-backed.
        final HeaderRead headerRead = headerCandidates(heads, asked, givenHeader);
        if (found.isEmpty() && headerRead.offered().isEmpty() && givenHeader == null) {
            if (given != null) {
                // Nothing to put to the user: the field given is taken, as before there was a form to ask.
                return givenDecision(given, heads, asked, keptField, keptNone);
            }
            if (request.aggregated()) {
                throw new ToolRefusal("The user says feed '" + feed + "' aggregates several sources, but no field "
                                      + "of its records tells them apart by its values. Ask them which field says "
                                      + "each record's source, and call " + ToolName.SURVEY_FEED.id() + " again with "
                                      + SOURCE_TYPE_FIELD_ARG + " as they say.");
            }
            return new SourceDecision(null, null, null, false);
        }
        // Their values counted further into each stream than its head: a head of large records holds few, from a
        // stream's first minutes.
        final SourceValueCounts.Counted counted = SourceValueCounts.count(streamReader, found, heads.get(),
                heads.streamHeads, heads.read().streams().size(), SurveyFeedTool::timeIsUp);
        final List<SourceTypeFields.Candidate> candidates = new ArrayList<>(counted.candidates());
        final Map<String, SourceTypeHeaders.Header> headers = headerRead.shown(givenHeader);
        headers.values().forEach(header -> candidates.add(header.candidate()));
        final List<String> options = new ArrayList<>(candidates.stream()
                .map(SourceFieldForm::option)
                .toList());
        options.add(SourceTypeFields.NOT_AGGREGATED);
        // Keyed by the fields offered, not their labels: the values a label lists change as more is read.
        final List<String> offered = new ArrayList<>(candidates.stream().map(SourceTypeFields.Candidate::field)
                .toList());
        offered.add(SourceTypeFields.NOT_AGGREGATED);
        final String keyedBy = String.join("\n", offered) + "\n" + heads.said();
        // The agent's answer, given before the user was asked, offered first (the form's first option).
        if (given != null) {
            suggestFirst(givenHeader != null
                    ? givenHeader
                    : suggested(given, heads.get()), options, offered);
        }
        // The candidates' detail in a table shown before a short form: in Stroom AI's chat right above it, in this
        // call; for a client over /mcp first, the form on the call after. The table is told apart by the fields it
        // offers and what they were read from, not its counts.
        final String table = SourceFieldForm.table(candidates, counted, heads.get(), heads.said(),
                heads.canReadMore(), heads.read().indication(), headers);
        final Optional<Map<String, Object>> showing = SourceFieldForm.showing(call, context, buildRecords.get(),
                request.build(), feed, table, keyedBy, startedMs, heads.readMore());
        if (showing.isPresent()) {
            return new SourceDecision(null, null, showing.get(), false);
        }
        if (heads.read().widened()) {
            // Read wider than by default, as the user asked: the form they put aside to ask for it is shown again.
            consent.showAgain(context, ToolName.SURVEY_FEED.id(), SOURCE_FIELD_QUESTION);
        }
        if (context.userQuestions().canAsk()) {
            SourceFieldForm.shownBeforeForm(call, context.formTitled(SourceFieldForm.TITLE), buildRecords.get(),
                    request.build(), feed, table,
                    keyedBy);
        }
        final Optional<String> answer = consent.answer(call, context.formTitled(SourceFieldForm.TITLE),
                ToolName.SURVEY_FEED.id(),
                SourceFieldForm.message(feed), SOURCE_FIELD_QUESTION, options, heads.readMore(), offered,
                new Consent.Another("Another field", "Another field"));
        if (answer.isEmpty()) {
            final String why = consent.whyInChat(context, ToolName.SURVEY_FEED.id(), SOURCE_FIELD_QUESTION);
            // Told to ask in the chat: the field the agent gives next is the user's answer.
            consent.askInChat(context, ToolName.SURVEY_FEED.id(), SOURCE_FIELD_QUESTION);
            return new SourceDecision(null, null, needsSourceTypeField(why, feed, candidates, heads, given, headers),
                    false);
        }
        final String said = answer.get().strip();
        // An option, or a field's name (or a reading into held values), said whole: anything else (e.g. a question for
        // the agent) is put to the agent to answer, not taken for a field's name.
        if (Consent.exactly(said, ONE_SOURCE_ANSWERS).isPresent()) {
            return answered(request.build(), feed, new SourceDecision(sourcesChosen(null, "user"), null, null,
                    false));
        }
        final Optional<SourceTypeFields.Candidate> taken = candidates.stream()
                .filter(candidate -> chosenBy(candidate, said))
                .findFirst();
        // A part's header the user writes (meta:<Attribute>), as the parts spell it.
        final Optional<String> field = taken.map(SourceTypeFields.Candidate::field)
                .or(() -> SourceTypeMeta.isMeta(said)
                        ? Optional.of(metaField(said, asked))
                        : fieldSaid(said, heads.get()));
        if (field.isEmpty()) {
            throw consent.wroteInstead(context, ToolName.SURVEY_FEED.id(), SOURCE_FIELD_QUESTION, said,
                    "ask them in the chat which field "
                                                                               + "says each record's source (or "
                                                                               + "whether the feed is one source), "
                                                                               + "and call " + ToolName.SURVEY_FEED.id()
                                                                               + " again with "
                                                                               + SOURCE_TYPE_FIELD_ARG + " as they "
                                                                               + "say ('none' for one source). "
                                                                               + heads.readMore());
        }
        return answered(request.build(), feed, new SourceDecision(SourceTypeReadings.withRowsProposed(
                sourcesChosen(field.get(), "user"), field.get(), heads.get(), taken.orElse(null)), field.get(), null,
                false));
    }

    // The source type decision with the user's choice to translate the feed whole kept in it (whole_feed), where the
    // call gives it and there is a source type field.
    private static SourceDecision withWholeFeed(final SourceDecision sources, final boolean wholeFeed) {
        if (!wholeFeed || sources.field() == null || sources.decision() == null) {
            return sources;
        }
        final Map<String, Object> decision = new LinkedHashMap<>(sources.decision());
        decision.put(SourceTypeProfiles.WHOLE_FEED, entry("by", "user", "at", SurveyDoc.at(Instant.now())));
        return new SourceDecision(decision, sources.field(), sources.early(), sources.changed());
    }

    // The survey's own source types, else the user's answer to its form kept as they gave it, which the survey
    // hasn't kept yet (the call that asked ran out of time, say).
    private Map<String, Object> withAnswer(final Map<String, Object> keptSources,
                                           final String build,
                                           final String feed) {
        if (keptSources.get(SourceTypeProfiles.FIELD) != null || keptSources.get("aggregated") != null) {
            return keptSources;
        }
        final Map<String, Object> answer = buildRecords.get().sourceTypeAnswer(build, feed);
        if (answer.isEmpty()) {
            return keptSources;
        }
        final Map<String, Object> kept = new LinkedHashMap<>(keptSources);
        kept.putAll(answer);
        return kept;
    }

    // The user's answer to the source type field form, kept in the build's record before anything more is read: a call
    // that then runs out of time, or is refused, or stops for another form, doesn't lose it (kept only once the call
    // finished, it could be asked three times).
    private SourceDecision answered(final String build, final String feed, final SourceDecision decision) {
        buildRecords.get().rememberSourceTypeAnswer(build, feed, decision.decision());
        return decision;
    }

    // Whether a source_type_field given is the user's answer, taken as it is: the build has one kept (the user changing
    // it), a registry settles it, there is no build (nothing is asked), or the user was asked: the form put aside, too
    // large or answered in other words (forms), or the agent told to ask in the chat (no forms). Otherwise it is the
    // agent's word, a part's header too (e.g. meta:RemoteHost given unasked is not recorded as the user's).
    private boolean takenAsSaid(final ToolCallContext context,
                                final Request request,
                                final String feed,
                                final String given,
                                final String keptField,
                                final boolean keptNone) {
        if (keptField != null || keptNone || request.build() == null
            || registryField(request.build(), feed).isPresent()) {
            return true;
        }
        return context.userQuestions().canAsk()
                ? consent.takesChatAnswer(context, ToolName.SURVEY_FEED.id(), SOURCE_FIELD_QUESTION)
                : consent.wasAskedInChat(context, ToolName.SURVEY_FEED.id(), SOURCE_FIELD_QUESTION);
    }

    // The source type field given (source_type_field) taken: one source, a part's meta attribute, or a field or
    // reading of the records.
    private static SourceDecision givenDecision(final String given,
                                                final Heads heads,
                                                final Asked asked,
                                                final String keptField,
                                                final boolean keptNone) {
        if (saysOneSource(given)) {
            return new SourceDecision(sourcesChosen(null, "user"), null, null, keptField != null);
        }
        final String field = SourceTypeMeta.isMeta(given)
                ? metaField(given, asked)
                : givenField(given, heads.get());
        return new SourceDecision(SourceTypeReadings.withRowsProposed(sourcesChosen(field, "user"), field,
                heads.get(), null), field, null, keptField != null && !keptField.equals(field) || keptNone);
    }

    /// Whether a source_type_field given is another field than the one the survey kept (or another answer: one source
    /// for a field, a field for one source): the survey starts afresh under it. Read by its spelling alone, before any
    /// record is read: `.` and `>` alike, any case, spaces ignored, and a bare name the same as a kept field or reading
    /// ending in it (`appender_ref` is `event>appender_ref`).
    ///
    /// @param given The source_type_field given, or null.
    /// @param kept  The survey state's source types, or empty.
    /// @return True if the given field is another one than the survey kept; false when none is given or kept.
    static boolean sourceTypeFieldChanged(final String given, final Map<String, Object> kept) {
        if (NullSafe.isBlankString(given)) {
            return false;
        }
        final String keptField = JsonValues.text(kept.get(SourceTypeProfiles.FIELD));
        final boolean keptNone = Boolean.FALSE.equals(kept.get("aggregated"));
        if (saysOneSource(given)) {
            return !keptField.isBlank();
        }
        if (keptField.isBlank()) {
            return keptNone;
        }
        final String said = spellingOf(given);
        final String was = spellingOf(keptField);
        return !said.equals(was) && !was.endsWith("." + said);
    }

    // A field's spelling as compared: any case, '.' and '>' alike, its white space normalised (inner spaces kept:
    // 'Host Name' isn't 'HostName').
    private static String spellingOf(final String field) {
        return FieldNames.normalise(field).toLowerCase(Locale.ROOT).replace('>', '.');
    }

    // What the agent is told of a source type field changed: the survey starts afresh under it.
    private static String fieldChangedSaid(final Map<String, Object> before, final String now) {
        final String was = JsonValues.text(before.get(SourceTypeProfiles.FIELD));
        final String wasSaid = was.isBlank()
                ? "none (one source)"
                : "'" + was + "'";
        final String nowSaid = now == null
                ? "none (one source)"
                : "'" + now + "'";
        return "The source type field changed from " + wasSaid + " to " + nowSaid + ": the build's sample is "
               + "surveyed again under it from the start (the source type census first). The source types counted "
               + "by the old field, and the group chosen from them, no longer apply: record_source_types lists the "
               + "new field's source types and the user chooses the build's group again.";
    }

    // The records' field (or reading) a source_type_field given names, as they spell it.
    private static String givenField(final String given, final List<Map<String, Object>> records) {
        return spelt(given, records).orElseThrow(() -> new ToolRefusal(
                SOURCE_TYPE_FIELD_ARG + " '" + given + "' names no field of the records: they have "
                + new TreeSet<>(fieldsOf(records)) + ". Ask the user which one they meant."));
    }

    // The parts' headers read for the source type field candidates: the meta of the parts of the streams whose heads
    // were read (up to HEADER_PARTS, spread through each stream as the survey reads them), and, only where a header
    // could be format-backed or the agent gave one, the start of each part's records for its format (a stream's first
    // part from its head, read already).
    private HeaderRead headerCandidates(final Heads heads, final Asked asked, final String givenHeader) {
        final List<PartAt> where = new ArrayList<>();
        final List<Map<String, String>> attributes = new ArrayList<>();
        final Map<Long, RawHead> firstParts = new HashMap<>();
        for (final SourceValueCounts.Head head : heads.streamHeads) {
            final long stream = head.stream().getId();
            firstParts.put(stream, head.raw());
            final int most = Math.min(asked.maxParts(), HEADER_PARTS - where.size());
            if (most <= 0 || timeIsUp()) {
                break;
            }
            for (final int part : PartSampler.spread(Math.max(1, head.raw().parts()), most)) {
                where.add(new PartAt(stream, part));
                attributes.add(asked.attributes().of(stream, part));
            }
        }
        if (where.isEmpty() || givenHeader == null && SourceTypeHeaders.worthReading(attributes).isEmpty()) {
            return new HeaderRead(List.of(), List.of());
        }
        final List<SourceTypeHeaders.Part> parts = new ArrayList<>();
        for (int i = 0; i < where.size(); i++) {
            final PartAt at = where.get(i);
            parts.add(new SourceTypeHeaders.Part(attributes.get(i), timeIsUp()
                    ? null
                    : partFormat(at.stream(), at.part(), firstParts.get(at.stream()))));
        }
        return new HeaderRead(parts, SourceTypeHeaders.formatBacked(parts));
    }

    // The format of a part's records, from the start of its text: a stream's first part from its head, read already;
    // null where it can't be read or told.
    private String partFormat(final long stream, final int part, final RawHead head) {
        try {
            final RawHead read = part == 0 && head != null
                    ? head
                    : streamReader.readHead(stream, part, FORMAT_CHARS);
            String text = read.text();
            boolean cut = read.truncated();
            if (text.length() > FORMAT_CHARS) {
                final int lineEnd = text.lastIndexOf('\n', FORMAT_CHARS);
                text = text.substring(0, lineEnd > 0
                        ? lineEnd + 1
                        : FORMAT_CHARS);
                cut = true;
            }
            return text.isBlank()
                    ? null
                    : RecordSplitter.split(text, FORMAT_RECORDS, cut).format();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No format of stream {} part {}: {}", stream, part, e.getMessage()));
            return null;
        }
    }

    // A part's meta attribute named (meta:<Attribute>), as the parts spell it.
    private static String metaField(final String given, final Asked asked) {
        if (SourceTypeReading.isReading(given)) {
            throw new ToolRefusal(SOURCE_TYPE_FIELD_ARG + " '" + given + "': a stream meta attribute is read "
                                  + "whole, never stepped into or tried in turn with another reading.");
        }
        return asked.attributes().field(given, asked.streams(), asked.maxParts());
    }

    // The field the agent's answer, given before the user was asked, names: one source, or a field or reading of the
    // records as they spell it.
    private static String suggested(final String given, final List<Map<String, Object>> records) {
        return saysOneSource(given)
                ? SourceTypeFields.NOT_AGGREGATED
                : givenField(given, records);
    }

    /// The agent's answer, given before the user was asked, put first among the source type field form's options
    /// (added where it is none of them), the options and the fields offered kept in step.
    ///
    /// @param field   The field the answer names, as the records (or the parts' headers) spell it, or
    ///                [SourceTypeFields#NOT_AGGREGATED] for one source.
    /// @param options The form's options, changed in place.
    /// @param offered The fields offered, one for each option, changed in place.
    /// @return The option suggested, as the form shows it.
    static String suggestFirst(final String field,
                               final List<String> options,
                               final List<String> offered) {
        final int at = offered.indexOf(field);
        final String option = at >= 0
                ? options.remove(at)
                : field;
        if (at >= 0) {
            offered.remove(at);
        }
        options.addFirst(option);
        offered.addFirst(field);
        return option;
    }

    // True if the user's answer is the candidate's option: as shown now, or as shown when they answered, its values
    // since read again (`field (a, b)`, now `field (a, b, c)`).
    private static boolean chosenBy(final SourceTypeFields.Candidate candidate, final String said) {
        if (said.equalsIgnoreCase(candidate.label())) {
            return true;
        }
        final String head = candidate.field() + " (";
        return said.length() > head.length() && said.regionMatches(true, 0, head, 0, head.length())
               && said.endsWith(")");
    }

    // Whether the user's words say the feed is one source.
    private static boolean saysOneSource(final String said) {
        final String text = said.strip().toLowerCase(Locale.ROOT);
        return SourceTypeFields.NOT_AGGREGATED.equalsIgnoreCase(said.strip()) || Set.of("none", "no", "one source",
                "not aggregated", "-").contains(text) || text.startsWith("not an aggregated")
               || text.startsWith("not aggregated");
    }

    // A field the user wrote in the form, as the records spell it, or a reading into held values; empty for words
    // that are neither, including a reading the tools don't take (a question, say, that holds a '|' or a '+').
    private static Optional<String> fieldSaid(final String said, final List<Map<String, Object>> records) {
        try {
            return spelt(said, records);
        } catch (final ToolRefusal e) {
            LOGGER.debug(() -> LogUtil.message("'{}' isn't a reading the tools take: {}", said, e.getMessage()));
            return Optional.empty();
        }
    }

    // A field the user named, as the records spell it (matched ignoring case), or a reading into held values
    // (SourceTypeReadings); the name as given when the head holds no structured records to check it against.
    private static Optional<String> spelt(final String given, final List<Map<String, Object>> records) {
        return SourceTypeReadings.spelt(given, records, SOURCE_TYPE_FIELD_ARG);
    }

    private static Set<String> fieldsOf(final List<Map<String, Object>> records) {
        final Set<String> names = new LinkedHashSet<>();
        records.forEach(record -> names.addAll(record.keySet()));
        return names;
    }

    private static Map<String, Object> sourcesChosen(final String field, final String by) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (field == null) {
            out.put("aggregated", false);
        } else {
            out.put(SourceTypeProfiles.FIELD, field);
        }
        out.put(SourceTypeProfiles.BY, by);
        out.put("at", SurveyDoc.at(Instant.now()));
        return out;
    }

    /// @param records The records read from the heads of the streams.
    /// @param streams The streams read.
    /// @param spread  True when they were picked spread over the feed's life (not named by id).
    /// @param picked  Every stream the call picked, the newest among them.
    /// @return What the source type candidates were read from, in plain words, e.g. `the first 1,000 records of 1
    /// stream (the newest, 42)`, or `the first records of 5 streams spread over the feed's life (4,000 records)`.
    static String readSaid(final int records,
                           final List<Meta> streams,
                           final boolean spread,
                           final List<Meta> picked) {
        return readSaid(records, streams, spread
                ? FEED_LIFE
                : null, picked);
    }

    /// @param records The records read from the heads of the streams.
    /// @param streams The streams read.
    /// @param over    What they were picked spread over (e.g. [#FEED_LIFE], or the build's sample), or null when
    ///                they were named by id.
    /// @param picked  Every stream the call picked, the newest among them.
    /// @return What the source type candidates were read from, in plain words, e.g. `the first 1,000 records of 1
    /// stream (the newest, 42)`, or `the first records of 5 streams spread over the feed's life (4,000 records)`.
    static String readSaid(final int records,
                           final List<Meta> streams,
                           final String over,
                           final List<Meta> picked) {
        final String count = String.format(Locale.ROOT, "%,d", records) + " record" + (records == 1
                ? ""
                : "s");
        if (streams.size() == 1) {
            final Meta stream = streams.getFirst();
            final boolean newest = picked.stream().allMatch(other -> other.getCreateMs() <= stream.getCreateMs());
            return "the first " + count + " of 1 stream (" + (newest
                    ? "the newest, "
                    : "") + stream.getId() + ")";
        }
        return "the first records of " + (over != null
                ? streams.size() + " streams spread over " + over
                : "streams " + streams.stream().map(meta -> String.valueOf(meta.getId()))
                        .collect(Collectors.joining(", "))) + " (" + count + ")";
    }

    // The streams the source type and kind fields are chosen from, and the records read from each one's head. By
    // default CANDIDATE_STREAMS of those picked, spread over them: the first of a spread over the feed's life
    // (FeedSampling.pickSpread), or spread by time over a window's or the build's sample's (otherwise a 24-hour
    // sample's candidates may all come from its 5 oldest streams), sharing CANDIDATE_RECORDS between them (otherwise an
    // aggregated feed's newest stream alone may offer a source field with 2 of its 5 values). Wider as
    // max_records_per_stream (each stream's) says, and, outside a build's sample, max_streams (the records still
    // shared): the user asked for more to be read before answering. In a build, max_streams is its sample's. In the
    // build's sample, as many streams as `bySize` says, spread over it (SurveySamples.candidateStreams).
    private static CandidateRead candidateRead(final Request request,
                                               final List<Meta> streams,
                                               final String spreadOver,
                                               final boolean moreStreams,
                                               final boolean byTime,
                                               final Integer bySize) {
        final int most = bySize != null
                ? bySize
                : request.maxStreamsGiven() && !byTime
                        ? request.maxStreams()
                        : CANDIDATE_STREAMS;
        final List<Meta> read = byTime
                ? SurveySamples.spread(streams, most)
                : List.copyOf(streams.subList(0, Math.min(most, streams.size())));
        final int byDefault = Math.max(1, CANDIDATE_RECORDS / Math.max(1, Math.min(CANDIDATE_STREAMS,
                streams.size())));
        final int perStream = request.maxRecords() != null
                ? request.maxRecords()
                : Math.max(1, CANDIDATE_RECORDS / Math.max(1, read.size()));
        final boolean widened = bySize == null && read.size() > CANDIDATE_STREAMS || request.maxRecords() != null
                                                                                 && request.maxRecords() > byDefault;
        return new CandidateRead(read, perStream, spreadOver, widened, moreStreams || read.size() < streams.size(),
                byTime, bySize != null);
    }

    // About what reading a candidate stream's head costs, in bytes: its first part's size up to the most read of a
    // part, averaged over a few streams spread over them (the most read where a size can't be told).
    private long candidateBytes(final List<Meta> streams, final Limits limits) {
        long sum = 0;
        int counted = 0;
        for (final Meta meta : SurveySamples.spread(streams, SurveySamples.MEASURED)) {
            final long size = partSize(meta.getId(), 0);
            sum += size > 0
                    ? Math.min(size, limits.maxChars())
                    : limits.maxChars();
            counted++;
        }
        return counted == 0
                ? limits.maxChars()
                : Math.max(1, sum / counted);
    }

    // What the streams the candidates are read from were picked spread over, in words: the feed's life, a window, or
    // the build's sample; null for streams named by id.
    private static String spreadOver(final List<Meta> chosen, final WindowRead windowRead) {
        if (!chosen.isEmpty()) {
            return null;
        }
        return windowRead == null
                ? FEED_LIFE
                : windowRead.window().said();
    }

    // With no form shown: the agent asks the user which field, in the chat (why: no form can be shown, the form
    // couldn't be, or the user put it aside for the chat).
    private static Map<String, Object> needsSourceTypeField(final String why,
                                                            final String feed,
                                                            final List<SourceTypeFields.Candidate> candidates,
                                                            final Heads heads,
                                                            final String given,
                                                            final Map<String, SourceTypeHeaders.Header> headers) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        result.put("status", "needs_source_type_field");
        result.put("candidates", candidates.stream().map(candidate -> {
            final Map<String, Object> json = new LinkedHashMap<>(SourceTypeReadings.json(candidate));
            final SourceTypeHeaders.Header header = headers.get(candidate.field());
            if (header != null) {
                // A part's header: its values counted by the parts holding them.
                json.remove("records");
                json.put("parts", header.carried());
            }
            json.put("told_apart_by", header != null
                    ? header.evidence()
                    : SourceTypeEvidence.of(heads.get(), candidate.field()).json());
            return json;
        }).toList());
        result.put("candidates_read_from", heads.said());
        SourceTypeReadings.heldHint(candidates).ifPresent(hint -> result.put("held", hint));
        final String notTaken = given == null
                ? ""
                : SOURCE_TYPE_FIELD_ARG + " '" + given + "' wasn't taken: the user hasn't been asked yet. ";
        result.put("hint", notTaken + why + ". Nothing was surveyed yet. The feed looks like it aggregates several "
                           + "sources: the records of each value of these fields differ in their fields or "
                           + "messages. Ask the user in the chat which field says each record's source (show them "
                           + "the candidates, their values and what tells them apart, told_apart_by), or whether "
                           + "the feed is one source, then call " + ToolName.SURVEY_FEED.id() + " again with "
                           + SOURCE_TYPE_FIELD_ARG + " as they said ('none' for one source). Don't choose for "
                           + "them. " + heads.readMore());
        return result;
    }

    // A survey with no build: a field that looks like a source type field is said, with the offer of an
    // assessment build to keep what the survey finds.
    private static void noteAggregated(final Map<String, Object> result, final String feed, final Heads heads) {
        final List<SourceTypeFields.Candidate> candidates = heads.peekedAlready()
                ? SourceTypeFields.candidates(heads.get(), false)
                : List.of();
        if (!candidates.isEmpty()) {
            result.put("aggregated_feed", "The records' " + candidates.getFirst().label() + " looks like it says "
                                          + "which source each came from: the feed may aggregate several sources.");
        }
        result.put("no_build", "Nothing of this survey is kept: it has no build. To keep it (and, for an "
                               + "aggregated feed, a registry of its source types with their profiles), offer the "
                               + "user an assessment build: start_onboarding source_name=<the feed> "
                               + "kind=assessment feed='" + feed + "', then survey_feed build=<it>. Declined, show "
                               + "this survey in the chat.");
    }

    // The source types of the result as the agent reads them: the field, and the records read of each value this
    // call; the full counts are in the survey doc.
    private static Map<String, Object> withSourcesSaid(final Map<String, Object> result,
                                                       final String build,
                                                       final String feed) {
        if (!(result.get(SourceTypeProfiles.STATE_KEY) instanceof final Map<?, ?> counted)) {
            return result;
        }
        final Map<String, Object> said = new LinkedHashMap<>();
        final Map<String, Object> state = JsonValues.mapOrEmpty(counted);
        if (state.get(SourceTypeProfiles.FIELD) == null) {
            said.put("aggregated", false);
            said.put("by", state.get(SourceTypeProfiles.BY));
            result.put(SourceTypeProfiles.STATE_KEY, said);
            return result;
        }
        said.put("field", state.get(SourceTypeProfiles.FIELD));
        said.put("by", state.get(SourceTypeProfiles.BY));
        final Map<String, Long> counts = SourceTypeProfiles.valueCounts(state);
        final Map<String, Long> top = new LinkedHashMap<>();
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(20)
                .forEach(entry -> top.put(entry.getKey(), entry.getValue()));
        said.put("records_read_by_value", top);
        if (SourceTypeProfiles.mixedEnvelopes(state)) {
            // Source types in envelopes of more than one format: each one's, as one pipeline parses one.
            final Map<String, String> envelopes = SourceTypeProfiles.envelopeByValue(state);
            final Map<String, String> byValue = new LinkedHashMap<>();
            top.keySet().stream().filter(envelopes::containsKey).forEach(value -> byValue.put(value,
                    envelopes.get(value)));
            said.put("formats_by_value", byValue);
        }
        said.put("registry", "the build's source types step: record_source_types build='" + build + "' feed='"
                             + feed + "' profiles each source type and writes the registry, '"
                             + SourceTypeRegistry.docName(feed) + "'");
        result.put(SourceTypeProfiles.STATE_KEY, said);
        return result;
    }

    // Each part the profiles counted records of, and its size, for their estimates.
    private Map<String, Long> partSizes(final SourceTypeProfiles profiles) {
        final Map<String, Long> sizes = new LinkedHashMap<>();
        for (final String key : profiles.partsRead()) {
            final int colon = key.indexOf(':');
            final long size = partSize(Long.parseLong(key.substring(0, colon)),
                    Integer.parseInt(key.substring(colon + 1)));
            if (size > 0) {
                sizes.put(key, size);
            }
        }
        return sizes;
    }

    // The user's kind fields as the records spell them; refused when the records have none of them.
    private static List<String> asTheRecordsSpellThem(final List<String> given,
                                                      final Optional<KindFields.Choice> peeked) {
        if (peeked.isEmpty() || KindFields.oneKind(given)) {
            return given;
        }
        final List<String> spelt = KindFields.asRecordsSpellThem(given, peeked.get().recordFields());
        if (spelt.isEmpty()) {
            throw new ToolRefusal(KIND_FIELD_ARG + " " + given + " names no field of the records: they have "
                                  + new TreeSet<>(peeked.get().recordFields()) + ". Ask the user which one they "
                                  + "meant.");
        }
        return spelt;
    }

    private static Map<String, Object> kindsKept(final List<String> fields, final String by) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("fields", List.copyOf(fields));
        out.put("by", by);
        return out;
    }

    // The kind fields the first stream's start suggests, the source type field aside (kinds are told apart within
    // source types); empty for text, or when it can't be read.
    private static Optional<KindFields.Choice> kindChoice(final Heads heads, final String sourceField) {
        final List<Map<String, Object>> records = heads.get();
        if (records.isEmpty()) {
            return Optional.empty();
        }
        if (sourceField == null) {
            return Optional.of(KindFields.choose(records));
        }
        // A reading's fields read whole are set aside; a held value's names aren't kind fields of the record.
        final SourceTypeReading reading = SourceTypeReading.cached(sourceField);
        final Set<String> aside = reading == null
                ? Set.of(sourceField)
                : reading.paths().stream()
                        .filter(path -> path.held().isEmpty())
                        .map(SourceTypeReading.Path::field)
                        .collect(Collectors.toSet());
        final List<Map<String, Object>> without = records.stream()
                .map(record -> {
                    final Map<String, Object> copy = new LinkedHashMap<>(record);
                    copy.keySet().removeAll(aside);
                    return copy;
                })
                .toList();
        return Optional.of(KindFields.choose(without));
    }

    // Each stream's records at its translation's input, as one whole head a stream (a part), for a build reading
    // them there ([TranslationInputs]); none for any other.
    private Map<Long, RawHead> translationInputHeads(final ToolCallContext context,
                                                     final String build,
                                                     final List<Meta> streams) {
        final Optional<TranslationInputs.At> at = translationInputs == null
                ? Optional.empty()
                : translationInputs.get().forBuild(build);
        if (at.isEmpty()) {
            return Map.of();
        }
        final Map<Long, RawHead> heads = new LinkedHashMap<>();
        translationInputs.get().texts(context, at.get(), streams.stream().map(Meta::getId).toList(),
                        TranslationInputs.SURVEY_RECORDS)
                .forEach((stream, text) -> heads.put(stream, new RawHead(text.text(), false, 1)));
        return heads;
    }

    // The starts of the streams the candidates are read from, their records parsed and put together, each kept for
    // the survey to read on from (a head read already is surveyed, however late, so the call's time ends the reading
    // after the first); each stream read added to those given.
    private List<Map<String, Object>> peekRecords(final Heads heads,
                                                  final Limits limits,
                                                  final Map<Long, RawHead> peeked) {
        final List<Map<String, Object>> records = new ArrayList<>();
        final int perStream = heads.read().perStream();
        for (final Meta stream : heads.read().streams()) {
            if (Thread.currentThread().isInterrupted() || !heads.readFrom.isEmpty() && timeIsUp()) {
                break;
            }
            final RecordSplitter.Chunk chunk = peekRecords(stream, perStream, limits, peeked);
            final List<Map<String, Object>> parsed = chunk == null
                    ? List.of()
                    : chunk.parsed().stream().filter(Objects::nonNull).toList();
            records.addAll(parsed);
            heads.readFrom.add(stream);
            if (peeked.get(stream.getId()) != null) {
                heads.streamHeads.add(new SourceValueCounts.Head(stream, peeked.get(stream.getId()), chunk));
            }
            if (parsed.size() >= perStream || NullSafe.test(peeked.get(stream.getId()), RawHead::truncated)) {
                heads.cut();
            }
        }
        return records;
    }

    // A stream's start, split into records, when they are structured (delimited, JSON, key=value) and some parsed;
    // null for text, or when it can't be read.
    private RecordSplitter.Chunk peekRecords(final Meta stream,
                                                  final int maxRecords,
                                                  final Limits limits,
                                                  final Map<Long, RawHead> peeked) {
        try {
            final RawHead head = peeked.containsKey(stream.getId())
                    ? peeked.get(stream.getId())
                    : streamReader.readHead(stream.getId(), 0, limits.maxChars());
            peeked.put(stream.getId(), head);
            final RecordSplitter.Chunk chunk = RecordSplitter.split(head.text(), maxRecords, head.truncated());
            final List<Map<String, Object>> parsed = NullSafe.list(chunk.parsed()).stream()
                    .filter(Objects::nonNull)
                    .toList();
            return parsed.isEmpty() || !KindFields.structured(chunk.format())
                    ? null
                    : chunk;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No kind fields from stream {}: {}", stream.getId(), e.getMessage()));
            return null;
        }
    }

    // Whether nothing of the survey is read: no survey state, or one with no stream read and no kind of event found
    // (the source type census alone).
    static boolean nothingRead(final Map<String, Object> state) {
        return state == null || (JsonValues.listOrEmpty(state.get("streams_read")).isEmpty()
                                 && JsonValues.mapOrEmpty(state.get("shapes")).isEmpty());
    }

    // The streams the survey state says were read only in part, less those whose parts the user settled (read to
    // their end, or chose to stop), and those too big to read further that they chose to stop at.
    private static List<Long> unsettled(final Map<String, Object> state) {
        if (state == null) {
            return List.of();
        }
        final Map<Long, Boolean> settled = new LinkedHashMap<>();
        depthOf(state).values().forEach(part -> settled.merge(part.stream(), part.settled(), Boolean::logicalAnd));
        final Set<Long> stopped = stoppedStreams(state);
        return JsonValues.listOrEmpty(state.get(SurveyDoc.STREAMS_IN_PART)).stream()
                .map(id -> ((Number) id).longValue())
                .filter(id -> !settled.getOrDefault(id, false) && !stopped.contains(id))
                .toList();
    }

    // The streams too big to read further in a call that the user chose to stop at.
    private static Set<Long> stoppedStreams(final Map<String, Object> state) {
        final Set<Long> out = new TreeSet<>();
        if (state != null) {
            JsonValues.listOrEmpty(state.get(SurveyDoc.STOPPED_STREAMS))
                    .forEach(id -> out.add(((Number) id).longValue()));
        }
        return out;
    }

    // The user goes ahead with the build's survey as it is (otherwise a feed of some 950 streams that can't be covered
    // leaves nowhere to record the user's choice to go ahead with a limited sample, and the agent keeps surveying).
    // Confirmed in a form, or as they said in the chat; reads nothing; the survey is then covered as far as they chose.
    private Map<String, Object> acceptAsIs(final ToolCall call,
                                           final ToolCallContext context,
                                           final Request request,
                                           final String feed,
                                           final SurveyRecord record,
                                           final Map<String, Object> state,
                                           final Integer fewer) {
        if (request.build() == null || state == null) {
            throw new ToolRefusal("Nothing surveyed yet" + (request.build() == null
                    ? ": give build"
                    : " for feed '" + feed + "' in build '" + request.build() + "'") + ": survey it first, then the "
                                  + "user may go ahead with it as it is.");
        }
        final int read = JsonValues.listOrEmpty(state.get("streams_read")).size();
        final int kinds = JsonValues.mapOrEmpty(state.get("shapes")).size();
        final List<Long> inPart = unsettled(state);
        // A build's sample: going ahead stops it early, kept with the sample.
        final SurveySamples.Kept sample = samples == null
                ? null
                : buildRecords.get().surveySample(request.build(), feed).map(SurveySamples.Kept::of).orElse(null);
        final SampleGate.Progress sampleRead = sample == null
                ? null
                : SampleGate.progress(sample, List.of(state), SurveySamples.streamsOf(this::find, feed, sample));
        final String said = sampleRead != null
                ? sampleRead.readSaid() + ", " + kinds + " kind(s) of event found"
                : read + " stream(s) of feed '" + feed + "' surveyed, " + kinds + " kind(s) of event found"
                  + (inPart.isEmpty()
                        ? ""
                        : ", stream(s) " + idsSaid(inPart) + " read only in part");
        final String given = request.acceptAsIs().strip();
        // Where no form can be shown, or this one couldn't be, accept_as_is is what the user said in the chat; 'true'
        // is their yes once the agent was told to ask them (otherwise 'true' is taken for "ask them" every time, so
        // the user's yes is asked for again for ever), and before that, the agent's wish to go ahead, put to them.
        final boolean inChat = consent.takesChatAnswer(context, ToolName.SURVEY_FEED.id(), ACCEPT_QUESTION);
        final Optional<String> answer;
        if (inChat && (!"true".equalsIgnoreCase(given) || consent.wasAskedInChat(context, ToolName.SURVEY_FEED.id(),
                ACCEPT_QUESTION))) {
            answer = Optional.of(given);
        } else if (inChat) {
            answer = Optional.empty();
        } else {
            answer = consent.answer(call, context.formTitled("Survey coverage"), ToolName.SURVEY_FEED.id(),
                    said + ". Going ahead with the survey as it is, kinds of "
                                                         + "event only in streams not read go to the mapping's "
                                                         + "catch-all rules, until the coverage review finds them "
                                                         + "after processing.", ACCEPT_QUESTION, List.of(ACCEPT,
                    KEEP_SURVEYING));
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", feed);
        if (answer.isEmpty()) {
            consent.askInChat(context, ToolName.SURVEY_FEED.id(), ACCEPT_QUESTION);
            result.put("status", "needs_user");
            if (inPart.size() > Consent.LINES_SHOWN) {
                result.put("read_in_part", inPart);
            }
            result.put("hint", consent.whyInChat(context, ToolName.SURVEY_FEED.id(), ACCEPT_QUESTION)
                    + ". Ask the user in the chat "
                               + "whether to go ahead with the survey as it is (" + said + "), then call "
                               + ToolName.SURVEY_FEED.id()
                               + " again with " + ACCEPT_ARG + " as they said ('true' for their yes).");
            return result;
        }
        final String answered = answer.get();
        if (!inChat && Consent.exactly(answered, GO_AHEAD_ANSWERS).isEmpty()
            && Consent.exactly(answered, KEEP_SURVEYING_ANSWERS).isEmpty()) {
            // Words in the form that are neither answer, whole (e.g. a question for the agent): put to the agent, not
            // taken for keeping on surveying.
            throw consent.wroteInstead(context, ToolName.SURVEY_FEED.id(), ACCEPT_QUESTION, answered,
                    "ask them in the chat whether to go "
                                                                         + "ahead with the survey as it is ("
                                                                         + said + "), and call "
                                                                         + ToolName.SURVEY_FEED.id() + " again "
                                                                         + "with " + ACCEPT_ARG + " as they say "
                                                                         + "('true' for their yes).");
        }
        if (!agreesToGoAhead(answered)) {
            result.put("user_says", answered);
            result.put("hint", "The user wants the survey to go on: call " + ToolName.SURVEY_FEED.id() + " build="
                    + request.build()
                               + " until it is covered.");
            return result;
        }
        result.put("streams_read", List.of());
        result.put("records_read", 0);
        result.put("saturated", true);
        result.put("coverage", "covered as far as the user chose: they went ahead with the survey as it is (" + said
                               + ")");
        final String at = FeedSampling.iso(System.currentTimeMillis());
        result.put(SurveyDoc.ACCEPTED, entry("at", at, "streams_read", read));
        if (sample != null) {
            // Kept with the sample in the build's record: nothing read since, nor a stream deleted, undoes it.
            final Map<String, Object> stopped = sample.stoppedEarly(at, sampleRead.read().size(),
                    sampleRead.total());
            buildRecords.get().rememberSurveySample(request.build(), feed, stopped);
            result.put(SAMPLE, SurveySamples.Kept.of(stopped).reply());
            result.put("coverage", "covered as far as the user chose: they stopped the build's sample early ("
                                   + said + ")");
        }
        result.put("kinds", List.of());
        result.put("new_kinds", 0);
        result.put("locations", List.of());
        result.put("hint", "The user went ahead with the survey as it is: go on with the plan (build_status). "
                           + "review_coverage after processing finds any kind of event the survey didn't see.");
        return keep(context, new SurveyRecords(request.build(), record, state, request.examples(), fewer),
                result, Map.of());
    }

    // Whether the user's answer goes ahead: the button, or their own yes.
    private static boolean agreesToGoAhead(final String answer) {
        return ACCEPT.equalsIgnoreCase(answer.strip()) || Consent.saysYes(answer);
    }

    // Streams read only in part for which reading deeper isn't offered (past the parts a call reads, records over
    // several lines, a call's time cut, or the most a call reads): put to the user once the survey has had to read them
    // whole (given by id, or the feed's last), to stop and accept them as read or step records further in; stopping is
    // kept, and settles them (otherwise streams of 20,000-30,000 records that can never be reported read whole leave
    // the user's choice to stop nowhere to go, and the agent told to raise max_chars_per_stream).
    private void settleInPart(final ToolCall call,
                              final ToolCallContext context,
                              final Request request,
                              final Map<String, Object> result,
                              final Reading reading,
                              final List<SurveyDepth.Part> depth,
                              final Map<String, Object> state,
                              final boolean wholeOnly) {
        if (!wholeOnly || reading.stopped()) {
            return;
        }
        final Set<Long> deep = new TreeSet<>();
        depth.forEach(part -> deep.add(part.stream()));
        final Set<Long> stoppedBefore = stoppedStreams(state);
        final List<Long> other = reading.perStream.stream()
                .filter(stream -> Boolean.TRUE.equals(stream.get("head_only")))
                .map(stream -> ((Number) stream.get("stream")).longValue())
                .filter(id -> !deep.contains(id) && !stoppedBefore.contains(id))
                .toList();
        final boolean depthOpen = depth.stream().anyMatch(part -> !part.settled());
        if (other.isEmpty()) {
            // Every stream read in part is read deeper or stopped at before: covered once no part is left open.
            if (!depthOpen && !stoppedBefore.isEmpty() && !Boolean.TRUE.equals(result.get("saturated"))) {
                result.put("saturated", true);
                result.put("coverage", "covered as far as the user chose: stream(s) " + stoppedBefore + " read only "
                                       + "in part, too big to read further in a call, and they chose to stop there");
            }
            return;
        }
        final String said = inPartSaid(reading, other, false);
        // The read_deeper answer only when it answers this question (stop, or step): "1,000 more" was for parts that
        // can be read deeper.
        final String given = NullSafe.string(request.readDeeper()).strip();
        final boolean answersThis = SurveyDepth.decide(given).stop() || STOP_THERE.equalsIgnoreCase(given)
                                    || given.toLowerCase(Locale.ROOT).contains("step");
        final Optional<String> answer = answersThis
                ? Optional.of(given)
                : consent.answer(call, context.formTitled("Survey depth"), ToolName.SURVEY_FEED.id(),
                ShownAgain.message(call, context,
                                consent, "The survey read only part of these streams, too big to read whole in one "
                                         + "go:\n\n- " + String.join("\n- ", inPartEach(reading, other)),
                                "a short form asks the user whether to stop there or step further in.",
                                "The survey read only part of " + other.size() + " stream(s), too big to read whole "
                                + "in one go (shown above). Kinds of event that only appear later in them haven't "
                                + "been seen."),
                        STOP_QUESTION, List.of(STOP_THERE, STEP_FURTHER));
        if (answer.isEmpty()) {
            result.put("coverage", "NOT COVERED: " + said + " The user decides whether to stop and accept them as "
                                   + "read, or step records further in first.");
            result.put("hint", consent.whyInChat(context, ToolName.SURVEY_FEED.id(), STOP_QUESTION)
                    + ". Ask the user in the chat whether "
                               + "to stop and accept stream(s) " + other + " as read, "
                               + "or step records further in first, then call " + ToolName.SURVEY_FEED.id()
                               + " again with stream_ids "
                               + other + " and " + READ_DEEPER_ARG + " as they said. Don't raise "
                               + MAX_CHARS_ARG + ": a call reads no more of them.");
            return;
        }
        if (SurveyDepth.decide(answer.get()).stop() || STOP_THERE.equalsIgnoreCase(answer.get().strip())) {
            result.put(SurveyDoc.STOPPED_STREAMS, other);
            if (!depthOpen) {
                result.put("saturated", true);
                result.put("coverage", "covered as far as the user chose: stream(s) " + other + " read only in part, "
                                       + "too big to read further in a call, and they chose to stop there");
                result.put("hint", "Covered as far as the user chose: go on with the plan (build_status).");
            }
            return;
        }
        result.put("coverage", "NOT COVERED: " + said + " The user chose to step records further in first.");
        result.put("hint", "Step records further in these streams with step_records (their windows in per_stream), "
                           + "then ask the user again whether to stop there, and call " + ToolName.SURVEY_FEED.id()
                           + " with stream_ids "
                           + other + " and " + READ_DEEPER_ARG + " as they say. Don't raise " + MAX_CHARS_ARG
                           + ": a call reads no more of them.");
    }

    // What the user is told of streams read only in part that can't be read further: how much of each was read, and why
    // it can't be read further (rather than "can't be read further in a call (records read: per_stream)", a name in the
    // agent's result that leaves the user asking what it means). A form's message (forForm) names the first few, and
    // how many more (per_stream, in the chat, has each).
    private static String inPartSaid(final Reading reading, final List<Long> streams, final boolean forForm) {
        final List<String> each = inPartEach(reading, streams);
        final List<String> ids = streams.stream().map(String::valueOf).toList();
        final String named = ids.size() == 1
                ? "stream " + ids.getFirst()
                : forForm && ids.size() > Consent.LINES_SHOWN
                        ? "streams " + idsSaid(streams)
                        : "streams " + String.join(", ", ids.subList(0, ids.size() - 1)) + " and " + ids.getLast();
        return "The survey read only part of " + named + ", too big to read whole in one go." + (forForm
                ? "\n" + Consent.firstLines(each, "each is in the survey's per_stream")
                : " " + String.join(" ", each));
    }

    // Each stream read only in part, a line each: how much of it was read, and why it can't be read further.
    private static List<String> inPartEach(final Reading reading, final List<Long> streams) {
        final List<String> each = new ArrayList<>();
        for (final long id : streams) {
            final Map<String, Object> stream = reading.perStream.stream()
                    .filter(entry -> entry.get("stream") instanceof final Number number && number.longValue() == id
                                     && entry.containsKey("records"))
                    .findFirst()
                    .orElse(Map.of());
            final String records = stream.get("records") instanceof final Number number
                    ? String.format("%,d", number.longValue())
                    : "some";
            final Object why = stream.get(NOT_READ_FURTHER);
            // A stream of several parts names those read (not only "can't read further into it" of a stream of 787
            // parts read through its first 20).
            final List<Integer> partsRead = JsonValues.listOrEmpty(stream.get(PARTS_READ)).stream()
                    .filter(Number.class::isInstance)
                    .map(part -> ((Number) part).intValue())
                    .toList();
            final String where = partsRead.isEmpty()
                    ? " from its start"
                    : " from part" + (partsRead.size() == 1
                            ? " "
                            : "s ") + PartSampler.said(partsRead);
            each.add("Stream " + id + ": " + records + " records" + where + (why != null
                    ? "; " + why
                    : "") + ".");
        }
        return each;
    }

    // Stream ids for a form's message: the first few, and how many more.
    private static String idsSaid(final List<Long> ids) {
        return ids.size() <= Consent.LINES_SHOWN
                ? ids.toString()
                : ids.subList(0, Consent.LINES_SHOWN) + " and " + (ids.size() - Consent.LINES_SHOWN) + " more";
    }

    // Each part's depth as the survey state keeps it, by stream:part.
    private static Map<String, SurveyDepth.Part> depthOf(final Map<String, Object> state) {
        final Map<String, SurveyDepth.Part> out = new LinkedHashMap<>();
        if (state != null) {
            JsonValues.mapOrEmpty(state.get(SurveyDepth.DEPTH)).forEach((key, value) -> {
                @SuppressWarnings("unchecked") final Map<String, Object> map = (Map<String, Object>) value;
                out.put(String.valueOf(key), SurveyDepth.Part.fromMap(map));
            });
        }
        return out;
    }

    // The parts read in part: put to the user (or their answer given as read_deeper, where the client shows no
    // forms), read deeper as far as they say, and each kept with their choice. A part they chose to stop before isn't
    // asked about again.
    private List<SurveyDepth.Part> deepen(final ToolCall call,
                                          final ToolCallContext context,
                                          final Request request,
                                          final String feed,
                                          final Reading reading,
                                          final Shapes shapes,
                                          final List<SurveyDepth.Part> pending,
                                          final Map<String, SurveyDepth.Part> earlier) {
        final List<SurveyDepth.Part> parts = new ArrayList<>(pending);
        final List<SurveyDepth.Part> fresh = new ArrayList<>();
        for (final SurveyDepth.Part part : reading.partial) {
            final SurveyDepth.Part before = earlier.get(part.key());
            if (before != null && before.stopped()) {
                parts.add(part.withChoice(SurveyDepth.STOP));
            } else {
                fresh.add(part);
            }
        }
        if (!fresh.isEmpty()) {
            final Optional<String> answer = NullSafe.isNonBlankString(request.readDeeper())
                    ? Optional.of(request.readDeeper())
                    : consent.answer(call, context.formTitled("Survey depth"), ToolName.SURVEY_FEED.id(),
                    ShownAgain.message(call, context,
                            consent, SurveyDepth.detail(feed, fresh), "a short form asks the user how deep the "
                                                                      + "survey reads the streams it read in part.",
                            SurveyDepth.shortIntro(feed, fresh)),
                            SurveyDepth.QUESTION,
                            SurveyDepth.suggestions(fresh));
            if (answer.isPresent()) {
                final SurveyDepth.Decision decision = SurveyDepth.decide(answer.get());
                fresh.forEach(part -> parts.add(part.withChoice(decision.choiceFor(part))));
            } else {
                // No forms: the agent asks the user in the chat (see noteDepth).
                parts.addAll(fresh);
            }
        }
        final List<SurveyDepth.Part> out = new ArrayList<>();
        for (final SurveyDepth.Part part : parts) {
            if (!part.settled() && part.target() > part.readTo() && !timeIsUp()) {
                if (reading.scopes != null) {
                    reading.scopes.prepare(part.stream());
                }
                final SurveyDepth.Deeper deeper = SurveyDepth.readDeeper(streamReader, shapes, part,
                        SurveyFeedTool::timeIsUp);
                reading.recordsRead += deeper.records();
                reading.readDeeper.merge(part.stream(), deeper.records(), Long::sum);
                out.add(deeper.part());
            } else {
                out.add(part);
            }
        }
        return out;
    }

    // What the parts read in part came to: their depth in the result (kept in the survey state), and the coverage
    // and hint said for them. Covered once every such part is read whole or the user chose to stop it, and nothing
    // else was read only in part.
    private static void noteDepth(final Map<String, Object> result,
                                  final Reading reading,
                                  final List<SurveyDepth.Part> depth) {
        if (depth.isEmpty()) {
            return;
        }
        result.put(SurveyDepth.DEPTH, depth.stream().map(SurveyDepth.Part::toMap).toList());
        result.put("records_read", reading.recordsRead);
        readDeeperPerStream(result, reading, depth);
        final Set<Long> deep = new TreeSet<>();
        depth.forEach(part -> deep.add(part.stream()));
        final boolean otherwiseInPart = reading.perStream.stream()
                .anyMatch(stream -> Boolean.TRUE.equals(stream.get("head_only"))
                                    && !deep.contains(((Number) stream.get("stream")).longValue()));
        final List<SurveyDepth.Part> open = depth.stream().filter(part -> !part.settled()).toList();
        if (open.isEmpty() && !otherwiseInPart) {
            final List<SurveyDepth.Part> stopped = depth.stream().filter(SurveyDepth.Part::stopped).toList();
            result.put("saturated", true);
            result.put("coverage", stopped.isEmpty()
                    ? "covered: every part read to its end"
                    : "covered as far as the user chose: " + stopped.stream()
                            .map(part -> "stream " + part.stream() + " part " + (part.part() + 1) + " read to "
                                         + StreamReader.thousands(part.readTo()) + " of about "
                                         + StreamReader.thousands(part.estimate()) + " records")
                            .toList() + "; they chose to stop there");
            return;
        }
        if (open.isEmpty()) {
            return;
        }
        result.put("saturated", false);
        final boolean unasked = open.stream().anyMatch(part -> part.choice() == null);
        result.put("coverage", "NOT COVERED: " + open.size() + " part(s) read only in part: " + open.stream()
                .map(part -> "stream " + part.stream() + " part " + (part.part() + 1) + " to "
                             + StreamReader.thousands(part.readTo()) + " of about "
                             + StreamReader.thousands(part.estimate()))
                .toList() + (unasked
                ? ""
                : "; the time for a call ran out before they were read as far as the user asked"));
        result.put("hint", unasked
                ? "This client shows no forms: ask the user in the chat whether to read these parts deeper and how "
                  + "far (stop, a number of records more, or to the end), then call survey_feed again with the "
                  + "same streams and read_deeper=<what they said>."
                : "Call survey_feed again with the same streams: it reads on from where it stopped, as far as the "
                  + "user asked.");
    }

    // Each stream read deeper in its per_stream entry: its records with those read deeper, and read in part no longer
    // once every part of it read in part is read to its end (and nothing else keeps it in part: parts not read, the
    // time running out); the streams said read in part with it (so a stream read to its end isn't still said read in
    // part, and taken as read in part by the build's processor filter).
    private static void readDeeperPerStream(final Map<String, Object> result,
                                            final Reading reading,
                                            final List<SurveyDepth.Part> depth) {
        final Map<Long, List<SurveyDepth.Part>> byStream = new LinkedHashMap<>();
        depth.forEach(part -> byStream.computeIfAbsent(part.stream(), key -> new ArrayList<>()).add(part));
        for (final Map<String, Object> entry : reading.perStream) {
            if (!(entry.get("stream") instanceof final Number number) || !(entry.get("records") instanceof Number)) {
                continue;
            }
            final long stream = number.longValue();
            final List<SurveyDepth.Part> parts = byStream.get(stream);
            if (parts == null) {
                continue;
            }
            final long added = reading.readDeeper.getOrDefault(stream, 0L);
            if (added > 0) {
                entry.put("records", ((Number) entry.get("records")).longValue() + added);
            }
            if (Boolean.TRUE.equals(entry.get("head_only")) && !entry.containsKey(NOT_READ_FURTHER)
                && parts.stream().allMatch(SurveyDepth.Part::whole)) {
                entry.put("head_only", false);
            }
        }
        final List<Long> partly = reading.perStream.stream()
                .filter(stream -> Boolean.TRUE.equals(stream.get("head_only")))
                .map(stream -> ((Number) stream.get("stream")).longValue())
                .toList();
        if (partly.isEmpty()) {
            result.remove(SurveyDoc.STREAMS_IN_PART);
        } else {
            result.put(SurveyDoc.STREAMS_IN_PART, partly);
        }
    }

    // The shapes the survey knew that pruning gone streams left with no example.
    private static Set<String> droppedShapes(final Map<String, Object> before, final Map<String, Object> after) {
        final Set<String> dropped = new LinkedHashSet<>(JsonValues.mapOrEmpty(before.get("shapes")).keySet());
        dropped.removeAll(JsonValues.mapOrEmpty(after.get("shapes")).keySet());
        return dropped;
    }

    // Says which streams surveyed before are gone, and that their shapes are being found again.
    private static void noteGone(final Map<String, Object> result, final Set<Long> gone, final Set<String> dropped) {
        if (gone.isEmpty()) {
            return;
        }
        result.put("gone_streams", new ArrayList<>(gone));
        result.put("gone_note", gone.size() + " stream(s) surveyed before are gone (deleted, or no longer there): "
                                + gone + ". They are no longer counted as read, nor their examples as locations"
                                + (dropped.isEmpty()
                ? ""
                : "; " + dropped.size() + " shape(s) seen only in them are surveyed again, so they get "
                  + "locations in the streams there are now") + ". The survey is not covered until it has been "
                                + "read again.");
    }

    // Each stream's head, its records added to the shapes, until `enough` says the reading has what it is for.
    private Reading read(final ToolCallContext context,
                         final CallProgress progress,
                         final String feed,
                         final List<Meta> streams,
                         final Shapes shapes,
                         final Limits limits,
                         final Map<Long, RawHead> peeked,
                         final SourceTypeProfiles profiles,
                         final StreamScopes scopes,
                         final SurveyFormats format,
                         final Predicate<Reading> enough,
                         final boolean readAhead) {
        return read(context, progress, feed, streams, limits, peeked, profiles, scopes, format, enough, readAhead,
                (reading, meta, fetch) -> mergeStream(reading, meta, shapes, limits, fetch));
    }

    // As above, each stream merged as `merge` says: into the shapes, or (the source type census) its field's values
    // counted.
    private Reading read(final ToolCallContext context,
                         final CallProgress progress,
                         final String feed,
                         final List<Meta> streams,
                         final Limits limits,
                         final Map<Long, RawHead> peeked,
                         final SourceTypeProfiles profiles,
                         final StreamScopes scopes,
                         final SurveyFormats format,
                         final Predicate<Reading> enough,
                         final boolean readAhead,
                         final StreamMerge merge) {
        final Reading reading = new Reading(format);
        reading.peeked.putAll(peeked);
        reading.scopes = scopes;
        progress.say("Reading the head of " + streams.size() + " stream" + (streams.size() != 1
                ? "s"
                : "") + " of " + feed);
        int n = 0;
        final List<Map.Entry<Meta, StreamFetch>> held = new ArrayList<>();
        // Streams read and split by workers, a few ahead, and merged into the shapes here in stream order, so the
        // survey is the same however many workers read (otherwise a 24-hour window of 1,000 streams is read one at a
        // time). A read that stops once it has enough (find) reads no stream ahead it might not need.
        try (StreamFetches fetches = new StreamFetches(streams, Map.copyOf(reading.peeked), limits, scopes, format,
                profiles, readAhead)) {
            for (final Meta meta : streams) {
                n++;
                // A head read already (to choose the kind fields) is surveyed, however late.
                if (timeIsUp() && !reading.peeked.containsKey(meta.getId())) {
                    reading.stop();
                    break;
                }
                if (profiles != null) {
                    profiles.streamCreated(meta.getId(), meta.getCreateMs());
                }
                scopes.prepare(meta.getId());
                progress.nowAndThen("Reading stream " + meta.getId() + " (" + n + " of " + streams.size() + "): "
                                    + reading.recordsRead + " records read so far");
                final StreamFetch fetch = fetches.next();
                if (!format.settled()) {
                    // Held until the line format of weak parts is decided over the lines together (SurveyFormats).
                    held.add(Map.entry(meta, fetch));
                    final RecordSplitter.Chunk sure = surelyFormatted(fetch);
                    if (sure != null) {
                        format.settleBy(sure, fetch.detected());
                    } else {
                        withRecords(fetch).forEach(format::hold);
                        if (!format.enoughLines() && !fetch.timedOut()) {
                            continue;
                        }
                        format.settleOverLines();
                    }
                    if (mergeHeld(reading, held, merge, format, enough)) {
                        break;
                    }
                    continue;
                }
                merge.merge(reading, meta, asSurvey(fetch, format));
                if (reading.stopped() || enough.test(reading)) {
                    break;
                }
            }
            if (!held.isEmpty()) {
                // Fewer lines than decide a format in all the streams read: decided over those there are.
                format.settleOverLines();
                mergeHeld(reading, held, merge, format, enough);
            }
        } finally {
            auditLog.streamsViewed(context.session(), reading.streamsRead(), "Surveyed the kinds of event in "
                                                                + reading.streamsRead().size() + " stream(s) of "
                                                                + feed + " with the " + ToolName.SURVEY_FEED.id()
                                                                + " tool");
        }
        return reading;
    }

    // The survey's format as kept in its state, seeding the call's (SurveyFormats): within a build's scope, the
    // envelope format the scope's source types were read in (a group's pipeline parses one); else the format the
    // survey kept; null for none yet.
    private static String seededFormat(final Map<String, Object> state,
                                       final SourceTypeScope scope,
                                       final Map<String, Object> keptSources) {
        if (scope != null) {
            return SourceTypeProfiles.envelopes(keptSources, scope::valueInScope).keySet().stream()
                    .findFirst()
                    .orElse(null);
        }
        return state != null && state.get("format") instanceof final String format && !format.isBlank()
                ? format
                : null;
    }

    // The streams held until the survey's format was decided, merged in order as it reads them (every one: each was
    // read already); true if the reading is to end (stopped, or it has enough).
    private boolean mergeHeld(final Reading reading,
                              final List<Map.Entry<Meta, StreamFetch>> held,
                              final StreamMerge merge,
                              final SurveyFormats format,
                              final Predicate<Reading> enough) {
        try {
            for (final Map.Entry<Meta, StreamFetch> entry : held) {
                merge.merge(reading, entry.getKey(), asSurvey(entry.getValue(), format));
                if (enough.test(reading)) {
                    return true;
                }
            }
            return reading.stopped();
        } finally {
            held.clear();
        }
    }

    // A stream's first part with records whose format is told surely (SurveyFormats.weak), or null.
    private static RecordSplitter.Chunk surelyFormatted(final StreamFetch fetch) {
        return withRecords(fetch).stream()
                .filter(chunk -> !SurveyFormats.weak(chunk))
                .findFirst()
                .orElse(null);
    }

    // A stream's parts that gave records.
    private static List<RecordSplitter.Chunk> withRecords(final StreamFetch fetch) {
        return fetch.fetched().stream()
                .map(PartFetch::chunk)
                .filter(chunk -> chunk != null && !chunk.records().isEmpty())
                .toList();
    }

    // A stream's parts, each too short to tell its own format read as the decided line format
    // (SurveyFormats.asLines); the rest each in its own.
    private static StreamFetch asSurvey(final StreamFetch fetch, final SurveyFormats format) {
        final List<PartFetch> parts = fetch.fetched().stream()
                .map(part -> part.chunk() == null
                        ? part
                        : part.withChunk(format.asLines(part.chunk())))
                .toList();
        return new StreamFetch(fetch.parts(), fetch.chosen(), parts, fetch.timedOut(), fetch.detected());
    }

    // One stream's parts read and split into records (StreamFetch), on the caller's thread or a worker's: nothing of
    // the survey is changed here, so streams can be fetched at once and merged in order (mergeStream). A stream of more
    // parts than a call reads has them chosen spread through it, from its first to its last (otherwise, e.g. in an
    // OpenWebUI audit stream of 787 parts read through its first 20 only, the kinds of event only in its later parts
    // can never be seen). Lines are split by the format detected before in the call where they read the same way
    // (RecordSplitter.splitFor).
    // Where the survey's first stream began as a JSON array (SurveyFormats.arrays), a part is read as its whole events
    // at once, not its head read first and the part read again (otherwise a 3 MB array is read twice). Outside a
    // build's scope, the records the survey will read are signed and profiled here as far as each record alone tells
    // (Shapes.prepare), so a worker does that work beside its stream.
    private StreamFetch fetchStream(final long streamId,
                                    final RawHead peekedHead,
                                    final Limits limits,
                                    final boolean scoped,
                                    final RecordSplitter.Detected known,
                                    final boolean arrays,
                                    final Shapes shapes,
                                    final Shapes.RecordObserver observer) {
        int parts = peekedHead != null
                ? peekedHead.parts()
                : partCount(streamId);
        List<Integer> chosen = PartSampler.spread(parts, limits.maxParts());
        final List<PartFetch> fetched = new ArrayList<>();
        // The parts' heads, read first and split after, together: a part too short to show its field separators on its
        // own (a part of one record) reads them as the stream's other parts do.
        final List<ReadPart> read = new ArrayList<>();
        PartFetch unreadable = null;
        boolean timedOut = false;
        for (int i = 0; i < chosen.size(); i++) {
            final int part = chosen.get(i);
            if (timeIsUp() && !(i == 0 && peekedHead != null)) {
                // Stopped part-way: what is read of it so far counts, as the start of the stream.
                timedOut = true;
                break;
            }
            final Sampled asArray = arrays && !(i == 0 && peekedHead != null)
                    ? arrayAtOnce(streamId, part, parts, limits)
                    : null;
            RawHead head;
            try {
                head = asArray != null
                        ? asArray.head()
                        : i == 0 && peekedHead != null
                                ? peekedHead
                                : streamReader.readHead(streamId, part, limits.maxChars());
            } catch (final StreamReadException e) {
                // A feed's oldest streams are read too, and the likeliest to be on a volume Stroom can no longer
                // read: said for that stream, the rest of the survey still made.
                unreadable = PartFetch.unreadable(part, "Stroom couldn't read it: " + e.getMessage());
                break;
            }
            if (head.parts() > parts) {
                // More parts than were counted: chosen again (the first is still the first).
                parts = head.parts();
                chosen = PartSampler.spread(parts, limits.maxParts());
            }
            // Within a build's scope, the budget is of the scope's records: more of the head is split to find them.
            final int most = limits.maxRecords() * SPLIT_MORE * (scoped
                    ? SCOPE_SPREAD
                    : 1);
            // Where the head ends in the part, in bytes, and how many of its records it read through; the lines
            // left out of a sample read a line at a time.
            Sampled sampled = new Sampled(head, -1, -1, List.of(), List.of());
            if (asArray != null) {
                sampled = asArray;
            } else if (head.truncated() && startsAsArray(head.text())) {
                // One JSON array cut by the read: its whole events read instead, one too long to sample left out (e.g.
                // a newline-free array cut inside a \\u escape).
                sampled = wholeEvents(streamId, part, head, limits, PartSampler.Mode.JSON_ARRAY);
                sampled = new Sampled(sampled.head(), -1, -1, List.of(), sampled.notes());
            } else if (head.truncated() && cutInLongLine(head.text(), limits)) {
                // Lines cut by the read inside a line too long to sample: read a line at a time instead, each too long
                // to sample left out and said (otherwise, e.g. with chat audit lines holding multi-megabyte images,
                // only the first image is read, 3 records of 30, with no word why).
                sampled = wholeEvents(streamId, part, head, limits, PartSampler.Mode.LINES);
            }
            head = sampled.head();
            final long headBytes = sampled.bytesThrough() >= 0
                    ? sampled.bytesThrough()
                    : head.text().getBytes(StandardCharsets.UTF_8).length;
            final long headRecords = sampled.bytesThrough() >= 0
                    ? sampled.recordsThrough()
                    : head.text().chars().filter(c -> c == '\n').count();
            read.add(new ReadPart(part, head, sampled, headBytes, headRecords, most));
        }
        final int partCount = parts;
        final RecordSplitter.Detected detected = StroomInput.together(read.stream().map(one -> one.head().text())
                .toList(), () -> splitParts(streamId, partCount, read, known, limits, scoped, shapes, observer,
                fetched));
        if (unreadable != null) {
            fetched.add(unreadable);
        }
        return new StreamFetch(parts, chosen, fetched, timedOut, detected);
    }

    // The parts read (fetchStream) split into records, each added to fetched: the line format the first split by,
    // or null.
    private RecordSplitter.Detected splitParts(final long streamId,
                                               final int parts,
                                               final List<ReadPart> read,
                                               final RecordSplitter.Detected known,
                                               final Limits limits,
                                               final boolean scoped,
                                               final Shapes shapes,
                                               final Shapes.RecordObserver observer,
                                               final List<PartFetch> fetched) {
        RecordSplitter.Detected detected = null;
        final RecordSplitter.Detected splitBy = known != null
                ? known
                : longestPartsFormat(read);
        for (final ReadPart one : read) {
            final int part = one.part();
            final RawHead head = one.head();
            final Sampled sampled = one.sampled();
            final long headBytes = one.headBytes();
            final long headRecords = one.headRecords();
            final RecordSplitter.Split split;
            try {
                // More than are read, so those read can be spread over them (see mergeStream).
                split = RecordSplitter.splitFor(head.text(), one.most(), head.truncated(), splitBy);
            } catch (final RuntimeException e) {
                // A part this detector cannot split.
                fetched.add(new PartFetch(part, head.truncated(), headBytes, headRecords, sampled.leftOut(),
                        sampled.notes(), null, "could not split records: " + e.getMessage(), null, List.of(),
                        Map.of(), null));
                continue;
            }
            if (detected == null && !split.chunk().records().isEmpty()) {
                detected = split.detected();
            }
            // A sentinel in force that the stream's values hold: said, never switched.
            final String named = parts > 1
                    ? "stream " + streamId + " part " + part
                    : "stream " + streamId;
            fetched.add(new PartFetch(part, head.truncated(), headBytes, headRecords, sampled.leftOut(),
                    sampled.notes(), split.chunk(), null, null,
                    StroomInput.sentinelsInValues(Map.of(named, head.text())),
                    prepared(split.chunk(), head.truncated(), limits, scoped, shapes, observer),
                    containerOf(head.text(), split.chunk())));
        }
        return detected;
    }

    // The line format of the stream's part of the most records, for its other parts to be split by where they read so
    // (a part too short to tell its own, e.g. a NUL-separated part of two records profiled as ','); null for a stream
    // of one part, or one whose part can't be split.
    private static RecordSplitter.Detected longestPartsFormat(final List<ReadPart> read) {
        if (read.size() < 2) {
            return null;
        }
        final ReadPart longest = read.stream()
                .max(Comparator.comparingLong(ReadPart::headRecords))
                .orElseThrow();
        try {
            return RecordSplitter.splitFor(longest.head().text(), longest.most(), longest.head().truncated(), null)
                    .detected();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The longest part wasn't split: {}", e.getMessage()));
            return null;
        }
    }

    // A part read as its whole events at once where it is a JSON array cut by the read, as a head cut so would be
    // read again (wholeEvents); null where it isn't one, or is read whole (then read as a head, as before).
    // Its first characters are read first, so a part of another format (a feed of more than one) isn't read twice.
    private Sampled arrayAtOnce(final long streamId, final int part, final int parts, final Limits limits) {
        final PartSampler.Sample sample;
        try {
            if (!startsAsArray(streamReader.readHead(streamId, part, PROBE_CHARS).text())) {
                return null;
            }
            sample = streamReader.samplePart(streamId, part, new PartSampler.Limits(limits.maxEventChars(),
                    limits.maxChars()));
        } catch (final RuntimeException e) {
            // Read as a head instead, which says why it can't be read.
            return null;
        }
        if (sample == null || sample.mode() != PartSampler.Mode.JSON_ARRAY || sample.whole()) {
            return null;
        }
        return new Sampled(new RawHead(sample.text(), true, parts), -1, -1, List.of(),
                sample.said(limits.maxEventChars()));
    }

    // What the survey will read of a part's records, read beforehand as far as each record alone tells
    // (Shapes.prepare), by index: none within a build's scope (whose picks depend on the scope's records).
    private static Map<Integer, Shapes.Prepared> prepared(final RecordSplitter.Chunk chunk,
                                                          final boolean truncated,
                                                          final Limits limits,
                                                          final boolean scoped,
                                                          final Shapes shapes,
                                                          final Shapes.RecordObserver observer) {
        if (shapes == null || scoped || chunk.records().isEmpty()) {
            return Map.of();
        }
        return shapes.prepare(chunk, picks(chunk, limits, truncated && windowable(chunk), false, shapes).stream()
                .map(Long::intValue)
                .toList(), observer);
    }

    // One stream's parts, each up to its own budget of records (a source can write different data to different parts,
    // so a budget the parts shared could miss kinds of event in the later ones), added to the shapes as fetched
    // (fetchStream). Every part chosen is read to the same depth, its own budget.
    private void mergeStream(final Reading reading,
                             final Meta meta,
                             final Shapes shapes,
                             final Limits limits,
                             final StreamFetch fetch) {
        int newHere = 0;
        long readHere = 0;
        int windowsHere = 0;
        boolean cut = false;
        boolean inPart = false;
        // The call's time ran out before the stream was read to the survey's depth: a part, or windows, left.
        boolean timeCut = fetch.timedOut();
        // Why the stream can't be read further than this call reads, said to the user if it isn't read whole.
        String notFurther = null;
        reading.peeked.remove(meta.getId());
        final int parts = fetch.parts();
        final List<Integer> chosen = fetch.chosen();
        final List<Integer> partsRead = new ArrayList<>();
        final int budget = limits.maxRecords();
        final boolean scoped = reading.scopes != null && reading.scopes.scoped(meta.getId());
        final int most = budget * SPLIT_MORE * (scoped
                ? SCOPE_SPREAD
                : 1);
        for (final PartFetch fetched : fetch.fetched()) {
            final int part = fetched.part();
            if (fetched.unreadable() != null) {
                reading.perStream.add(entry("stream", meta.getId(), "part", part, "error", fetched.unreadable()));
                break;
            }
            fetched.notes().forEach(note -> reading.perStream.add(entry("stream", meta.getId(), "part", part,
                    "note", note)));
            final long headBytes = fetched.headBytes();
            reading.bytesRead += Math.max(0, headBytes);
            final List<Long> leftOut = fetched.leftOut();
            partsRead.add(part);
            cut = cut || fetched.truncated();
            if (fetched.splitError() != null) {
                reading.perStream.add(entry("stream", meta.getId(), "part", part, "error", fetched.splitError()));
                // A part not split is a part unread.
                inPart = true;
                reading.shortOfSample.add(meta.getId());
                continue;
            }
            final RecordSplitter.Chunk chunk = fetched.chunk();
            if (chunk.note() != null) {
                reading.perStream.add(entry("stream", meta.getId(), "part", part, "note", chunk.note()));
            }
            reading.sentinelWarnings.addAll(fetched.sentinels());
            // The part's records are judged with its own meta (a source type field read from it).
            shapes.at(meta.getId(), part);
            // A part of no whole record, said in its note, tells no format (otherwise a head of one record longer than
            // the read is called CEF, and the survey's format with it).
            final boolean noFormat = chunk.records().isEmpty() && chunk.note() != null;
            // Every part is read in its own format (a format per source type): otherwise a part of another format than
            // the survey's first is skipped, and a source type writing another envelope (delimited lines among JSON
            // arrays) never seen.
            if (reading.firstChunk == null && !noFormat) {
                reading.firstChunk = chunk;
            }
            if (holdsLineBreaks(chunk)) {
                reading.quotedNewlinesIn.add(meta.getId());
            }
            final boolean windowed = fetched.truncated() && windowable(chunk);
            final List<Long> picks = picks(chunk, limits, windowed, scoped, shapes);
            int partRead = 0;
            for (final long index : picks) {
                // Only the scope's records count as read: the others are passed over (counted by source type).
                if (shapes.inScope(chunk, (int) index)) {
                    partRead++;
                }
                // Where the record is in the part, past the lines left out before it.
                if (shapes.add(chunk, (int) index, meta.getId(), part, inPart(index, leftOut) - index,
                        fetched.prepared().get((int) index))) {
                    newHere++;
                }
            }
            List<List<Long>> ranges = List.of();
            if (windowed && partRead < budget) {
                if (timeIsUp()) {
                    timeCut = true;
                } else {
                    final WindowsRead read = readWindows(reading, meta, part, headBytes, chunk, shapes,
                            budget - partRead, scoped);
                    windowsHere += read.windows();
                    partRead += read.records();
                    newHere += read.newShapes();
                    ranges = read.ranges();
                    timeCut = timeCut || read.timedOut();
                }
            }
            reading.formats.read(chunk.format(), partRead);
            // Every record of the part read: its whole text was read, and split into fewer records than the most.
            final boolean partWhole = !fetched.truncated() && chunk.records().size() < most
                                      && picks.size() == chunk.records().size();
            if (!partWhole) {
                inPart = true;
                if (!windowable(chunk)) {
                    notFurther = WINDOWED.contains(chunk.format())
                            ? "its records run over several lines, so it can't be read from part-way through"
                            : "its records (" + chunk.format() + ") can't be read from part-way through";
                }
                if (limits.whole() && windowable(chunk)) {
                    reading.partial.add(new SurveyDepth.Part(meta.getId(), part, inPart(picks.size(), leftOut),
                            ranges, chunk.header(), chunk.format(), partSize(meta.getId(), part),
                            estimate(headBytes, fetched.headRecords(), meta.getId(), part, picks.size()), false, null));
                }
            }
            readHere += partRead;
        }
        if (fetch.timedOut()) {
            // Stopped part-way: what is read of it so far counts, as the start of the stream.
            reading.stop();
            cut = true;
            notFurther = "the survey's time ran out";
        }
        reading.recordsRead += readHere;
        if (timeCut) {
            // Still to read for a build's sample, while calls make progress on it (CutShort).
            reading.cutByTime.put(meta.getId(), CutShort.depth(partsRead.size(), readHere, windowsHere));
        }
        final boolean someParts = parts > chosen.size();
        if (someParts) {
            notFurther = "it has " + parts + " parts, more than a call reads (" + limits.maxParts() + "), so "
                         + chosen.size() + " were read, spread through it from its first to its last";
        }
        final Map<String, Object> entry = entry("stream", meta.getId(), "created", meta.getCreateMs() != 0
                        ? FeedSampling.iso(meta.getCreateMs())
                        : null,
                "records", readHere, "parts", parts, "head_only", cut || someParts || inPart,
                "new_kinds", newHere);
        if (parts > 1) {
            entry.put(PARTS_READ, partsRead);
        }
        if (windowsHere > 0) {
            entry.put("windows", windowsHere);
        }
        if (notFurther != null && Boolean.TRUE.equals(entry.get("head_only"))) {
            entry.put(NOT_READ_FURTHER, notFurther);
        }
        entry.putAll(FeedSampling.charsetEntry(streamReader.charsetReport(meta.getId())));
        reading.perStream.add(entry);
    }

    // The records of a part read: in order from its start when the survey reads streams whole, else a block at its
    // start and the rest spread over it (RecordPicks), within a build's scope over as many more as its share asks.
    // The same whoever asks (the call's thread, or a worker reading ahead: see StreamFetches).
    private static List<Long> picks(final RecordSplitter.Chunk chunk,
                                    final Limits limits,
                                    final boolean windowed,
                                    final boolean scoped,
                                    final Shapes shapes) {
        final int budget = limits.maxRecords();
        final List<Long> picks;
        if (limits.whole()) {
            // In order from the part's start, so reading it deeper goes on from there; the windows (a quarter of
            // the budget) a first look further in.
            final int inOrder = Math.min(chunk.records().size(), windowed
                    ? budget - budget / WINDOW_SHARE
                    : budget);
            picks = LongStream.range(0, scoped
                    ? throughScope(chunk, shapes, 0, inOrder)
                    : inOrder).boxed().toList();
        } else if (scoped) {
            // As below, the records read spread over as many more as the scope's share of the head asks, so
            // about the budget of them are the scope's.
            final int want = windowed
                    ? Math.max(1, budget / 2)
                    : budget;
            final int spread = scopeSpread(chunk, shapes, want);
            picks = windowed
                    ? RecordPicks.headAndSpread(Math.min(chunk.records().size(), spread), spread)
                    : RecordPicks.headAndSpread(chunk.records().size(), spread);
        } else {
            // A part bigger than its head: the head takes at most half the records, the windows spread to its end the
            // rest. A head holding more records than are read: a block at its start and the rest spread over it
            // (RecordPicks). Otherwise a 20,000-record stream's head fills all 10,000, no window is read, and a kind of
            // record only near its end is never seen.
            picks = windowed
                    ? RecordPicks.headAndSpread(Math.min(chunk.records().size(), Math.max(1, budget / 2)),
                            Math.max(1, budget / 2))
                    : RecordPicks.headAndSpread(chunk.records().size(), budget);
        }
        return picks;
    }

    // How many parts a stream has; 1 when it can't be told (its first part's head then tells).
    private int partCount(final long streamId) {
        try {
            return Math.max(1, streamReader.partCount(streamId));
        } catch (final RuntimeException e) {
            return 1;
        }
    }

    // Whether a part's head starts as a JSON array.
    private static boolean startsAsArray(final String text) {
        return startsAs(text, '[');
    }

    // Whether a part's head starts with the character, after any white space and byte order mark.
    private static boolean startsAs(final String text, final char first) {
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (!Character.isWhitespace(c) && c != '﻿') {
                return c == first;
            }
        }
        return false;
    }

    // Whether a head of lines (JSON lines, or lines of mixed formats: not a JSON array, nor XML) was cut inside a line
    // too long to sample: it holds no line end, or the read's cut back to its last line end dropped more than the
    // longest event sampled. Otherwise a long JSON line among syslog lines ends the read there, the lines past it never
    // seen and nothing said, where JSON lines alone are read on past it.
    private static boolean cutInLongLine(final String text, final Limits limits) {
        if (startsAs(text, '[') || startsAs(text, '<') && !SYSLOG_PRIORITY.matcher(text).find()) {
            return false;
        }
        return text.indexOf('\n') < 0 || (long) limits.maxChars() - text.length() > limits.maxEventChars();
    }

    // A part read as its whole events (PartSampler) the way asked for, with what was left out said (in per_stream);
    // the head as read when the part can't be read so.
    private Sampled wholeEvents(final long streamId,
                                final int part,
                                final RawHead head,
                                final Limits limits,
                                final PartSampler.Mode mode) {
        final Sampled asRead = new Sampled(head, -1, -1, List.of(), List.of());
        final PartSampler.Sample sample;
        try {
            sample = streamReader.samplePart(streamId, part, new PartSampler.Limits(limits.maxEventChars(),
                    limits.maxChars()));
        } catch (final StreamReadException e) {
            return asRead;
        }
        if (sample == null || sample.mode() != mode) {
            return asRead;
        }
        return new Sampled(new RawHead(sample.text(), !sample.whole(), head.parts()), sample.bytesThrough(),
                sample.events() + sample.skipped().count(), sample.leftOut(), sample.said(limits.maxEventChars()));
    }

    /// A record's index in its part, past the lines left out of a sample before it.
    ///
    /// @param index   Its index among the records read.
    /// @param leftOut The lines left out, each its number in the part, in order.
    /// @return Its index in the part.
    static long inPart(final long index, final List<Long> leftOut) {
        long at = index;
        for (final long line : leftOut) {
            if (line > at) {
                break;
            }
            at++;
        }
        return at;
    }

    // A part's size in bytes; 0 when it can't be told.
    private long partSize(final long streamId, final int part) {
        try {
            return streamReader.partSize(streamId, part);
        } catch (final RuntimeException e) {
            return 0;
        }
    }

    // About how many records a part holds: its size over the bytes its head's lines take, a record a line (the
    // formats read deeper are), those left out as too long to sample counted in; never fewer than those read.
    private long estimate(final long bytes, final long lines, final long streamId, final int part, final long read) {
        final long size = partSize(streamId, part);
        if (size == 0 || bytes <= 0 || lines <= 0) {
            return read;
        }
        return Math.max(read, size * lines / bytes);
    }

    // Windows of a part further in than its head, to its end, their records added to the shapes where they are (a
    // record a line, after the header line).
    private WindowsRead readWindows(final Reading reading,
                              final Meta meta,
                              final int part,
                              final long headBytes,
                              final RecordSplitter.Chunk chunk,
                              final Shapes shapes,
                              final int maxRecords,
                              final boolean scoped) {
        final List<StreamReader.Window> windows;
        try {
            windows = streamReader.readWindows(meta.getId(), part, headBytes, WINDOWS, WINDOW_CHARS);
        } catch (final StreamReadException e) {
            reading.perStream.add(entry("stream", meta.getId(), "part", part, "note",
                    "only its head was read: Stroom couldn't read further in: " + e.getMessage()));
            return new WindowsRead(0, 0, 0, List.of(), false);
        }
        int read = 0;
        boolean timedOut = false;
        int records = 0;
        int newShapes = 0;
        final List<List<Long>> ranges = new ArrayList<>();
        // Each window an equal share of the records left, so the last (the part's end) is read too, not the first
        // windows taking them all and a kind of record near the end never seen.
        final int share = Math.max(1, maxRecords / Math.max(1, windows.size()));
        for (int w = 0; w < windows.size(); w++) {
            final StreamReader.Window window = windows.get(w);
            if (records >= maxRecords) {
                break;
            }
            if (timeIsUp()) {
                timedOut = true;
                break;
            }
            final int take = Math.min(share, maxRecords - records);
            // The last window is the part's tail: its last records are read, so a kind of event only at the very end is
            // seen however few records a window has (not only the tail's first records read, its last kind missed).
            final boolean tail = w == windows.size() - 1;
            final RecordSplitter.Chunk more;
            try {
                more = RecordSplitter.splitAs(chunk.format(), chunk.header() == null
                        ? window.text()
                        : chunk.header() + "\n" + window.text(), (tail
                        ? take * SPLIT_MORE
                        : take) * (scoped
                        ? SCOPE_SPREAD
                        : 1), false);
            } catch (final RuntimeException e) {
                continue;
            }
            if (!more.format().equals(chunk.format()) || !Objects.equals(more.header(), chunk.header())) {
                continue;
            }
            read++;
            final long firstRecord = window.firstLine() - (chunk.header() == null
                    ? 0
                    : 1);
            final int size = more.records().size();
            final int from;
            final int to;
            if (scoped) {
                // As many records as hold `take` of the scope's: from the window's start, or back from the tail's end.
                from = tail
                        ? backThroughScope(more, shapes, take)
                        : 0;
                to = tail
                        ? size
                        : throughScope(more, shapes, 0, take);
            } else {
                from = tail
                        ? Math.max(0, size - take)
                        : 0;
                to = Math.min(size, from + take);
            }
            for (int index = from; index < to; index++) {
                if (shapes.inScope(more, index)) {
                    records++;
                }
                if (shapes.add(more, index, meta.getId(), part, firstRecord)) {
                    newShapes++;
                }
            }
            ranges.add(List.of(firstRecord + from, (long) (to - from)));
        }
        return new WindowsRead(read, records, newShapes, ranges, timedOut);
    }

    // Whether a part can be read further in than its head, from a window as from its start: a record a line. Not
    // when a record spans lines (a delimited quoted value, or mixed lines with the lines that continue an entry),
    // whose records a window can't be started in.
    private static boolean windowable(final RecordSplitter.Chunk chunk) {
        if (!WINDOWED.contains(chunk.format()) || holdsLineBreaks(chunk)) {
            return false;
        }
        return !LINES_UNLESS_SEEN.contains(chunk.format())
               || chunk.records().stream().noneMatch(record -> record.indexOf('\n') >= 0);
    }

    // Whether delimited records hold a quoted value over several lines, which the record splitter reads whole.
    private static boolean holdsLineBreaks(final RecordSplitter.Chunk chunk) {
        return RecordSplitter.DELIMITED.equals(chunk.format())
               && chunk.parsed().stream()
                       .filter(Objects::nonNull)
                       .flatMap(record -> record.values().stream())
                       .anyMatch(value -> value instanceof final String text && text.indexOf('\n') >= 0);
    }

    // The index after the first `take` of the scope's records from `from`: the chunk's end when it holds fewer.
    private static int throughScope(final RecordSplitter.Chunk chunk,
                                    final Shapes shapes,
                                    final int from,
                                    final int take) {
        int found = 0;
        int index = from;
        while (index < chunk.records().size() && found < take) {
            if (shapes.inScope(chunk, index)) {
                found++;
            }
            index++;
        }
        return index;
    }

    // The index from which the chunk's last records hold `take` of the scope's: 0 when it holds fewer.
    private static int backThroughScope(final RecordSplitter.Chunk chunk, final Shapes shapes, final int take) {
        int found = 0;
        int index = chunk.records().size();
        while (index > 0 && found < take) {
            index--;
            if (shapes.inScope(chunk, index)) {
                found++;
            }
        }
        return index;
    }

    // How many of a head's records to spread the picks over for about `want` of them to be the scope's: by the
    // scope's share of the head, at most the head; `want` when the head holds none of the scope's.
    private static int scopeSpread(final RecordSplitter.Chunk chunk, final Shapes shapes, final int want) {
        final int size = chunk.records().size();
        int inScope = 0;
        for (int index = 0; index < size; index++) {
            if (shapes.inScope(chunk, index)) {
                inScope++;
            }
        }
        if (inScope == 0) {
            return Math.min(size, want);
        }
        return (int) Math.min(size, (long) Math.ceil((double) want * size / inScope));
    }

    /// The survey's source types as kept, with the build's scope where the survey keeps none and the build's own
    /// registry has one this build chose: record_source_types may come before the build's first survey (e.g. on a
    /// promoted aggregated feed, the group chosen first and the survey unscoped would leave the plan's source types
    /// step to do), and the survey reads through the scope whichever came first.
    ///
    /// @param build   The build, or null.
    /// @param feed    The feed.
    /// @param sources The survey state's source types, or empty.
    /// @return The source types, the scope (with the registry's rows) and its field added where seeded.
    Map<String, Object> withRegistryScope(final String build,
                                          final String feed,
                                          final Map<String, Object> sources) {
        if (build == null || sources.get(SourceTypeProfiles.SCOPE) != null
            || Boolean.FALSE.equals(sources.get("aggregated"))) {
            return sources;
        }
        final Optional<SourceTypeRegistries.Found> found;
        try {
            found = besideFeed.registry(build, feed).filter(registry -> !registry.promoted());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No registry read for feed {}: {}", feed, e.getMessage()));
            return sources;
        }
        if (found.isEmpty()) {
            return sources;
        }
        final Map<String, Object> state = found.get().state();
        final Map<String, Object> scope = JsonValues.mapOrEmpty(state.get(SourceTypeProfiles.SCOPE));
        final String field = JsonValues.text(state.get(SourceTypeProfiles.FIELD));
        final Object keptField = sources.get(SourceTypeProfiles.FIELD);
        if (scope.isEmpty() || !build.equals(JsonValues.text(scope.get(SourceTypeScope.BUILD)))
            || NullSafe.isBlankString(field) || (keptField != null && !field.equals(keptField))) {
            return sources;
        }
        final Map<String, Object> seeded = new LinkedHashMap<>(sources);
        if (keptField == null) {
            seeded.putAll(sourcesChosen(field, REGISTRY));
        }
        final Map<String, Object> kept = new LinkedHashMap<>(scope);
        kept.put(SourceTypeScope.ROWS, SourceTypeScope.kept(SourceTypeRegistry.rows(state)));
        seeded.put(SourceTypeProfiles.SCOPE, kept);
        return seeded;
    }

    // The source type field of the feed's registry (the build's, else the one beside the feed); empty when it has
    // none.
    private Optional<String> registryField(final String build, final String feed) {
        try {
            return besideFeed.registry(build, feed)
                    .map(found -> found.state().get(SourceTypeProfiles.FIELD))
                    .filter(field -> field instanceof String text && !text.isBlank())
                    .map(String.class::cast);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No registry read for feed {}: {}", feed, e.getMessage()));
            return Optional.empty();
        }
    }

    // The rows of the feed's registry (the build's, else the one beside the feed); none when it has none.
    private List<SourceTypeRows.Row> registryRows(final String build, final String feed) {
        try {
            return besideFeed.registry(build, feed)
                    .map(found -> SourceTypeRegistry.rows(found.state()))
                    .orElse(List.of());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No registry read for feed {}: {}", feed, e.getMessage()));
            return List.of();
        }
    }

    // Every source type, told apart by the rows a scope kept (another build's) or the registry's, for reading again
    // the streams a narrower scope read; null when no source type field is kept.
    private SourceTypeScope readerOf(final Map<String, Object> sources, final String build, final String feed) {
        if (!(sources.get(SourceTypeProfiles.FIELD) instanceof final String field) || field.isBlank()) {
            return null;
        }
        final List<SourceTypeRows.Row> kept = SourceTypeScope.rowsOf(JsonValues.mapOrEmpty(
                sources.get(SourceTypeProfiles.SCOPE)).get(SourceTypeScope.ROWS));
        return new SourceTypeScope(build, field, kept.isEmpty()
                ? registryRows(build, feed)
                : kept, null);
    }

    // What the call read through the build's scope: each stream read signed by it (kept in the survey state, so a
    // scope that adds source types reads them again for those), the scope and its share of the feed said, and the
    // records of other source types passed over.
    private static void noteScope(final Map<String, Object> result,
                                  final StreamScopes scopes,
                                  final Reading reading,
                                  final List<SurveyDepth.Part> depth,
                                  final Map<String, Object> keptSources,
                                  final SourceTypeProfiles profiles) {
        if (scopes.scope == null && scopes.readAgain.isEmpty()) {
            return;
        }
        final Set<Long> read = new TreeSet<>(reading.streamsRead());
        depth.forEach(part -> read.add(part.stream()));
        final Map<String, Object> signed = new LinkedHashMap<>();
        for (final long stream : read) {
            if (scopes.scope != null) {
                signed.put(String.valueOf(stream), scopes.scope.signature());
            } else if (scopes.readAgain.containsKey(stream)) {
                signed.put(String.valueOf(stream), List.of(SourceTypeScope.ALL));
            }
        }
        if (!signed.isEmpty()) {
            result.put(SurveyDoc.SCOPE_READ, signed);
        }
        if (!scopes.readAgain.isEmpty()) {
            final List<Long> again = scopes.readAgain.keySet().stream().filter(read::contains).toList();
            if (!again.isEmpty()) {
                result.put("read_again", "Stream(s) " + again + " were read before for other source types only: "
                                         + "read again for those they weren't, so the survey's coverage of them "
                                         + "starts again.");
            }
        }
        if (scopes.scope == null) {
            return;
        }
        final Map<String, Object> sources = profiles == null
                ? keptSources
                : SourceTypeProfiles.merge(keptSources, profiles.toState(Map.of()));
        final Map<String, Object> share = scopes.scope.share(sources);
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("build", scopes.scope.build());
        said.put(SourceTypeScope.SOURCE_TYPES, share.get(SourceTypeScope.SOURCE_TYPES));
        said.put("share_percent", share.get("share_percent"));
        said.put("records_passed_over", scopes.shapes.passedOver());
        said.put("note", "Only the scope's records were surveyed (records_read, the kinds, coverage); the "
                         + scopes.shapes.passedOver() + " record(s) of other source types read past were counted by "
                         + "source type for the registry, and nothing more.");
        result.put("scope", said);
        if (result.get("coverage") instanceof final String coverage) {
            result.put("coverage", coverage + " (within the scope: " + scopes.scope.shareSaid(sources) + ")");
        }
    }

    // The call's result. An aggregated feed's shapes and locations each say the source types their records are of (by
    // the rows of `naming`, the scope's or the registry's; the source type field's values where there are none).
    // Otherwise an agent can check its group's translation with an address from a record outside the group, as nothing
    // says which source type an example was of, and the check finds nothing.
    private Map<String, Object> result(final Outcome outcome,
                                       final Reading reading,
                                       final Shapes shapes,
                                       final ToolCallContext context,
                                       final SourceTypeScope naming) {
        final List<Map<String, Object>> found = new ArrayList<>(shapes.shapes().values().stream()
                .filter(shape -> count(shape) > 0)
                .toList());
        found.sort(Comparator.comparingLong(SurveyFeedTool::count).reversed());
        final Map<String, Long> counts = new LinkedHashMap<>();
        found.forEach(shape -> counts.put(signature(shape), count(shape)));
        final List<Map<String, Object>> newShapes = found.stream()
                .filter(shape -> !Boolean.TRUE.equals(shape.get("known")))
                .toList();
        // Fields new to a kind an earlier survey knew (a build's): something new, as a new kind is.
        final Map<String, String> newFields = shapes.newFields();
        final List<Map<String, Object>> toStep = outcome.known()
                ? found.stream()
                .filter(shape -> !Boolean.TRUE.equals(shape.get("known")) || newFields.containsKey(signature(shape)))
                .toList()
                : found;
        final Map<String, String> drop = SurveyDoc.dropped(outcome.state());
        final List<Long> readIds = reading.streamsRead();
        // A stream Stroom couldn't read was tried, but never counts towards covered (otherwise a stream still being
        // written, tried and failed, makes "every stream read whole").
        final List<Long> unreadable = unreadable(reading.perStream);
        final int readable = (int) readIds.stream().filter(id -> !unreadable.contains(id)).count();
        final List<Long> partly = reading.perStream.stream()
                .filter(stream -> Boolean.TRUE.equals(stream.get("head_only")))
                .map(stream -> ((Number) stream.get("stream")).longValue())
                .toList();
        final boolean chosen = !outcome.chosen().isEmpty();
        // Covered: a full batch after the first added nothing new, or the feed has no unread streams left (fewer
        // than asked for were there to pick); chosen streams: every one was read, so the sample is covered as far
        // as it goes.
        final boolean nothingNew = outcome.known() && newShapes.isEmpty() && newFields.isEmpty()
                                   && readable >= outcome.maxStreams();
        boolean saturated = nothingNew || outcome.exhausted() || chosen;
        // Not when a given stream, or the feed's last, was read only in part: the kinds of event further in weren't
        // seen (e.g. 334 of a stream's 1,000 records read is not "covered: every stream ... read").
        final boolean wholeOnly = chosen || outcome.exhausted();
        saturated = saturated && !(wholeOnly && !partly.isEmpty()) && !reading.stopped();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", outcome.feed());
        result.put("format", reading.format());
        result.put("time_range", outcome.span());
        result.put("streams_read", readIds);
        if (!partly.isEmpty()) {
            result.put(SurveyDoc.STREAMS_IN_PART, partly);
        }
        if (!reading.shortOfSample.isEmpty()) {
            result.put(SurveyDoc.SHORT_OF_SAMPLE, List.copyOf(reading.shortOfSample));
        }
        result.put("records_read", reading.recordsRead);
        if (reading.formats.mixed()) {
            // Records of more than one envelope format, each part read in its own.
            result.put(SurveyDoc.FORMATS, reading.formats.formats());
        }
        if (reading.formats.readAs() > 0) {
            result.put("format_note", reading.formats.readAs() + " part(s) of fewer than "
                                      + SurveyFormats.FORMAT_LINES + " lines, too few to tell their own format, read "
                                      + "as " + reading.formats.lineFormat() + ", the format of the survey's lines "
                                      + "together");
        }
        if (RecordSplitter.XML.equals(reading.format()) && NullSafe.isNonEmptyString(reading.firstChunk.root())) {
            // An XML document's root, with its namespace, which its records (the examples) inherit.
            result.put("records_in", reading.firstChunk.root().lines().findFirst().orElse(""));
        }
        result.put("saturated", saturated);
        result.put("coverage", reading.stopped()
                ? stoppedCoverage(context, readIds.size(), outcome.picked())
                : coverage(outcome, saturated, readable, unreadable.size(), partly, reading.recordsRead));
        result.put("per_stream", reading.perStream);
        if (!reading.sentinelWarnings.isEmpty()) {
            result.put("sentinel_warnings", List.copyOf(reading.sentinelWarnings));
        }
        // A text field listing items written word:value, no space after the colon, in the records read: read by no
        // pairs reading, so said.
        final List<String> unreadItems = UnreadItems.notesOfChosenTexts(unreadItemsLookedAt(found, shapes));
        if (!unreadItems.isEmpty()) {
            result.put(UNREAD_ITEMS, unreadItems);
        }
        // Record fields that are one name once white space is normalised: named, nothing asked (the draft asks).
        final String clashes = NameClashes.surveyNote(shapes.nameClashes());
        if (clashes != null) {
            result.put(NAME_CLASHES, clashes);
        }
        if (!reading.quotedNewlinesIn.isEmpty()) {
            result.put("quoted_newlines", QUOTED_NEWLINES_NOTE.replace("{streams}",
                    String.valueOf(List.copyOf(reading.quotedNewlinesIn))));
        }
        putKinds(result, kinds(found), outcome.keptInDoc());
        final List<String> everyKindHas = fieldsEveryKindHas(found, shapes.fieldBlocks());
        if (!everyKindHas.isEmpty()) {
            result.put("fields_every_kind_has", KindGroups.listed(everyKindHas));
        }
        result.put("kinds", shapesShown(found, counts, drop, naming, shapes.fieldBlocks(), everyKindHas));
        result.put("new_kinds", newShapes.size());
        if (!newFields.isEmpty()) {
            final Map<String, String> said = new LinkedHashMap<>();
            newFields.entrySet().stream().limit(MOST_NEW_FIELD_KINDS).forEach(e -> said.put(e.getKey(),
                    e.getValue()));
            result.put("new_fields", said);
            if (newFields.size() > MOST_NEW_FIELD_KINDS) {
                result.put("new_fields_more", newFields.size() - MOST_NEW_FIELD_KINDS);
            }
        } else if (outcome.known() && !shapes.fieldsTracked()) {
            result.put("new_fields", "not tracked without a build: covered by new kinds alone");
        }
        // The survey's field blocks, for its document only (FeedSampling#keep takes them out of the result).
        result.put(SurveyDoc.FIELD_BLOCKS, shapes.fieldBlocks().toState());
        result.put(SurveyDoc.FIELDS_UNTRACKED, shapes.fieldBlocks().untracked());
        final Map<String, Object> splits = new LinkedHashMap<>();
        shapes.splits().forEach((made, from) -> splits.put(String.valueOf(made), from));
        result.put(SurveyDoc.BLOCK_SPLITS, splits);
        // Records of a kind left untranslated are stepped too, expecting no Event.
        result.put("locations", locations(toStep, drop, naming));
        result.put("hint", FeedSampling.hint(covered(saturated, nothingNew, chosen),
                !newShapes.isEmpty() || !newFields.isEmpty(), outcome.known(), outcome.planned()));
        return result;
    }

    // Why a call counts as covered, as its hint says it: a sample (given or the build's) read, the feed's every
    // stream read, or a full batch with nothing new.
    private static FeedSampling.Covered covered(final boolean saturated,
                                                final boolean nothingNew,
                                                final boolean chosen) {
        if (!saturated) {
            return FeedSampling.Covered.NOT_YET;
        }
        if (chosen) {
            return FeedSampling.Covered.SAMPLE_READ;
        }
        return nothingNew
                ? FeedSampling.Covered.NOTHING_NEW
                : FeedSampling.Covered.FEED_READ;
    }

    // The records the unread_items note looks at: each shape's records read that may list word:value items
    // (Shapes#keepListing), then its examples, taken a shape at a time, the rarest shape first, so the few records of a
    // rare shape, or rare within its shape (e.g. a case management feed's audit messages, a few in 5,000 records of one
    // shape, never among its examples), aren't crowded out of the most looked at.
    private static List<String> unreadItemsLookedAt(final List<Map<String, Object>> found, final Shapes shapes) {
        final List<Map<String, Object>> rarestFirst = new ArrayList<>(found);
        rarestFirst.sort(Comparator.comparingLong(SurveyFeedTool::count));
        final List<List<String>> groups = new ArrayList<>();
        for (final Map<String, Object> shape : rarestFirst) {
            final List<String> group = new ArrayList<>(shapes.listing(signature(shape)));
            JsonValues.maps(shape.get("examples")).stream()
                    .map(example -> String.valueOf(example.get("text")))
                    .filter(text -> !group.contains(text))
                    .forEach(group::add);
            groups.add(group);
        }
        return UnreadItems.takeInTurn(groups);
    }

    private static String coverage(final Outcome outcome,
                                   final boolean saturated,
                                   final int readable,
                                   final int unreadable,
                                   final List<Long> partly,
                                   final long recordsRead) {
        // At the most a call reads, a stream is sampled (its head and windows to its end), never read whole: said so,
        // not to read again at the size just read (otherwise the agent is told to survey again with 5,000,000 after a
        // call with 5,000,000).
        final String again = outcome.limits().maxChars() >= MAX_CHARS
                ? "They are bigger than a call reads: their head and windows spread to their end were read "
                  + "(per_stream windows). Step records further in with step_records to check them; a kind of event "
                  + "in none of them may still be there, which review_coverage finds once the feed is processed"
                : "Survey them again with stream_ids=" + partly + " and max_chars_per_stream="
                  + Math.min(MAX_CHARS, (long) outcome.limits().maxChars() * 4) + " (up to 5,000,000)";
        final boolean chosen = !outcome.chosen().isEmpty();
        if (chosen && !partly.isEmpty()) {
            return "NOT COVERED: only part of stream(s) " + partly + " was read (" + recordsRead + " records: a "
                   + "head, and windows spread to the end where per_stream gives windows); "
                   + "there may be other kinds of event further in. " + again;
        }
        if (chosen) {
            return "all " + (readable + unreadable) + " given stream(s) read whole" + butUnreadable(unreadable)
                   + ": these are the kinds of event the sample holds";
        }
        if (outcome.exhausted() && !partly.isEmpty()) {
            return "NOT COVERED: every stream in the feed was picked, but only part of stream(s) " + partly
                   + " was read (" + recordsRead + " records); there may be other kinds of event further in. "
                   + again;
        }
        if (outcome.exhausted()) {
            return "covered: every stream in the feed has been read whole" + butUnreadable(unreadable);
        }
        if (saturated) {
            final String heads = partly.isEmpty()
                    ? ""
                    : " (only part of stream(s) " + partly + ": big streams are sampled, their head and windows "
                      + "further in)";
            return "covered: no new kinds of event or fields in the last " + readable + " streams read" + heads
                   + butUnreadable(unreadable);
        }
        return "NOT COVERED YET: keep surveying before treating the translation as complete";
    }

    // The coverage of a call its time limit stopped: not covered, whatever was found.
    private static String stoppedCoverage(final ToolCallContext context, final int read, final int picked) {
        return "NOT COVERED YET: this session's time limit for a call (" + limitText(context) + ") stopped the "
               + "survey after " + read + " of the " + picked + " streams picked; call again with "
               + "skip_stream_ids=every stream read so far to read the others, and keep surveying before treating "
               + "the translation as complete";
    }

    // The fields every kind's records have (each kind's blocks all its records have, in common): said once, not with
    // each kind.
    private static List<String> fieldsEveryKindHas(final List<Map<String, Object>> found, final FieldBlocks blocks) {
        Set<Integer> common = null;
        for (final Map<String, Object> kind : found) {
            if (JsonValues.mapOrEmpty(kind.get(KindEntries.BLOCKS)).isEmpty()) {
                continue;
            }
            final Set<Integer> always = new TreeSet<>(KindEntries.always(kind));
            if (common == null) {
                common = always;
            } else {
                common.retainAll(always);
            }
        }
        return common == null || found.size() < 2
                ? List.of()
                : blocks.fieldsOf(common);
    }

    // A kind's fields, as its records have them: those all have (beyond those every kind has), then those some have
    // with how many, each list cut short (`and 120 others`); empty for a kind of no fields (text).
    private static String fieldsSaid(final Map<String, Object> kind,
                                     final FieldBlocks blocks,
                                     final List<String> everyKindHas) {
        final Map<String, Object> counted = JsonValues.mapOrEmpty(kind.get(KindEntries.BLOCKS));
        if (counted.isEmpty()) {
            return "";
        }
        final List<String> always = new ArrayList<>(blocks.fieldsOf(KindEntries.always(kind)));
        always.removeAll(everyKindHas);
        final Map<String, Integer> sometimes = new LinkedHashMap<>();
        counted.entrySet().stream()
                .filter(held -> ((Number) held.getValue()).longValue() < count(kind))
                .sorted((a, b) -> Long.compare(((Number) b.getValue()).longValue(),
                        ((Number) a.getValue()).longValue()))
                .forEach(held -> blocks.fieldsOf(Integer.parseInt(held.getKey())).forEach(field ->
                        sometimes.put(field, ((Number) held.getValue()).intValue())));
        final List<String> parts = new ArrayList<>();
        if (!always.isEmpty()) {
            parts.add("always: " + KindGroups.listed(always));
        }
        if (!sometimes.isEmpty()) {
            parts.add("sometimes: " + KindGroups.counted(sometimes));
        }
        return String.join("; ", parts);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> shapesShown(final List<Map<String, Object>> found,
                                                         final Map<String, Long> counts,
                                                         final Map<String, String> drop,
                                                         final SourceTypeScope naming,
                                                         final FieldBlocks blocks,
                                                         final List<String> everyKindHas) {
        final List<Map<String, Object>> shown = new ArrayList<>();
        int withMore = 0;
        for (final Map<String, Object> shape : found.subList(0, Math.min(60, found.size()))) {
            final String signature = signature(shape);
            final List<Long> streams = (List<Long>) shape.get("streams");
            final List<Map<String, Object>> examples = (List<Map<String, Object>>) shape.get("examples");
            final Map<String, Object> entry = entry("kind", signature, "new",
                    !Boolean.TRUE.equals(shape.get("known")), "count", count(shape),
                    "share_percent", Shapes.share(counts, signature),
                    "streams", new ArrayList<>(streams.subList(0, Math.min(10, streams.size()))),
                    "example", examples.isEmpty()
                            ? null
                            : head(String.valueOf(examples.getFirst().get("text")), 500),
                    "locations", examples.stream().map(example -> example.get("location")).toList());
            final String fields = fieldsSaid(shape, blocks, everyKindHas);
            if (!fields.isEmpty()) {
                entry.put("fields", fields);
            }
            final List<String> sourceTypes = sourceTypesOf(shape, naming);
            if (!sourceTypes.isEmpty()) {
                entry.put(SourceTypeScope.SOURCE_TYPES, sourceTypes);
            }
            // More of the shape's records where their text differs (the agent classifies a kind better from several
            // of its records), for the commonest shapes, kept short.
            final String firstKey = Shapes.exampleKey(examples.isEmpty()
                    ? null
                    : examples.getFirst().get("text"));
            final Set<String> keys = new HashSet<>();
            final List<String> more = examples.stream().skip(1)
                    .map(example -> String.valueOf(example.get("text")))
                    .filter(text -> !Shapes.exampleKey(text).equals(firstKey) && keys.add(Shapes.exampleKey(text)))
                    .limit(MORE_EXAMPLES)
                    .map(text -> head(text, MORE_EXAMPLE_CHARS))
                    .toList();
            if (!more.isEmpty() && withMore < SHAPES_WITH_MORE) {
                entry.put("more_examples", more);
                withMore++;
            }
            if (drop.containsKey(signature)) {
                entry.put("handling", "drop");
                entry.put("reason", drop.get(signature));
            }
            shown.add(entry);
        }
        return shown;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> locations(final List<Map<String, Object>> toStep,
                                                       final Map<String, String> drop,
                                                       final SourceTypeScope naming) {
        final List<Map<String, Object>> locations = new ArrayList<>();
        for (final Map<String, Object> shape : toStep) {
            final String signature = signature(shape);
            final List<String> sourceTypes = sourceTypesOf(shape, naming);
            for (final Map<String, Object> example : (List<Map<String, Object>>) shape.get("examples")) {
                final Map<String, Object> location = new LinkedHashMap<>((Map<String, Object>) example.get(
                        "location"));
                location.put("kind", signature);
                if (!sourceTypes.isEmpty()) {
                    location.put(SourceTypeScope.SOURCE_TYPES, sourceTypes);
                }
                if (drop.containsKey(signature)) {
                    location.put("expect", "none");
                }
                locations.add(location);
            }
        }
        return locations;
    }

    /// The source types an aggregated feed's shape's records are of: the source type field's values they had
    /// ([Shapes#SOURCE_VALUES]), each named by the first of the rows that matches it, or as itself where there are
    /// no rows or none matches.
    ///
    /// @param shape  A shape found.
    /// @param naming The scope or registry whose rows name the values, or null.
    /// @return The source types, in the order first met; none for a feed with no source type field.
    static List<String> sourceTypesOf(final Map<String, Object> shape, final SourceTypeScope naming) {
        final Set<String> named = new LinkedHashSet<>();
        for (final String value : JsonValues.strings(shape.get(Shapes.SOURCE_VALUES))) {
            named.add(naming == null
                    ? value
                    : SourceTypeRows.first(naming.rows(), value).map(SourceTypeRows.Row::name).orElse(value));
        }
        return List.copyOf(named);
    }

    // Writes the survey into the build's survey doc (creating it the first time).
    // The fields named like kind fields the call found no kind fields (their values each a record's own), kept with
    // the survey so later calls don't sign records by them either; none said when there are none.
    private static void noteNotKinds(final Map<String, Object> result, final Shapes shapes) {
        if (!shapes.notKinds().isEmpty()) {
            result.put(SurveyDoc.NOT_KINDS, shapes.notKinds());
        }
    }

    private Map<String, Object> keep(final ToolCallContext context,
                                     final SurveyRecords kept,
                                     final Map<String, Object> result,
                                     final Map<String, Map<String, Object>> shapes) {
        if (kept.fewer() != null) {
            // The user's agreement to fewer streams a call, kept with the build's survey.
            result.put(SurveyDoc.FEWER_STREAMS, kept.fewer());
        }
        return FeedSampling.keep(surveyDocuments.records(context.session()), kept.build(), kept.record(),
                kept.state(), result, shapes, kept.examples());
    }

    // Streams found as the user, stopping when the call's time is up.
    private List<Meta> find(final ExpressionOperator expression, final int limit, final boolean newestFirst) {
        ToolDeadline.check();
        return NullSafe.list(NullSafe.get(streamReader.find(expression, limit, newestFirst), ResultPage::getValues))
                .stream()
                .map(MetaRow::getMeta)
                .toList();
    }

    // The first message of finding streams is said; the rest now and then.
    private static Consumer<String> finding(final CallProgress progress) {
        final boolean[] first = {true};
        return message -> {
            if (first[0]) {
                first[0] = false;
                progress.say(message);
            } else {
                progress.nowAndThen(message);
            }
        };
    }

    // True once the call's time limit has passed; the call stops at once if its thread is interrupted (the run
    // stopped, or the client gave up on the request).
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

    // A survey call runs within the session's query time limit, not its tool time limit (with 30 s a call reads only 15
    // to 20 streams of 3 MB): the limit given for the call where there is one, else the query time limit, else the tool
    // time limit.
    private static Optional<Duration> timeLimit(final ToolCallContext context) {
        if (context.givenTimeLimit().isPresent()) {
            return context.givenTimeLimit();
        }
        final Optional<Duration> query = Optional.ofNullable(NullSafe.get(context.limits().workspace(),
                AiWorkspaceConfig::getQueryTimeLimit, StroomDuration::getDuration));
        return query.isPresent()
                ? query
                : context.timeLimit();
    }

    // The survey stops short of its limit by a margin, for its partial results to be written and returned before the
    // call itself is cut (otherwise, with the survey's limit the query time limit, as is the call's, the call is cut as
    // the survey stops and its results are lost).
    private static <T> T withinTimeLimit(final ToolCallContext context, final Supplier<T> work) {
        final Optional<Duration> limit = timeLimit(context);
        return limit.isPresent()
                ? ToolDeadline.run(surveyLimit(limit.get()), work)
                : work.get();
    }

    /// @param limit The call's time limit.
    /// @return How long the survey reads within it: the limit less a margin for what is done after
    /// ([PipelineStepping#MARGIN], or a quarter of a short limit).
    static Duration surveyLimit(final Duration limit) {
        final Duration quarter = limit.dividedBy(4);
        return limit.minus(quarter.compareTo(PipelineStepping.MARGIN) < 0
                ? quarter
                : PipelineStepping.MARGIN);
    }

    private static String limitText(final ToolCallContext context) {
        return timeLimit(context)
                .map(limit -> limit.toMillis() % 1000 == 0
                        ? limit.toSeconds() + " s"
                        : limit.toMillis() + " ms")
                .orElse("none");
    }

    private static Map<String, String> span(final List<Meta> metas) {
        final List<Long> times = metas.stream().map(Meta::getCreateMs).filter(ms -> ms != 0).toList();
        if (times.isEmpty()) {
            return Map.of();
        }
        final Map<String, String> span = new LinkedHashMap<>();
        span.put("oldest", FeedSampling.iso(times.stream().mapToLong(Long::longValue).min().orElseThrow()));
        span.put("newest", FeedSampling.iso(times.stream().mapToLong(Long::longValue).max().orElseThrow()));
        return span;
    }

    // An integer argument within bounds, or null if it was not given.
    private Integer bounded(final ToolCall call, final String name, final int min, final int max) {
        return bounded(call, name, min, max, "a whole number from " + min + " to " + max);
    }

    // As above, saying what it must be in the words given.
    private Integer bounded(final ToolCall call, final String name, final int min, final int max, final String must) {
        if (stringArg(call, name) == null) {
            return null;
        }
        final Integer value = intArg(call, name);
        if (value == null || value < min || value > max) {
            throw new ToolRefusal(name + " must be " + must + ", not '" + stringArg(call, name) + "'");
        }
        return value;
    }

    private static int orDefault(final Integer value, final int otherwise) {
        return value == null
                ? otherwise
                : value;
    }

    private static long count(final Map<String, Object> shape) {
        return ((Number) shape.get("count")).longValue();
    }

    private static String signature(final Map<String, Object> shape) {
        return String.valueOf(shape.get("signature"));
    }

    // The values of the fields that name the kind of event, each with how many records hold it, over every shape
    // found (not only those shown), commonest first, so a survey (790 KB, say) whose
    // shapes are combinations of x-type and x-action needn't be regrouped with jq.
    static Map<String, Map<String, Long>> kinds(final List<Map<String, Object>> found) {
        final Map<String, Long> counts = new LinkedHashMap<>();
        found.forEach(shape -> counts.merge(signature(shape), count(shape), Long::sum));
        return KindValues.count(counts);
    }

    /// Puts the kind values in a reply as it shows them: the first [#MAX_KIND_FIELDS] fields, each with its commonest
    /// [#MAX_KIND_VALUES] values, how many it has (`distinct`) and how many are left out (`left_out`); what was left
    /// out said in `kinds_warnings` (otherwise 25 values are shown and the rest dropped unsaid, so rarer kinds are
    /// never proposed as event types). The survey doc lists every value.
    ///
    /// @param result    The reply.
    /// @param kinds     Every value of each kind field ([#kinds(List)]).
    /// @param keptInDoc True if the survey is kept in a build's survey doc, which lists them all.
    static void putKinds(final Map<String, Object> result,
                         final Map<String, Map<String, Long>> kinds,
                         final boolean keptInDoc) {
        if (kinds.isEmpty()) {
            return;
        }
        final Map<String, Object> shown = new LinkedHashMap<>();
        final List<String> warnings = new ArrayList<>();
        final List<String> fields = new ArrayList<>(kinds.keySet());
        for (final String field : fields.subList(0, Math.min(MAX_KIND_FIELDS, fields.size()))) {
            final Map<String, Long> values = kinds.get(field);
            final Map<String, Long> commonest = new LinkedHashMap<>();
            values.entrySet().stream()
                    .limit(MAX_KIND_VALUES)
                    .forEach(value -> commonest.put(value.getKey(), value.getValue()));
            shown.put(field, entry("distinct", values.size(), "left_out", values.size() - commonest.size(),
                    "values", commonest));
            if (values.size() > MAX_KIND_VALUES) {
                warnings.add(field + ": " + MAX_KIND_VALUES + " of " + values.size() + " values shown (" + (keptInDoc
                        ? "the rest are in the survey doc"
                        : "the rest aren't kept: survey with a build to keep them in its survey doc")
                             + "). Rare kinds may be among those not shown: read the full list before proposing "
                             + "event types.");
            }
        }
        if (fields.size() > MAX_KIND_FIELDS) {
            warnings.add("More than " + MAX_KIND_FIELDS + " fields name the kind of event; not shown: "
                         + String.join(", ", fields.subList(MAX_KIND_FIELDS, fields.size())) + ". Ask the user "
                         + "which fields tell the kinds apart, or pass " + KIND_FIELD_ARG + ".");
        }
        result.put("kind_values", shown);
        if (keptInDoc) {
            result.put("kind_values_full_list", "every value of each kind field, in the survey doc's "
                                          + SurveyDoc.KIND_VALUES_HEADING.substring(3) + " section");
        }
        if (!warnings.isEmpty()) {
            result.put("kind_values_warnings", warnings);
        }
    }

    // The first characters of a text, counted in code points (a character outside the BMP is one).
    private static String head(final String text, final int chars) {
        return text.codePointCount(0, text.length()) <= chars
                ? text
                : text.substring(0, text.offsetByCodePoints(0, chars));
    }

    // Why no stream gave records: each stream's (and part's) error or note, the first few, each cut short (e.g. every
    // part of an Azure audit feed failing to split, where a bare refusal would leave the agent to guess why).
    static String whyNothingReadable(final List<Map<String, Object>> perStream) {
        final List<String> said = perStream.stream()
                .filter(stream -> stream.get("error") != null || stream.get("note") != null)
                .map(stream -> "stream " + stream.get("stream") + (stream.get("part") == null
                        ? ""
                        : " part " + stream.get("part")) + ": " + head(String.valueOf(
                        stream.get("error") != null
                                ? stream.get("error")
                                : stream.get("note")), MOST_SAID_CHARS))
                .toList();
        if (said.isEmpty()) {
            return "no stream gave any records";
        }
        final String more = said.size() > MOST_SAID_STREAMS
                ? "; and " + (said.size() - MOST_SAID_STREAMS) + " more"
                : "";
        return String.join("; ", said.subList(0, Math.min(MOST_SAID_STREAMS, said.size()))) + more;
    }

    private static String whyNothingReadable(final Reading reading) {
        return whyNothingReadable(reading.perStream);
    }

    private static Map<String, Object> entry(final Object... keysAndValues) {
        final Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }


    // --------------------------------------------------------------------------------


    /// A call's arguments.
    ///
    /// @param feed            The feed named, or null.
    /// @param streamType      The stream type to sample.
    /// @param streamIds       The streams named, or none.
    /// @param maxStreams      Streams to read in the call.
    /// @param skipStreamIds   Streams already read.
    /// @param knownSignatures Kinds from earlier calls (their keys).
    /// @param maxChars        The most characters of a part, or null for the default.
    /// @param maxParts        The most parts of a stream, or null for the default.
    /// @param maxRecords      The most records of a stream, or null for the default.
    /// @param examples        The most examples a shape.
    /// @param build           The build to keep the survey in, or null.
    /// @param readDeeper      What the user said of reading parts deeper, or null.
    /// @param kindField       The kind field the user gave, or null.
    /// @param acceptAsIs      The user's going ahead with the survey as it is, or null.
    /// @param sourceTypeField The source type field the user gave (or `none`), or null.
    /// @param aggregated      True when the user said the feed aggregates sources.
    /// @param find            The registry row whose records are looked for, or null.
    /// @param maxStreamsGiven True when the call gave max_streams (not the default).
    private record Request(String feed,
                           String streamType,
                           List<Long> streamIds,
                           int maxStreams,
                           List<Long> skipStreamIds,
                           List<String> knownSignatures,
                           Integer maxChars,
                           Integer maxParts,
                           Integer maxRecords,
                           int examples,
                           String build,
                           String readDeeper,
                           String kindField,
                           String acceptAsIs,
                           String sourceTypeField,
                           boolean aggregated,
                           boolean wholeFeed,
                           String find,
                           boolean maxStreamsGiven,
                           String from,
                           String to,
                           Integer latestHours,
                           Integer maxStreamsAsked) {

        // The request with no accept_as_is: the survey reads on.
        Request withoutAcceptAsIs() {
            return new Request(feed, streamType, streamIds, maxStreams, skipStreamIds, knownSignatures, maxChars,
                    maxParts, maxRecords, examples, build, readDeeper, kindField, null, sourceTypeField, aggregated,
                    wholeFeed, find, maxStreamsGiven, from, to, latestHours, maxStreamsAsked);
        }
    }

    /// How much of each stream is read.
    ///
    /// @param maxChars      The most characters of each part's head (its own, not shared by a stream's parts).
    /// @param maxParts      The most parts of a stream, chosen spread through it.
    /// @param maxRecords    The most records of each part.
    /// @param whole         Whether the streams are to be read whole (a sample's, or a feed's last): each part in
    ///                      order from its start, so the user can have it read deeper.
    /// @param maxEventChars The longest event of a part that is one JSON array kept (a longer one is left out).
    private record Limits(int maxChars, int maxParts, int maxRecords, boolean whole, int maxEventChars) {

    }

    /// Where the survey is kept.
    ///
    /// @param build    The build, or null.
    /// @param record   The build's survey doc for the feed as read before the survey, or null.
    /// @param state    The state read from it, or null.
    /// @param examples The most examples kept a shape.
    /// @param fewer    The streams a call the user agreed to, or null.
    private record SurveyRecords(String build,
                                 SurveyRecord record,
                                 Map<String, Object> state,
                                 int examples,
                                 Integer fewer) {

    }

    /// The source type field, as decided for the call.
    ///
    /// @param decision What the survey state keeps of it (`field` or `aggregated: false`, `by`, `at`), or null
    ///                 when nothing is decided.
    /// @param field    The field, or null.
    /// @param early    A result to return at once (the user is to be asked in the chat), or null.
    /// @param changed  True when it differs from the one the survey kept: the old counts go.
    private record SourceDecision(Map<String, Object> decision,
                                  String field,
                                  Map<String, Object> early,
                                  boolean changed) {

    }

    /// What the build's survey kept, as a call reads it.
    ///
    /// @param record  The build's survey doc, or null.
    /// @param state   Its state (streams since deleted left out), or null.
    /// @param sources Its source types (field, counts, scope), or empty.
    /// @param kinds   Its kind fields, or empty.
    /// @param gone    Streams it read that have been deleted since.
    /// @param dropped Shapes seen only in those streams.
    private record Surveyed(SurveyRecord record,
                            Map<String, Object> state,
                            Map<String, Object> sources,
                            Map<String, Object> kinds,
                            Set<Long> gone,
                            Set<String> dropped) {

    }

    /// A search for one registry row's records.
    ///
    /// @param row        The row.
    /// @param named      True when the streams were named (stream_ids), not picked from the feed.
    /// @param older      True when the feed has older streams than those picked.
    /// @param passedOver The records of other source types read past.
    private record Search(SourceTypeRows.Row row, boolean named, boolean older, long passedOver) {

    }

    /// The streams the source type candidates are read from, and how.
    ///
    /// @param streams     The streams, in the order picked.
    /// @param perStream   The most records read from each one's head.
    /// @param spreadOver  What they were picked spread over, in words (the feed's life, a window, the build's
    ///                    sample), or null when they were named by id.
    /// @param widened     True when the call reads more than by default: the user asked for it.
    /// @param moreStreams True when a call could read the candidates from more streams.
    /// @param inSample    True when they are a window's or the build's sample's: max_streams names the sample, so
    ///                    the candidates are widened by max_records_per_stream only.
    /// @param indication  True when they are the build's sample's, as many as a share of its reading budget holds:
    ///                    an indication only, the source type census reading the field of the whole sample after.
    record CandidateRead(List<Meta> streams,
                         int perStream,
                         String spreadOver,
                         boolean widened,
                         boolean moreStreams,
                         boolean inSample,
                         boolean indication) {

    }

    // The heads of the streams the candidates are read from, parsed and put together, read when first asked for.
    private static final class Heads {

        private final Function<Heads, List<Map<String, Object>>> reader;
        private final CandidateRead read;
        // The streams read, as far as the call's time let them be.
        private final List<Meta> readFrom = new ArrayList<>();
        // Their heads, as read, for the candidates' values to be counted further in.
        private final List<SourceValueCounts.Head> streamHeads = new ArrayList<>();
        private final List<Meta> picked;
        private List<Map<String, Object>> records;
        private boolean cut;

        private Heads(final Function<Heads, List<Map<String, Object>>> reader,
                      final CandidateRead read,
                      final List<Meta> picked) {
            this.reader = reader;
            this.read = read;
            this.picked = picked;
        }

        // What the heads are, as the form and the agent are told it: the streams read, as far as the call's time
        // let them be.
        private String said() {
            final int count = get().size();
            return readSaid(count, readFrom, read.spreadOver(), picked);
        }

        // True when a call could read more for the candidates: more streams, or further into those read. Never in the
        // build's sample: the census reads the field of all of it once the user answers.
        private boolean canReadMore() {
            if (read.indication()) {
                return false;
            }
            get();
            return read.moreStreams() || readFrom.size() < read.streams().size() || cut;
        }

        // How the agent has more read before the user answers, in a sentence; blank when there is no more.
        private String readMore() {
            if (!canReadMore()) {
                return "";
            }
            // Never fewer than a call's streams: that is the user's to confirm in a form of its own.
            final String records = MAX_RECORDS_ARG + " over " + read.perStream() + " (records from each stream)";
            final String how;
            if (read.inSample()) {
                // The sample sets the streams: max_streams would take its place.
                how = records + " (the candidates' streams are spread over the sample, which sets them)";
            } else if (read.moreStreams()) {
                how = MAX_STREAMS_ARG + " of " + Math.max(FeedSampling.SURVEY_STREAMS, read.streams().size() + 1)
                      + " or more (streams), or " + records;
            } else {
                how = records + ", every stream being read already";
            }
            return "To read more before they answer, call " + ToolName.SURVEY_FEED.id() + " again with " + how
                    + ": the form is shown "
                   + "again over the wider reading.";
        }

        private CandidateRead read() {
            return read;
        }

        private List<Map<String, Object>> get() {
            if (records == null) {
                records = reader.apply(this);
            }
            return records;
        }

        // Notes that a stream's head held more than was read of it.
        private void cut() {
            cut = true;
        }

        private boolean peekedAlready() {
            return records != null;
        }
    }

    // The build's sample for a call, and why it took another's place in this call (null when it didn't).
    private record CallSample(SurveySamples.Kept kept, String replaced) {

    }

    /// What the result is worked out from, besides what was read.
    ///
    /// @param feed       The feed.
    /// @param span       The feed's (or the streams') time range.
    /// @param chosen     The streams named, or none.
    /// @param exhausted  True if fewer streams were left to pick than the call reads.
    /// @param known      True if shapes were known from earlier calls.
    /// @param state      The survey doc's state, or null.
    /// @param picked     How many streams were picked to read.
    /// @param maxStreams Streams the call reads.
    /// @param limits     How much of each stream was read.
    // A window's streams: the window, how many were created in it, how many of those are left to read, this call's
    // share of them, and when the first and last were made.
    // The window's streams Stroom couldn't read in earlier calls are in unreadable, and not in left. Those still being
    // written are in none of them: beingWritten counts them.
    // A window's (or a sample's) streams: those to read (total), those left, the call's batch, and, for a window
    // holding more than are read, how many it holds (inScope). sample is the build's sample as the reply says it
    // (null for none), and pinned true for the build's sample (a window of time outside a build is not). For the
    // build's sample: its streams now (live, those still being written among them), the sample (kept), and why
    // it took another's place in this call (replaced, or null).
    private record WindowRead(SurveyWindow window,
                              int total,
                              int left,
                              List<Meta> batch,
                              Map<String, String> span,
                              List<Long> unreadable,
                              int beingWritten,
                              long inScope,
                              Map<String, Object> sample,
                              boolean pinned,
                              List<Meta> live,
                              SurveySamples.Kept kept,
                              String replaced) {

        // Whether this call reads the last of them.
        private boolean last() {
            return batch.size() == left;
        }

        // Which streams they are, after "the N streams": e.g. "created in the 48 hours to ...", "spread over the
        // 2,345 created in ...", "of the build's sample (...)".
        private String ofThem() {
            if (pinned) {
                return "of " + window.said();
            }
            return inScope > total
                    ? String.format(Locale.ROOT, "spread over the %,d created in %s", inScope, window.said())
                    : "created in " + window.said();
        }
    }

    private record Outcome(String feed,
                           Map<String, String> span,
                           List<Meta> chosen,
                           boolean exhausted,
                           boolean known,
                           Map<String, Object> state,
                           int picked,
                           int maxStreams,
                           Limits limits,
                           boolean keptInDoc,
                           boolean planned) {

    }

    // What each stream is read for: the build's scope; or, for a stream read before for other source types only, the
    // scope's source types it wasn't read for (its records counted by source type when it was first read).
    private static final class StreamScopes {

        private final Shapes shapes;
        private final SourceTypeScope scope;
        private final SourceTypeScope reader;
        private final Map<Long, List<String>> readAgain;
        private final SourceTypeProfiles profiles;
        // True for the source type census: its streams' records are split, never signed.
        private final boolean fieldOnly;

        private StreamScopes(final Shapes shapes,
                             final SourceTypeScope scope,
                             final SourceTypeScope reader,
                             final Map<Long, List<String>> readAgain,
                             final SourceTypeProfiles profiles) {
            this(shapes, scope, reader, readAgain, profiles, false);
        }

        private StreamScopes(final Shapes shapes,
                             final SourceTypeScope scope,
                             final SourceTypeScope reader,
                             final Map<Long, List<String>> readAgain,
                             final SourceTypeProfiles profiles,
                             final boolean fieldOnly) {
            this.shapes = shapes;
            this.scope = scope;
            this.reader = reader;
            this.readAgain = readAgain;
            this.profiles = profiles;
            this.fieldOnly = fieldOnly;
        }

        // What the source type census reads streams through: no scope, no shapes signed, no profiles.
        private static StreamScopes fieldOnly(final Shapes shapes) {
            return new StreamScopes(shapes, null, null, Map.of(), null, true);
        }

        // Sets the shapes to read a stream through what it is read for.
        private void prepare(final long stream) {
            final List<String> signed = readAgain.get(stream);
            if (signed != null && reader != null) {
                shapes.scope(reader.notReadFor(signed));
                shapes.observe(null);
                return;
            }
            shapes.scope(scope == null
                    ? null
                    : scope::inScope);
            shapes.observe(profiles == null
                    ? null
                    : profiles.observer());
        }

        // Whether a stream is read through a scope: its budget is of the scope's records.
        private boolean scoped(final long stream) {
            return scope != null || reader != null && readAgain.containsKey(stream);
        }
    }

    // What has been read so far.
    private static final class Reading {

        private final List<Map<String, Object>> perStream = new ArrayList<>();
        // The formats the call reads its records as (SurveyFormats).
        private final SurveyFormats formats;
        private long recordsRead;
        // The bytes of the parts' heads read.
        private long bytesRead;
        private RecordSplitter.Chunk firstChunk;
        private boolean stopped;
        // Streams whose delimited records hold a quoted value over several lines.
        private final Set<Long> quotedNewlinesIn = new LinkedHashSet<>();
        // Streams a part of which was skipped or not split: read short of the survey's depth.
        private final Set<Long> shortOfSample = new TreeSet<>();
        // Streams the call's time cut short, each with how far it was read (CutShort.depth).
        private final Map<Long, Map<String, Object>> cutByTime = new LinkedHashMap<>();
        // The streams whose values hold the sentinel in force for a field separator, each said once.
        private final Set<String> sentinelWarnings = new LinkedHashSet<>();
        // The parts of streams to be read whole that were read only in part, and can be read deeper.
        private final List<SurveyDepth.Part> partial = new ArrayList<>();
        // The records read deeper in the call, by stream.
        private final Map<Long, Long> readDeeper = new LinkedHashMap<>();
        // The first parts' heads read already (to choose the kind fields), by stream.
        private final Map<Long, RawHead> peeked = new LinkedHashMap<>();
        // What each stream is read for (a build's scope), or null.
        private StreamScopes scopes;

        private Reading(final SurveyFormats formats) {
            this.formats = formats;
        }

        // The survey's format: else, where no part's records were counted (all outside a build's scope), the first
        // part's, as before.
        private String format() {
            return formats.format() != null || firstChunk == null
                    ? formats.format()
                    : firstChunk.format();
        }

        private void stop() {
            stopped = true;
        }

        private boolean stopped() {
            return stopped;
        }

        private RecordSplitter.Chunk firstChunk() {
            return firstChunk;
        }

        // The streams read: every stream with a records entry.
        private List<Long> streamsRead() {
            return perStream.stream()
                    .filter(stream -> stream.containsKey("records"))
                    .map(stream -> ((Number) stream.get("stream")).longValue())
                    .toList();
        }
    }

    // What a part's windows gave: how many were read, their records, the shapes new among them, and where their
    // records are (each [first, count]), and whether the call's time cut them short.
    /// What a source type field the user names is checked against: the streams to be read, as far as they are read.
    ///
    /// @param streams    The streams to be read.
    /// @param maxParts   The most parts read of a stream.
    /// @param attributes Their parts' meta attributes, read once each.
    private record Asked(List<Long> streams, int maxParts, PartAttributes attributes) {

    }

    // A part of a stream.
    private record PartAt(long stream, int part) {

    }

    /// The parts read for their headers, and the headers offered.
    ///
    /// @param parts   Each part's meta and its records' format; none where no header could be format-backed.
    /// @param offered The format-backed headers.
    private record HeaderRead(List<SourceTypeHeaders.Part> parts, List<SourceTypeHeaders.Header> offered) {

        // The headers the table shows, by field: those offered, and the agent's own where it isn't one of them.
        private Map<String, SourceTypeHeaders.Header> shown(final String givenHeader) {
            final Map<String, SourceTypeHeaders.Header> out = new LinkedHashMap<>();
            offered.forEach(header -> out.put(header.field(), header));
            if (givenHeader != null && !out.containsKey(givenHeader)) {
                SourceTypeHeaders.described(parts, SourceTypeMeta.attribute(givenHeader))
                        .ifPresent(header -> out.put(header.field(), header));
            }
            return out;
        }
    }

    // What a source type census call works from: the feed, the build's sample and its streams now, the source type
    // decision, the parts' meta attributes, the survey state, the heads read already, where the survey is kept, how
    // far each stream is read, the kinds within the source types (null where the user chose a kind field), and the
    // first form's candidate heads (read already where the field was just confirmed).
    private record Census(String feed,
                          SurveySamples.Kept sample,
                          List<Meta> streams,
                          SourceDecision sources,
                          PartAttributes attributes,
                          Map<String, Object> state,
                          Map<Long, RawHead> peeked,
                          SurveyRecords records,
                          Limits limits,
                          Map<String, Object> kinds,
                          Heads heads) {

    }

    // Where a chunk's records are: their stream, part, and each one's index in the part by its index in the chunk.
    private record At(long stream, int part, LongUnaryOperator record) {

    }

    // One stream's census counts as they are made: each value's records, envelopes, and first locations.
    private record Counts(Map<String, Long> values,
                          Map<String, Map<String, Long>> envelopes,
                          Map<String, List<List<Long>>> located) {

    }

    // How a read stream is merged: into the survey's shapes, or into the source type census.
    @FunctionalInterface
    private interface StreamMerge {

        void merge(Reading reading, Meta meta, StreamFetch fetch);
    }

    private record WindowsRead(int windows, int records, int newShapes, List<List<Long>> ranges, boolean timedOut) {

    }

    // The streams of a read, each fetched (fetchStream) in its turn: on the caller's thread until a part with records
    // tells the line format the rest are split by (RecordSplitter.splitFor), then by the call's workers, up to as
    // many streams ahead as there are workers, each as the user (a child task of the call's Stroom task where it
    // runs as one), within the call's time and stop. What each stream gives doesn't depend on when or where it was
    // fetched, so the survey is the same as one read stream by stream: a worker reads with the separator sentinels
    // in force when it was given the stream, and its stream is read again here when an earlier stream chose one
    // since (StroomInput.Sentinels).
    private final class StreamFetches implements AutoCloseable {

        private final List<Meta> streams;
        private final Map<Long, RawHead> peeked;
        private final Limits limits;
        private final StreamScopes scopes;
        private final int workers;
        private final Map<Integer, Ahead> ahead = new HashMap<>();
        private final UserRef user;
        private final StroomInput.Sentinels sentinels;
        private final TaskContext task;
        // What the rest are split by, learnt from the first stream with records (on this thread, before any worker
        // starts), and what the survey's records are counted by.
        private final SurveyFormats formats;
        private final Shapes.RecordObserver observer;
        private ExecutorService pool;
        private int next;
        private int submitted;

        private StreamFetches(final List<Meta> streams,
                              final Map<Long, RawHead> peeked,
                              final Limits limits,
                              final StreamScopes scopes,
                              final SurveyFormats formats,
                              final SourceTypeProfiles profiles,
                              final boolean readAhead) {
            this.streams = streams;
            this.peeked = peeked;
            this.limits = limits;
            this.scopes = scopes;
            this.formats = formats;
            this.observer = profiles == null
                    ? null
                    : profiles.observer();
            this.workers = readAhead
                    ? NullSafe.getOrElse(aiConfigProvider.get(), AiConfig::getSampling,
                            AiSamplingConfig::getSurveyWorkers, AiSamplingConfig.DEFAULT_SURVEY_WORKERS)
                    : 1;
            this.user = securityContext == null
                    ? null
                    : securityContext.getUserRef();
            this.sentinels = StroomInput.inForce();
            // The call's Stroom task, where it runs as one (a chat run's): its workers are its child tasks.
            final TaskContext current = taskContextFactory == null
                    ? null
                    : taskContextFactory.current();
            this.task = current != null && current.getTaskId() != null
                    ? current
                    : null;
        }

        // The next stream, fetched.
        private StreamFetch next() {
            final int index = next++;
            if (!formats.told() || workers <= 1) {
                final StreamFetch fetch = fetch(index, formats.known());
                learn(fetch);
                submitted = Math.max(submitted, next);
                return fetch;
            }
            while (submitted < streams.size() && submitted <= index + workers) {
                final int at = submitted++;
                final RecordSplitter.Detected format = formats.known();
                final Optional<Duration> left = ToolDeadline.remaining();
                final StroomInput.Sentinels own = sentinels == null
                        ? null
                        : sentinels.snapshot();
                final Map<Integer, Integer> given = own == null
                        ? null
                        : own.held();
                final Supplier<StreamFetch> work = () -> StroomInput.within(own, () -> left.isPresent()
                        ? ToolDeadline.run(left.get(), () -> fetch(at, format))
                        : fetch(at, format));
                final String taskName = "Survey stream " + streams.get(at).getId();
                ahead.put(at, new Ahead(pool().submit(ToolDeadline.carried(() -> task != null
                        ? taskContextFactory.childContextResult(task, taskName, taskContext -> work.get()).get()
                        : asUser(work))), own, given));
            }
            final Ahead fetched = ahead.remove(index);
            final StreamFetch fetch = await(fetched.future());
            if (fetched.sentinels() == null) {
                return fetch;
            }
            if (!sentinels.held().equals(fetched.given())) {
                // A sentinel chosen by an earlier stream since this one was given to its worker: read again here, as
                // it would have been read in turn, so which worker finished first never matters.
                return fetch(index, formats.known());
            }
            sentinels.adopt(fetched.sentinels().chosen());
            return fetch;
        }

        private StreamFetch fetch(final int index, final RecordSplitter.Detected format) {
            final long id = streams.get(index).getId();
            // A stream read again for source types it wasn't read for before is read with no observer.
            final boolean readAgain = scopes.readAgain.containsKey(id);
            return fetchStream(id, peeked.get(id), limits, scopes.scoped(id), format, formats.arrays(),
                    scopes.fieldOnly
                            ? null
                            : scopes.shapes, readAgain
                            ? null
                            : observer);
        }

        // What the rest are split by, once a stream's part has given records.
        private void learn(final StreamFetch fetch) {
            final Optional<RecordSplitter.Chunk> first = fetch.fetched().stream()
                    .map(PartFetch::chunk)
                    .filter(chunk -> chunk != null && !chunk.records().isEmpty())
                    .findFirst();
            formats.learn(first.isPresent(), fetch.detected(), first.map(chunk -> RecordSplitter.JSON_ARRAY.equals(
                    chunk.format())).orElse(false));
        }

        private <T> T asUser(final Supplier<T> work) {
            return user == null
                    ? work.get()
                    : securityContext.asUserResult(user, work);
        }

        private ExecutorService pool() {
            if (pool == null) {
                final AtomicInteger named = new AtomicInteger();
                pool = Executors.newFixedThreadPool(workers, runnable -> {
                    final Thread thread = new Thread(runnable, "Stroom AI survey reader " + named.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
            }
            return pool;
        }

        // A worker's stream, waited for while watching the call's stop: the chat's Stop (its stop flag) or an
        // interrupt (an MCP client's cancel, or the call's task terminated) ends the wait at once, and the workers
        // with it (close).
        private static StreamFetch await(final Future<StreamFetch> future) {
            while (true) {
                try {
                    return future.get(STOP_POLL.toMillis(), TimeUnit.MILLISECONDS);
                } catch (final TimeoutException e) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw new ToolTimeoutException();
                    }
                    ToolDeadline.checkStop();
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ToolTimeoutException();
                } catch (final ExecutionException e) {
                    if (e.getCause() instanceof final RuntimeException runtime) {
                        throw runtime;
                    }
                    throw new IllegalStateException("Reading a stream failed: " + e.getCause(), e.getCause());
                }
            }
        }

        // The workers stopped, and waited for a while so none is left reading once the call ends.
        @Override
        public void close() {
            if (pool == null) {
                return;
            }
            pool.shutdownNow();
            final boolean interrupted = Thread.interrupted();
            try {
                if (!pool.awaitTermination(WORKERS_END.toMillis(), TimeUnit.MILLISECONDS)) {
                    LOGGER.warn("Survey readers still running {} after the call ended", WORKERS_END);
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    // A stream given to a worker: its fetch, the separator sentinels it was read with (its own, holding any it chose;
    // null for none in force), and those in force when it was given.
    private record Ahead(Future<StreamFetch> future, StroomInput.Sentinels sentinels, Map<Integer, Integer> given) {

    }

    // A part's head read as its whole events: the head, where it ends in the part in bytes and how many records it
    // read through (-1 when not told), the lines left out (a sample read a line at a time), and what is said of
    // what was left out.
    private record Sampled(RawHead head,
                           long bytesThrough,
                           long recordsThrough,
                           List<Long> leftOut,
                           List<String> notes) {

    }

    // A part's head as read (fetchStream), before it is split: the part, its head, how it was sampled, where it ends
    // (bytes), the records it read through, and the most records to split from it.
    private record ReadPart(int part, RawHead head, Sampled sampled, long headBytes, long headRecords, int most) {

    }

    // A stream's parts as fetched (fetchStream): how many it has, those chosen, each fetched in order, whether the
    // call's time ran out before the rest, and the line format the first part with records was split by.
    private record StreamFetch(int parts,
                               List<Integer> chosen,
                               List<PartFetch> fetched,
                               boolean timedOut,
                               RecordSplitter.Detected detected) {

    }

    // One part as fetched: whether its head was cut, where it ends (bytes) and the records it read through, the
    // lines left out of it and what is said of them, its records (null when they couldn't be split, said in
    // splitError), why Stroom couldn't read it (null when it could), and the sentinel warnings its values give.
    private record PartFetch(int part,
                             boolean truncated,
                             long headBytes,
                             long headRecords,
                             List<Long> leftOut,
                             List<String> notes,
                             RecordSplitter.Chunk chunk,
                             String splitError,
                             String unreadable,
                             List<String> sentinels,
                             Map<Integer, Shapes.Prepared> prepared,
                             String container) {

        // Read again (as the decided line format): what was read of its records before stands no longer.
        private PartFetch withChunk(final RecordSplitter.Chunk read) {
            return read == chunk
                    ? this
                    : new PartFetch(part, truncated, headBytes, headRecords, leftOut, notes, read, splitError,
                            unreadable, sentinels, Map.of(), chunk != null && read != null
                                                             && Objects.equals(chunk.format(), read.format())
                            ? container
                            : null);
        }

        private static PartFetch unreadable(final int part, final String why) {
            return new PartFetch(part, false, 0, 0, List.of(), List.of(), null, null, why, List.of(), Map.of(),
                    null);
        }
    }
}
