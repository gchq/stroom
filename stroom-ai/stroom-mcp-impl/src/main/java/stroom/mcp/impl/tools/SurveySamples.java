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

import stroom.ai.impl.AiSamplingConfig;
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.data.shared.StreamTypeNames;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.SelectionSummary;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A build's survey sample (decided by the user, 2026-12-03): the streams survey_feed reads for the build, chosen on
/// its first call as a number of streams spread over the feed's life or the streams of a period ending at the
/// feed's newest stream, each with a recommended cap sized to a reading budget (ai.sampling.surveyBudgetMb) at the
/// streams' average size, and never more than a ceiling (ai.sampling.surveyMaxStreams). The catalogue and the
/// build's processing then work from the same sample. Seen in user testing (2026-12-03): a 24-hour window of 1,000
/// streams was surveyed, and the catalogue read the newest 5 of them and processing 10 the agent picked.
///
/// It also keeps how fast this node's surveys have read, for the form's estimate of the time a sample takes.
@Singleton
class SurveySamples {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SurveySamples.class);

    /// The kind of sample that is a number of streams spread over the feed's life.
    static final String STREAMS = "streams";
    /// The kind of sample that is the streams of a period ending at the feed's newest stream.
    static final String PERIOD = "period";
    /// The kind of sample that is every one of the feed's streams, as they are when read: a feed the build made
    /// (its uploaded samples), or one of no more than [#FLOOR] streams (decided by the user, 2026-12-04: every build
    /// has a pinned sample).
    static final String ALL = "all";
    /// A sample of every one of the feed's streams, in words.
    static final String ALL_SAID = "all the feed's streams";
    /// A sample pinned for the build itself, not chosen by the user nor named by the call.
    static final String PINNED = "pinned by the build: every one of the feed's streams";
    /// How many streams a kept sample was asked for, before any cut to the ceiling.
    static final String ASKED = "asked";
    /// The stream type a kept sample is of.
    static final String STREAM_TYPE = "stream_type";
    /// The user's stopping the sample early (`at`, `read`, `of`): survey_feed accept_as_is. It opens the build's
    /// processing gate, and nothing read since undoes it (decided by the user, 2026-12-04).
    static final String STOPPED_EARLY = "stopped_early";
    /// A kept sample's kind: [#STREAMS] or [#PERIOD].
    static final String KIND = "kind";
    /// How a kept sample was chosen: [#CHOSEN] or [#NAMED].
    static final String HOW = "how";
    /// A kept sample's streams to read.
    static final String COUNT = "streams";
    /// The streams of a kept sample's scope (the feed, or the period).
    static final String IN_SCOPE = "streams_in_scope";
    /// The streams recommended for a kept sample's scope.
    static final String RECOMMENDED = "recommended";
    /// A kept sample in words.
    static final String SAID = "said";
    /// Why a kept sample reads fewer streams than were asked for, or absent.
    static final String CUT = "cut";
    /// About how much text a kept sample is, and how long it may take.
    static final String COST = "cost";
    /// The streams picked for a sample of a number of them.
    static final String IDS = "stream_ids";
    /// A period's hours, where it was given as the latest hours.
    static final String HOURS = "hours";
    /// A period's ends ([SurveyWindow#ends()]): the only stored copy of them (review #19, 2026-12-04); the survey
    /// doc shows a copy derived from it.
    static final String ENDS = "ends";
    /// A period as it was named ([SurveyWindow#key()]), to tell whether a later call names the same one.
    static final String WINDOW_KEY = "window_key";
    /// A sample the user chose in the survey's form.
    static final String CHOSEN = "chosen by the user in a form";
    /// A sample the call named (the user's words: max_streams, or a window of time).
    static final String NAMED = "named in the call";
    /// The fewest streams a sample is recommended to read, whatever the budget: a feed of no more has no sample
    /// chosen (its every stream is read).
    static final int FLOOR = 20;
    /// The share of a sample's reading budget the first source type form's candidates are read from, in percent.
    static final int CANDIDATE_SHARE_PERCENT = 5;
    /// The fewest streams the first source type form's candidates are read from, where a sample holds them.
    static final int CANDIDATE_FLOOR = 3;
    /// The hours of the period offered unless the user says otherwise.
    static final int DEFAULT_HOURS = 24;
    /// The streams of a scope listed in a page, to spread a sample over in memory.
    static final int MOST_LISTED = 10_000;
    /// The most streams of a scope listed, page by page, to spread a sample over.
    static final int MOST_PAGED = 1_000_000;
    /// The most streams whose Raw Size is averaged for a scope's average size.
    static final int SIZED = 100;
    /// The streams measured for their size where none has a Raw Size.
    static final int MEASURED = 3;
    /// The bytes in a megabyte of text, as the budget counts them.
    static final long BYTES_A_MB = 1_000_000L;
    /// The form's answer for a number of streams spread over the feed's life: its numbers are in the form's message,
    /// so the form is the same one however many streams arrive while it waits.
    static final String STREAMS_OPTION = "Streams spread over the feed's life (recommended)";
    /// The form's answer for the latest hours.
    static final String PERIOD_OPTION = "The latest " + DEFAULT_HOURS + " hours";
    // The answer that is one's own number, and how it reads.
    static final String OTHER = "Another number of streams or hours";
    private static final Pattern OWN = Pattern.compile("(\\d[\\d,]*)\\s*(streams?|hours?|hrs?|h|days?|d)\\b",
            Pattern.CASE_INSENSITIVE);
    // The parts of a stream measured for its size, where it has no Raw Size.
    private static final int MEASURED_PARTS = 20;
    // The most stream ids of a sample found in one search.
    private static final int IDS_A_FIND = 500;

    private final Provider<MetaService> metaServiceProvider;
    private final StreamReader streamReader;
    // What this node's surveys have read, and how long it took, for the time a sample is estimated to take.
    private final AtomicLong pacedBytes = new AtomicLong();
    private final AtomicLong pacedMs = new AtomicLong();

    /// @param metaServiceProvider Counts a scope's streams, as the user.
    /// @param streamReader        Finds streams and measures their size, as the user.
    @Inject
    SurveySamples(final Provider<MetaService> metaServiceProvider, final StreamReader streamReader) {
        this.metaServiceProvider = metaServiceProvider;
        this.streamReader = streamReader;
    }

    /// How many streams a scope holds and their average size.
    ///
    /// @param live The scope's streams there to read (a feed's of a type, maybe in a period).
    /// @return Its count and average size; a count of -1 when the streams can't be counted.
    Scope measure(final ExpressionOperator live) {
        final long streams = count(live);
        if (streams == 0) {
            return new Scope(0, null, false);
        }
        final List<MetaRow> rows = NullSafe.list(NullSafe.get(streamReader.find(live, SIZED, true),
                ResultPage::getValues));
        final double parts = averageParts(rows);
        long bytes = 0;
        int sized = 0;
        for (final MetaRow row : rows) {
            final String size = NullSafe.string(NullSafe.map(row.getAttributes()).get(MetaFields.RAW_SIZE.getFldName()))
                    .strip();
            if (!size.isEmpty() && size.chars().allMatch(Character::isDigit)) {
                bytes += Long.parseLong(size);
                sized++;
            }
        }
        if (sized > 0) {
            return new Scope(streams, bytes / sized, false, parts);
        }
        // No Raw Size kept (streams not received through a proxy that sets it): the first few measured.
        long measured = 0;
        int counted = 0;
        for (final MetaRow row : rows.subList(0, Math.min(MEASURED, rows.size()))) {
            try {
                final long id = row.getMeta().getId();
                final int partsOf = Math.min(MEASURED_PARTS, Math.max(1, streamReader.partCount(id)));
                for (int part = 0; part < partsOf; part++) {
                    measured += streamReader.partSize(id, part);
                }
                counted++;
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("A stream's size wasn't measured: {}", e.getMessage()));
            }
        }
        return new Scope(streams, counted == 0
                ? null
                : measured / counted, true, parts);
    }

    // The average number of parts of the first few streams (1 where it can't be told): a survey reads each part to
    // its own limit, so a stream of several costs more than one (review #14, 2026-12-04).
    private double averageParts(final List<MetaRow> rows) {
        long parts = 0;
        int counted = 0;
        for (final MetaRow row : rows.subList(0, Math.min(MEASURED, rows.size()))) {
            try {
                parts += Math.max(1, streamReader.partCount(row.getMeta().getId()));
                counted++;
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("A stream's parts weren't counted: {}", e.getMessage()));
            }
        }
        return counted == 0
                ? 1
                : (double) parts / counted;
    }

    /// @param live Streams there to read.
    /// @return How many there are; -1 when they can't be counted.
    long count(final ExpressionOperator live) {
        try {
            final SelectionSummary summary = metaServiceProvider.get().getSelectionSummary(
                    new FindMetaCriteria(live));
            return summary == null
                    ? 0
                    : summary.getItemCount();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Streams not counted: {}", e.getMessage()));
            return -1;
        }
    }

    /// Up to `most` of a scope's streams, spread evenly over its time: every one when it holds no more. Its streams
    /// are listed once, a page of [#MOST_LISTED] at a time, and spread in memory (review #17, 2026-12-04: a scope of
    /// more was searched again for each of `most` slices of its time, a meta query a slice).
    ///
    /// @param finder   Finds streams, as the user (survey_feed's, which stops when the call's time is up).
    /// @param live     The scope's streams there to read.
    /// @param most     The most to pick.
    /// @param progress Where how it is getting on is said.
    /// @return The streams picked, oldest first.
    static List<Meta> pick(final FeedSampling.StreamFinder finder,
                           final ExpressionOperator live,
                           final int most,
                           final Consumer<String> progress) {
        return spread(listed(finder, live, progress), most);
    }

    // A scope's streams there to read, oldest first: listed a page at a time, each page from the newest time the last
    // reached (the streams of that time again, those listed already passed over), until a page comes back short,
    // adds none, or [#MOST_PAGED] are listed.
    private static List<Meta> listed(final FeedSampling.StreamFinder finder,
                                     final ExpressionOperator live,
                                     final Consumer<String> progress) {
        final Map<Long, Meta> all = new LinkedHashMap<>();
        ExpressionOperator page = live;
        while (true) {
            final List<Meta> rows = finder.find(page, MOST_LISTED, false);
            int added = 0;
            long reached = Long.MIN_VALUE;
            for (final Meta meta : rows) {
                if (all.putIfAbsent(meta.getId(), meta) == null) {
                    added++;
                }
                reached = Math.max(reached, meta.getCreateMs());
            }
            if (rows.size() < MOST_LISTED || added == 0 || all.size() >= MOST_PAGED) {
                break;
            }
            progress.accept("Listing the sample's streams: " + all.size() + " so far");
            page = ExpressionOperator.builder().op(Op.AND)
                    .addOperator(live)
                    .addDateTerm(MetaFields.CREATE_TIME, Condition.GREATER_THAN_OR_EQUAL_TO,
                            FeedSampling.iso(reached))
                    .build();
        }
        return all.values().stream().filter(FeedSampling::isAvailable).toList();
    }

    /// Up to `most` streams spread evenly over their time: the first in each of `most` equal slices of it (the newest
    /// in the last), then, where slices held none (quiet hours), the rest spread evenly through those left.
    ///
    /// @param streams The streams.
    /// @param most    The most to keep.
    /// @return Those kept, oldest first; all of them when there are no more than `most`.
    static List<Meta> spread(final List<Meta> streams, final int most) {
        final List<Meta> byTime = streams.stream().sorted(Comparator.comparingLong(Meta::getCreateMs)
                .thenComparingLong(Meta::getId)).toList();
        if (byTime.size() <= most || most <= 0) {
            return most <= 0
                    ? List.of()
                    : byTime;
        }
        final long start = byTime.getFirst().getCreateMs();
        final long span = Math.max(1, byTime.getLast().getCreateMs() - start + 1);
        final Set<Integer> kept = new LinkedHashSet<>();
        int lastSlice = -1;
        int lastSliceFirst = -1;
        for (int i = 0; i < byTime.size(); i++) {
            final int slice = (int) Math.min(most - 1, (byTime.get(i).getCreateMs() - start) * most / span);
            if (slice != lastSlice) {
                kept.add(i);
                lastSlice = slice;
                lastSliceFirst = i;
            }
        }
        // The newest stream in place of the first of its slice: the sample spans the whole of the time.
        kept.remove(lastSliceFirst);
        kept.add(byTime.size() - 1);
        if (kept.size() < most) {
            final List<Integer> left = new ArrayList<>();
            for (int i = 0; i < byTime.size(); i++) {
                if (!kept.contains(i)) {
                    left.add(i);
                }
            }
            final int wanted = most - kept.size();
            for (int j = 0; j < wanted; j++) {
                kept.add(left.get((int) ((long) j * left.size() / wanted)));
            }
        }
        return kept.stream().sorted().map(byTime::get).toList();
    }

    /// How many of a build's sample's streams the first source type form's candidates are read from (decided by the
    /// user, 2026-12-04, in place of a fixed 5): as many as [#CANDIDATE_SHARE_PERCENT] of the sample's reading
    /// budget holds at what each head costs, at least [#CANDIDATE_FLOOR], no more than the sample holds.
    ///
    /// @param headBytes About what one stream's head costs to read, in bytes.
    /// @param budgetMb  The sample's reading budget, in megabytes of text.
    /// @param streams   The sample's streams.
    /// @return How many streams.
    static int candidateStreams(final long headBytes, final int budgetMb, final int streams) {
        final long share = budgetMb * BYTES_A_MB * CANDIDATE_SHARE_PERCENT / 100;
        final long bySize = Math.max(CANDIDATE_FLOOR, share / Math.max(1, headBytes));
        return (int) Math.max(0, Math.min(bySize, streams));
    }

    /// The streams a sample is recommended to read: as many as the reading budget holds at their cost (their
    /// average size, up to the most read of a stream of one part), at least [#FLOOR], no more than the scope holds or
    /// the ceiling.
    ///
    /// @param inScope           The streams in the scope (the period, or the feed).
    /// @param averageBytes      Their average size, or null when not known (each then costs the most read).
    /// @param maxCharsPerStream The most characters read of a part.
    /// @param budgetMb          The reading budget, in megabytes of text.
    /// @param ceiling           The most streams a sample reads.
    /// @return The cap.
    static int cap(final long inScope,
                   final Long averageBytes,
                   final int maxCharsPerStream,
                   final int budgetMb,
                   final int ceiling) {
        return cap(new Scope(inScope, averageBytes, false), maxCharsPerStream, budgetMb, ceiling);
    }

    /// The streams a sample of a scope is recommended to read: as many as the reading budget holds at what the
    /// survey reads of each ([#perStream]), at least [#FLOOR], no more than the scope holds or the ceiling.
    ///
    /// @param scope           The scope's streams.
    /// @param maxCharsPerPart The most characters read of a part.
    /// @param budgetMb        The reading budget, in megabytes of text.
    /// @param ceiling         The most streams a sample reads.
    /// @return The cap.
    static int cap(final Scope scope, final int maxCharsPerPart, final int budgetMb, final int ceiling) {
        final long byBudget = Math.max(FLOOR, budgetMb * BYTES_A_MB / perStream(scope, maxCharsPerPart));
        return (int) Math.max(0, Math.min(Math.min(byBudget, ceiling), scope.streams()));
    }

    /// What the survey reads of each of a scope's streams (review #14, 2026-12-04): each part it reads (up to the
    /// most a stream has read, [SurveyFeedTool#MAX_PARTS]) up to the most read of a part, no more than the streams'
    /// average size.
    ///
    /// @param scope           The scope's streams.
    /// @param maxCharsPerPart The most characters read of a part.
    /// @return About how many bytes a stream costs to read; at least 1.
    static long perStream(final Scope scope, final int maxCharsPerPart) {
        final long parts = Math.max(1, Math.min(SurveyFeedTool.MAX_PARTS, Math.round(scope.parts())));
        final long most = parts * Math.max(1, maxCharsPerPart);
        return Math.max(1, scope.averageBytes() == null
                ? most
                : Math.min(scope.averageBytes(), most));
    }

    /// Adds what a survey call read, and how long it took, to this node's pace.
    ///
    /// @param bytes The bytes read.
    /// @param ms    The time it took, in milliseconds.
    void paced(final long bytes, final long ms) {
        if (bytes > 0 && ms >= 0) {
            pacedBytes.addAndGet(bytes);
            pacedMs.addAndGet(ms);
        }
    }

    /// @return How many milliseconds a megabyte has taken this node's surveys to read; empty before one read.
    OptionalDouble msPerMb() {
        final long bytes = pacedBytes.get();
        return bytes <= 0
                ? OptionalDouble.empty()
                : OptionalDouble.of((double) pacedMs.get() * BYTES_A_MB / bytes);
    }

    /// The user's own answer to the sample form: a number of streams, of hours (or days), or both (a period with
    /// a count, e.g. `100 streams over the last 24 hours`).
    ///
    /// @param said What they typed, e.g. `800 streams`, `48 hours`, `2 days`, `100 streams over 24 hours`.
    /// @return The sample it names; empty when it names neither.
    static Optional<Choice> parse(final String said) {
        final Matcher matcher = OWN.matcher(NullSafe.string(said));
        Integer streams = null;
        Integer hours = null;
        while (matcher.find()) {
            final long number;
            try {
                number = Long.parseLong(matcher.group(1).replace(",", ""));
            } catch (final NumberFormatException e) {
                continue;
            }
            if (number <= 0) {
                continue;
            }
            final String unit = matcher.group(2).toLowerCase(Locale.ROOT);
            if (unit.startsWith("s")) {
                if (streams == null) {
                    streams = (int) Math.min(Integer.MAX_VALUE, number);
                }
            } else if (hours == null) {
                final long inHours = unit.startsWith("d")
                        ? number * 24
                        : number;
                hours = (int) Math.min(SurveyWindow.MOST_HOURS, inHours);
            }
        }
        if (hours != null) {
            return Optional.of(new Choice(PERIOD, streams, hours));
        }
        return streams == null
                ? Optional.empty()
                : Optional.of(new Choice(STREAMS, streams, null));
    }

    /// The streams of a kept sample as they are now: deleted ones left out, those still being written in. A sample
    /// of every stream of the feed ([#ALL]) is its streams now; another, the streams picked when it was chosen.
    ///
    /// @param finder Finds streams, as the user.
    /// @param feed   The feed.
    /// @param kept   The sample.
    /// @return Its streams, oldest first.
    static List<Meta> streamsOf(final FeedSampling.StreamFinder finder, final String feed, final Kept kept) {
        final ExpressionOperator feedTerms = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, kept.streamType())
                .addOperator(FeedSampling.notDeleted())
                .build();
        final List<Meta> found = new ArrayList<>();
        if (ALL.equals(kept.kind()) && kept.ids().isEmpty()) {
            found.addAll(finder.find(feedTerms, MOST_LISTED, false));
        } else {
            for (int i = 0; i < kept.ids().size(); i += IDS_A_FIND) {
                final List<Long> some = kept.ids().subList(i, Math.min(kept.ids().size(), i + IDS_A_FIND));
                final ExpressionOperator.Builder ids = ExpressionOperator.builder().op(Op.OR);
                some.forEach(id -> ids.addIdTerm(MetaFields.ID, Condition.EQUALS, id));
                found.addAll(finder.find(ExpressionOperator.builder().op(Op.AND)
                        .addOperator(feedTerms)
                        .addOperator(ids.build())
                        .build(), some.size(), false));
            }
        }
        return found.stream().sorted(Comparator.comparingLong(Meta::getCreateMs).thenComparingLong(Meta::getId))
                .toList();
    }

    /// Asks the user which sample the build's survey of a feed reads (decided by the user, 2026-12-03): a number
    /// of streams spread over the feed's life (the default), or the latest hours, each with its recommended cap,
    /// its size and an estimate of its time; or their own number of streams or hours.
    ///
    /// @param call     The call asking.
    /// @param context  The call's context.
    /// @param consent  Asks the user.
    /// @param feed     The feed.
    /// @param whole    The feed's streams.
    /// @param period   The streams of the latest [#DEFAULT_HOURS] hours.
    /// @param sampling The sampling settings.
    /// @return What they chose.
    /// @throws ToolRefusal when no form can be shown (the agent asks the user, and calls with max_streams or
    ///                     latest_hours), or the user's own answer names no number of streams or hours.
    Choice ask(final ToolCall call,
               final ToolCallContext context,
               final Consent consent,
               final String feed,
               final Scope whole,
               final Scope period,
               final AiSamplingConfig sampling) {
        final int streamsCap = cap(whole, sampling);
        final int periodCap = cap(period, sampling);
        final String intro = intro(feed, whole, period, streamsCap, periodCap, sampling);
        // Each option's streams, size and time shown in Stroom AI's chat above the form, its message short (decided
        // by the user 2026-12-17: form wording short, supporting detail in the chat before the form).
        final String asked = ShownAgain.message(call, context, consent, detail(whole, period, streamsCap, periodCap,
                sampling), "a short form asks the user which streams the survey reads.", shortIntro(feed));
        final Optional<Map<String, String>> answers = consent.chooseOrTypeEach(call,
                context.formTitled("Survey streams"),
                SurveyFeedTool.NAME, asked, Map.of("sample", new Consent.OpenQuestion("Which streams to survey?",
                        List.of(STREAMS_OPTION, PERIOD_OPTION), OTHER, "Your own: e.g. '800 streams', '48 hours' or "
                                                                       + "'100 streams over 24 hours'")
                        .withPlaceholder(FormPlaceholders.of("100 streams over 24 hours", "streams, hours, or "
                                                                                           + "both"))));
        if (answers.isEmpty()) {
            throw new ToolRefusal("Nothing was read yet: the user chooses the build's sample first. Ask them in the "
                                  + "chat, as this says, then call " + SurveyFeedTool.NAME + " again with "
                                  + SurveyFeedTool.MAX_STREAMS_ARG + "=<streams> or "
                                  + SurveyWindow.LATEST_HOURS_ARG + "=<hours> (or their own number of either, or "
                                  + "both: a period read as that many streams spread over it). "
                                  + intro);
        }
        final String answer = answers.get().get("sample");
        if (STREAMS_OPTION.equals(answer)) {
            return new Choice(STREAMS, streamsCap, null);
        }
        if (PERIOD_OPTION.equals(answer)) {
            return new Choice(PERIOD, periodCap, DEFAULT_HOURS);
        }
        return parse(answer).orElseThrow(() -> new ToolRefusal("The user's answer to the sample form ('" + answer
                                                               + "') names no number of streams or hours: ask them "
                                                               + "which, then call " + SurveyFeedTool.NAME
                                                               + " again with " + SurveyFeedTool.MAX_STREAMS_ARG
                                                               + "=<streams>, " + SurveyWindow.LATEST_HOURS_ARG
                                                               + "=<hours>, or both."));
    }

    /// @param scope    A scope's streams.
    /// @param sampling The sampling settings.
    /// @return The streams a sample of it is recommended to read ([#cap(Scope, int, int, int)]).
    static int cap(final Scope scope, final AiSamplingConfig sampling) {
        return cap(scope, sampling.getMaxCharsPerStream(), sampling.getSurveyBudgetMb(),
                sampling.getSurveyMaxStreams());
    }

    /// @param streams  The streams read.
    /// @param scope    The scope they are read from.
    /// @param sampling The sampling settings.
    /// @return About how much text they are and how long they may take, e.g. `about 45 MB, an estimated 3 min`.
    String cost(final int streams, final Scope scope, final AiSamplingConfig sampling) {
        final long bytes = perStream(scope, sampling.getMaxCharsPerStream()) * streams;
        final OptionalDouble pace = msPerMb();
        return (scope.averageBytes() == null
                ? "up to "
                : "about ") + megabytes(bytes) + (pace.isPresent()
                ? ", an estimated " + minutes(pace.getAsDouble() * bytes / BYTES_A_MB)
                : "");
    }

    // The form's message: each option's streams, size and estimated time, and how the recommendation is made.
    /// @param feed The feed.
    /// @return The survey streams form's short message, each option's detail shown before it.
    static String shortIntro(final String feed) {
        return "Which streams of feed '" + feed + "' should the build's survey read? Each option's size and time are "
               + "shown above.";
    }

    // Each option's streams, size and time, and the recommendation, as Markdown shown before the form.
    private String detail(final Scope whole,
                          final Scope period,
                          final int streamsCap,
                          final int periodCap,
                          final AiSamplingConfig sampling) {
        return String.format(Locale.ROOT, "| Option | Streams | Size and time |\n|---|---|---|\n"
                                          + "| %s | %,d of its %,d%s | %s |\n"
                                          + "| %s | %s | %s |\n\n"
                                          + "Recommended: as many streams as %,d MB of text holds (each part read up "
                                          + "to %s), at least %d. You may choose more, up to %,d streams; a period "
                                          + "holding more has that many read, spread over it. The catalogue and "
                                          + "processing then work from the same sample. %s",
                STREAMS_OPTION, streamsCap, whole.streams(), average(whole), cost(streamsCap, whole, sampling),
                PERIOD_OPTION, periodCap < period.streams()
                        ? String.format(Locale.ROOT, "%,d of its %,d, spread over them", periodCap,
                        period.streams())
                        : String.format(Locale.ROOT, "its %,d", period.streams()),
                cost(periodCap, period, sampling), sampling.getSurveyBudgetMb(),
                megabytes(sampling.getMaxCharsPerStream()), FLOOR, sampling.getSurveyMaxStreams(),
                msPerMb().isPresent()
                        ? "Times are estimates, from how fast this node's surveys have read."
                        : "No time is estimated yet: this node hasn't surveyed a feed since it started.");
    }

    private String intro(final String feed,
                         final Scope whole,
                         final Scope period,
                         final int streamsCap,
                         final int periodCap,
                         final AiSamplingConfig sampling) {
        return String.format(Locale.ROOT, "Which streams of feed '%s' should the build's survey read? The catalogue "
                                          + "and processing then work from the same sample.\n"
                                          + "(1) %s: %,d of its %,d streams%s, %s.\n"
                                          + "(2) %s: %s, %s.\n"
                                          + "Recommended: as many streams as %,d MB of text holds (each part read "
                                          + "up to %s), at least %d. You may choose more, up to %,d streams; a "
                                          + "period holding more has that many read, spread over it. %s",
                feed, STREAMS_OPTION, streamsCap, whole.streams(), average(whole), cost(streamsCap, whole, sampling),
                PERIOD_OPTION, periodCap < period.streams()
                        ? String.format(Locale.ROOT, "%,d of its %,d streams, spread over them", periodCap,
                        period.streams())
                        : String.format(Locale.ROOT, "its %,d streams", period.streams()),
                cost(periodCap, period, sampling), sampling.getSurveyBudgetMb(),
                megabytes(sampling.getMaxCharsPerStream()), FLOOR, sampling.getSurveyMaxStreams(),
                msPerMb().isPresent()
                        ? "Times are estimates, from how fast this node's surveys have read."
                        : "No time is estimated yet: this node hasn't surveyed a feed since it started.");
    }

    private static String average(final Scope scope) {
        if (scope.averageBytes() == null) {
            return " (their size isn't known)";
        }
        return " averaging " + megabytes(scope.averageBytes()) + (scope.measured()
                ? " (measured: no Raw Size kept)"
                : "");
    }

    /// @param bytes A size in bytes.
    /// @return It in megabytes (or kilobytes, under one), e.g. `45 MB`, `12 KB`.
    static String megabytes(final long bytes) {
        if (bytes < BYTES_A_MB) {
            return String.format(Locale.ROOT, "%,d KB", Math.max(1, Math.round(bytes / 1_000.0)));
        }
        return String.format(Locale.ROOT, "%,d MB", Math.round((double) bytes / BYTES_A_MB));
    }

    /// @param ms A time, in milliseconds.
    /// @return It in words, in minutes (or under one), e.g. `4 min`.
    static String minutes(final double ms) {
        final long minutes = Math.round(ms / 60_000);
        return minutes < 1
                ? "under a minute"
                : String.format(Locale.ROOT, "%,d min", minutes);
    }


    // --------------------------------------------------------------------------------


    /// A scope's streams.
    ///
    /// @param streams      How many there are (-1 when they can't be counted).
    /// @param averageBytes Their average size in bytes (their Raw Size), or null when not known.
    /// @param measured     True if the average was measured from the first few streams, none having a Raw Size.
    /// @param parts        The average number of parts of the first few streams (1 when not known).
    record Scope(long streams, Long averageBytes, boolean measured, double parts) {

        /// A scope of streams of one part each.
        ///
        /// @param streams      How many there are (-1 when they can't be counted).
        /// @param averageBytes Their average size in bytes, or null when not known.
        /// @param measured     True if the average was measured, none having a Raw Size.
        Scope(final long streams, final Long averageBytes, final boolean measured) {
            this(streams, averageBytes, measured, 1);
        }
    }

    /// A build's sample as its record keeps it ([BuildRecords#surveySample]).
    ///
    /// @param kind    [#STREAMS] or [#PERIOD].
    /// @param streams The streams it reads.
    /// @param said    It in words.
    /// @param ids     The streams picked, for a number of them; none for a period.
    /// @param window  The period, at its ends kept; null for a number of streams.
    /// @param kept    It as kept.
    record Kept(String kind, int streams, String said, List<Long> ids, SurveyWindow window,
                Map<String, Object> kept) {

        /// @param kept A sample as the build's record keeps it.
        /// @return It.
        static Kept of(final Map<String, Object> kept) {
            final String kind = String.valueOf(kept.get(KIND));
            final int streams = kept.get(COUNT) instanceof final Number number
                    ? number.intValue()
                    : 0;
            final String said = NullSafe.string(NullSafe.get(kept.get(SAID), String::valueOf));
            final List<Long> ids = new ArrayList<>();
            if (kept.get(IDS) instanceof final List<?> list) {
                list.forEach(id -> {
                    if (id instanceof final Number number) {
                        ids.add(number.longValue());
                    }
                });
            }
            final SurveyWindow window = PERIOD.equals(kind) && kept.get(ENDS) instanceof final Map<?, ?> ends
                    ? new SurveyWindow(null, false, null, said, kept.get(HOURS) instanceof final Number hours
                    ? hours.intValue()
                    : null).at(asMap(ends))
                    : null;
            return new Kept(kind, streams, said, List.copyOf(ids), window, kept);
        }

        /// @return The stream type its streams are of.
        String streamType() {
            return NullSafe.nonBlankStringElse(NullSafe.get(kept.get(STREAM_TYPE), String::valueOf),
                    StreamTypeNames.RAW_EVENTS);
        }

        /// @return Whether it is a period holding more streams than it reads, those it reads spread over it (decided
        /// by the user, 2026-12-04: such a sample is processed as exactly its streams, not the feed over the period).
        boolean spread() {
            return PERIOD.equals(kind) && !ids.isEmpty() && kept.get(IN_SCOPE) instanceof final Number inScope
                   && inScope.longValue() > streams;
        }

        /// @return Whether the user stopped the sample early (survey_feed accept_as_is).
        boolean stoppedEarly() {
            return kept.get(STOPPED_EARLY) != null;
        }

        /// @param at   When, as an ISO time.
        /// @param read How many of its streams were read as sampled then.
        /// @param of   How many streams it holds.
        /// @return It with the user's stopping it early kept.
        Map<String, Object> stoppedEarly(final String at, final int read, final int of) {
            final Map<String, Object> out = new LinkedHashMap<>(kept);
            out.remove("at");
            final Map<String, Object> stopped = new LinkedHashMap<>();
            stopped.put("at", at);
            stopped.put("read", read);
            stopped.put("of", of);
            out.put(STOPPED_EARLY, stopped);
            return out;
        }

        /// Whether a call names this sample again: the same kind, the same number of streams asked for (where it
        /// names one), and for a period the same one.
        ///
        /// @param choice The sample the call names.
        /// @return True if it is this one.
        boolean sameAs(final Choice choice) {
            if (!kind.equals(choice.kind())) {
                return false;
            }
            final int asked = kept.get(ASKED) instanceof final Number number
                    ? number.intValue()
                    : streams;
            if (choice.streams() != null && choice.streams() != asked) {
                return false;
            }
            if (STREAMS.equals(kind)) {
                return choice.streams() != null;
            }
            final String key = choice.window() != null
                    ? choice.window().key()
                    : SurveyWindow.LATEST_HOURS_ARG + "=" + choice.hours();
            final String keptKey = kept.get(WINDOW_KEY) != null
                    ? String.valueOf(kept.get(WINDOW_KEY))
                    : SurveyWindow.LATEST_HOURS_ARG + "=" + kept.get(HOURS);
            return key.equals(keptKey);
        }

        /// @return It as a survey's reply says it: what was chosen and how, the streams of its scope, the cap
        /// recommended, those read and what they cost, without the stream ids.
        Map<String, Object> reply() {
            final Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("chosen", said);
            reply.put(HOW, kept.get(HOW));
            if (ALL.equals(kind)) {
                if (kept.get(STOPPED_EARLY) != null) {
                    reply.put(STOPPED_EARLY, kept.get(STOPPED_EARLY));
                }
                return reply;
            }
            final long inScope = kept.get(IN_SCOPE) instanceof final Number number
                    ? number.longValue()
                    : -1;
            reply.put(IN_SCOPE, inScope);
            reply.put(RECOMMENDED, kept.get(RECOMMENDED));
            reply.put("reading", streams);
            if (kept.get(COST) != null) {
                reply.put(COST, kept.get(COST));
            }
            if (PERIOD.equals(kind) && window != null) {
                reply.put(SurveyWindow.TIME_FROM_ARG, window.fromMs() == null
                        ? null
                        : FeedSampling.iso(window.fromMs()));
                reply.put(SurveyWindow.TIME_TO_ARG, window.toMs() == null
                        ? null
                        : FeedSampling.iso(window.toMs()));
            }
            if (PERIOD.equals(kind) && inScope > streams) {
                reply.put("note", String.format(Locale.ROOT, "%,d streams in the period; %,d read, spread over "
                                                             + "them", inScope, streams));
            } else if (STREAMS.equals(kind) && inScope > streams) {
                reply.put("note", String.format(Locale.ROOT, "%,d of the feed's %,d streams read, spread over its "
                                                             + "life", streams, inScope));
            }
            if (kept.get(CUT) != null) {
                reply.put(CUT, kept.get(CUT));
            }
            if (kept.get(STOPPED_EARLY) != null) {
                reply.put(STOPPED_EARLY, kept.get(STOPPED_EARLY));
            }
            return reply;
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> asMap(final Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
    }

    /// A sample chosen.
    ///
    /// @param kind    [#STREAMS] or [#PERIOD].
    /// @param streams The streams to read: a number spread over the feed's life, or the most of a period's read
    ///                (null for every one up to the ceiling).
    /// @param hours   The period's hours, or null for a number of streams (or a period given by its ends).
    /// @param window  The period given by its ends (survey_feed `time_from`/`time_to`), or null.
    record Choice(String kind, Integer streams, Integer hours, SurveyWindow window) {

        /// A sample of a number of streams, or of the latest hours.
        ///
        /// @param kind    [#STREAMS] or [#PERIOD].
        /// @param streams The streams to read, or null for a period's recommended cap.
        /// @param hours   The period's hours, or null for a number of streams.
        Choice(final String kind, final Integer streams, final Integer hours) {
            this(kind, streams, hours, null);
        }
    }
}
