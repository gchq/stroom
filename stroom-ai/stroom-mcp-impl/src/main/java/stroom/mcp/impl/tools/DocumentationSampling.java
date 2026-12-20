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

import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Whether the documentation's stepped sample goes on past its limits: where the rounds ([SurveySteps]) stop at the
/// reading budget or the most records before every event type and kind of record has three records, the user is
/// asked once for the build, in a short form: stop here (the default), go on until every one has three, or go on up
/// to a number of records in all. The form says what is short and what going on
/// would take (records, streams, their size and an estimated time).
///
/// The answer is kept in the build's record ([BuildRecords#rememberDocumentationSampling]), so the documentation's
/// later rounds (a call a round of field descriptions) follow it without asking. A changed catalogue or survey
/// doesn't ask again unless what going on would take has grown materially since the answer: by more than half and
/// by at least [#GROWN_RECORDS] records (a stop answered for a few hundred records more isn't one for thousands).
///
/// Where no form can be shown, the result asks ([#QUESTION_KEY]): the agent asks the user in the chat and calls
/// write_documentation again with [#ARG], whose answer is kept the same way. Until then the sample stops at the
/// limits.
@Singleton
class DocumentationSampling {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DocumentationSampling.class);

    /// write_documentation's argument for the user's answer where no form can be shown.
    static final String ARG = "sampling";
    /// The argument's description.
    static final String ARG_DESCRIPTION = "Only with the user's answer to the sample question the result asked: "
                                          + "stop, all, or a number of records in all; kept for the build.";
    /// The result's key for the question the agent asks the user in the chat, where no form can be shown.
    static final String QUESTION_KEY = "sampling_question";
    /// The answer to stop at the limits: the default.
    static final String STOP = "stop";
    /// The answer to go on until every event type and kind of record has three records.
    static final String ALL = "all";
    /// The form's answer to stop at the limits, its default.
    static final String STOP_OPTION = "Stop here";
    /// The form's answer to go on until every event type and kind of record has three records.
    static final String ALL_OPTION = "Continue until all have three";
    /// The form's answer to go on up to a number of records the user types.
    static final String OTHER = "Continue up to a number of records";
    /// The records going on needs may grow by, besides by more than half, before the user is asked again.
    static final int GROWN_RECORDS = 100;
    // The form's question, by its key.
    private static final String QUESTION = "go_on";
    private static final String TYPED_TITLE = "Records in all, e.g. 3,000";
    // The kept answer's keys.
    private static final String CHOICE = "choice";
    private static final String RECORDS = "records";
    private static final String MORE_RECORDS = "more_records";
    private static final String KINDS_SHORT = "kinds_short";
    private static final String HOW = "how";
    private static final String RECORDED = "recorded";
    private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*");

    private final Consent consent;
    private final Provider<BuildRecords> records;

    /// @param consent Asks the user in a form.
    /// @param records Keeps the answer with the build.
    @Inject
    DocumentationSampling(final Consent consent, final Provider<BuildRecords> records) {
        this.consent = consent;
        this.records = records;
    }

    /// @param call    The write_documentation call (its [#ARG]).
    /// @param context The call's context.
    /// @param build   The build, whose record keeps the answer.
    /// @return What settles, for the call, how far the documentation's sample goes.
    /// @throws ToolRefusal if [#ARG] is given and is none of its answers.
    Asker asker(final ToolCall call, final ToolCallContext context, final String build) {
        return new Asker(this, call, context, build, given(call).orElse(null));
    }

    /// @param call A write_documentation call.
    /// @return Its [#ARG]; empty where not given.
    /// @throws ToolRefusal if it is none of the answers.
    static Optional<Extent> given(final ToolCall call) {
        final Object raw = ToolArgs.raw(call, ARG);
        if (raw == null || NullSafe.isBlankString(String.valueOf(raw))) {
            return Optional.empty();
        }
        return Optional.of(parse(String.valueOf(raw)).orElseThrow(() -> new ToolRefusal(
                ARG + " is the user's answer to the sample question: stop, all, or a number of records in all, e.g. "
                + "3000")));
    }

    /// @param text An answer: `stop`, `all`, or a number of records (commas allowed), alone or in words.
    /// @return It; empty where it is none of them.
    static Optional<Extent> parse(final String text) {
        final String answer = NullSafe.string(text).strip().toLowerCase(Locale.ROOT);
        if (STOP.equals(answer) || STOP_OPTION.toLowerCase(Locale.ROOT).equals(answer)) {
            return Optional.of(Extent.STOP_HERE);
        }
        if (ALL.equals(answer) || ALL_OPTION.toLowerCase(Locale.ROOT).equals(answer)) {
            return Optional.of(Extent.EVERY_ONE);
        }
        final Matcher number = NUMBER.matcher(answer);
        if (number.find()) {
            try {
                final int records = Integer.parseInt(number.group().replace(",", ""));
                if (records > 0) {
                    return Optional.of(Extent.upTo(records));
                }
            } catch (final NumberFormatException e) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /// @param kept A kept answer, as [Asker] keeps it.
    /// @param now  What the limits leave short now.
    /// @return True if what going on would take has grown materially since the answer: by more than half and by at
    /// least [#GROWN_RECORDS] records.
    static boolean grown(final Map<String, Object> kept, final SurveySteps.Shortfall now) {
        final long then = kept.get(MORE_RECORDS) instanceof final Number number
                ? number.longValue()
                : 0;
        return now.moreRecords() - then >= GROWN_RECORDS && now.moreRecords() * 2L > then * 3L;
    }

    // The kept answer as an extent; empty where it isn't one.
    private static Optional<Extent> keptExtent(final Map<String, Object> kept) {
        final Object choice = kept.get(CHOICE);
        if (RECORDS.equals(choice) && kept.get(RECORDS) instanceof final Number number && number.intValue() > 0) {
            return Optional.of(Extent.upTo(number.intValue()));
        }
        return choice == null
                ? Optional.empty()
                : parse(String.valueOf(choice));
    }

    private void remember(final String build,
                          final Extent extent,
                          final SurveySteps.Shortfall shortfall,
                          final String how) {
        if (NullSafe.isBlankString(build)) {
            return;
        }
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put(CHOICE, extent.choice());
        if (RECORDS.equals(extent.choice())) {
            kept.put(RECORDS, extent.records());
        }
        kept.put(MORE_RECORDS, shortfall.moreRecords());
        kept.put(KINDS_SHORT, shortfall.typesShort() + shortfall.shapesShort());
        kept.put(HOW, how);
        kept.put(RECORDED, LocalDate.now(ZoneOffset.UTC).toString());
        try {
            records.get().rememberDocumentationSampling(build, kept);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep the documentation sample answer in build {}'s record: "
                                               + "{}", build, e.getMessage()), e);
        }
    }

    private Optional<Map<String, Object>> kept(final String build) {
        try {
            return records.get().documentationSampling(build);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No documentation sample answer read for build {}: {}", build,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }


    // --------------------------------------------------------------------------------


    /// How far the documentation's sample goes.
    ///
    /// @param choice  [#STOP], [#ALL], or `records`.
    /// @param records The most records in all, for `records`; 0 otherwise.
    record Extent(String choice, int records) {

        /// Stop at the limits: the reading budget and [SurveySteps#MOST_RECORDS].
        static final Extent STOP_HERE = new Extent(STOP, 0);
        /// Go on until every event type and kind of record has three records: no budget, no most.
        static final Extent EVERY_ONE = new Extent(ALL, 0);

        /// @param records The most records in all.
        /// @return Go on, past the budget, up to them.
        static Extent upTo(final int records) {
            return new Extent(RECORDS, records);
        }

        /// @param costs What a stream costs to read and the reading budget, or null for none.
        /// @return The limits the rounds stop at.
        SurveySteps.Limits limits(final SampleCover.Costs costs) {
            return switch (choice) {
                case STOP -> SurveySteps.Limits.defaults(costs);
                case ALL -> new SurveySteps.Limits(null, Integer.MAX_VALUE, "The user chose to go on until every "
                                                                            + "event type and kind of record has "
                                                                            + "three records.");
                default -> new SurveySteps.Limits(null, records, String.format(Locale.ROOT, "The user chose to go "
                                                                                            + "on up to %,d records.",
                        records));
            };
        }
    }


    /// Settles, once for a call, how far the documentation's sample goes: [#ARG] where given, else the build's kept
    /// answer (unless what going on takes has grown materially), else the user's answer in a form; where no form can
    /// be shown, the limits, with the question for the result ([#question()]).
    static final class Asker {

        private final DocumentationSampling sampling;
        private final ToolCall call;
        private final ToolCallContext context;
        private final String build;
        private final Extent given;
        private Extent settled;
        private String question;

        private Asker(final DocumentationSampling sampling,
                      final ToolCall call,
                      final ToolCallContext context,
                      final String build,
                      final Extent given) {
            this.sampling = sampling;
            this.call = call;
            this.context = context;
            this.build = build;
            this.given = given;
        }

        /// @param shortfall What the limits leave short.
        /// @return How far the sample goes.
        /// @throws ToolRefusal if the user's typed answer names no number of records, or they made no choice.
        Extent extent(final SurveySteps.Shortfall shortfall) {
            if (settled != null) {
                return settled;
            }
            if (given != null) {
                sampling.remember(build, given, shortfall, "given");
                settled = given;
                return settled;
            }
            final Optional<Extent> kept = sampling.kept(build)
                    .filter(answer -> !grown(answer, shortfall))
                    .flatMap(DocumentationSampling::keptExtent);
            if (kept.isPresent()) {
                settled = kept.get();
                return settled;
            }
            final Optional<Map<String, String>> answers = sampling.consent.chooseOrTypeEach(call,
                    context.formTitled("Documentation sample"),
                    ToolName.WRITE_DOCUMENTATION.id(), shortfall.summary(), Map.of(QUESTION, new Consent.OpenQuestion(
                            "Continue sampling?", List.of(STOP_OPTION, ALL_OPTION), OTHER, TYPED_TITLE)
                            .withPlaceholder(FormPlaceholders.of("3,000", "records in all"))));
            if (answers.isEmpty()) {
                question = "Ask the user in the chat: \"" + shortfall.question() + "\" (" + STOP_OPTION + "; "
                           + ALL_OPTION + "; or a number of records in all), then call "
                           + ToolName.WRITE_DOCUMENTATION.id() + " again with the same arguments and " + ARG + "="
                           + STOP + "|" + ALL + "|<records>: their answer is kept for the build. Until then the "
                           + "sample stops at its limits.";
                settled = Extent.STOP_HERE;
                return settled;
            }
            final String answer = answers.get().get(QUESTION);
            final Extent chosen = parse(answer).orElseThrow(() -> new ToolRefusal(
                    "The user's answer to the sample form ('" + answer + "') names no number of records: ask them "
                    + "how many, then call " + ToolName.WRITE_DOCUMENTATION.id() + " again with " + ARG
                    + "=<records> (or "
                    + ARG + "=" + STOP + " or " + ARG + "=" + ALL + ")."));
            sampling.remember(build, chosen, shortfall, "form");
            settled = chosen;
            return settled;
        }

        /// @return The question for the agent to ask in the chat, where no form could be shown; empty otherwise.
        Optional<String> question() {
            return Optional.ofNullable(question);
        }
    }
}
