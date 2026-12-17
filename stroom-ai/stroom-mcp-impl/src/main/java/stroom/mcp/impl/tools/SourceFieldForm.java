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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.sample.SourceTypeEvidence;
import stroom.ai.impl.tools.sample.SourceTypeFields;
import stroom.ai.impl.tools.sample.SourceTypeHeaders;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/// survey_feed's source type field form, as the user is shown it: the candidates, their values and what tells their
/// values apart in a table shown before the form, and a short form after it (decided by the user 2026-12-17, from
/// chat 235: the form's message had grown to about 900 characters, every candidate's values, evidence and what was
/// read). The table is shown as the catalogue's sets and the Data names' table are ([ShownAgain]): in Stroom AI's
/// chat right above the form, in the same call; for a client over /mcp it comes back first (`needs_showing`), and
/// the form follows on the call after.
final class SourceFieldForm {

    /// The form's title.
    static final String TITLE = "Source type field";
    /// The build records' key of the table's mark, shown to a client over /mcp ([#showing]).
    static final String SHOWN = "source_type_field_shown";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SourceFieldForm.class);

    private static final String DIGEST = "digest";
    private static final String AT = "at";
    private static final String ASKED_BY = "asked_by";
    // The values (or pairs of values) a row names; the rest said as "+N more".
    private static final int VALUES_SAID = 4;
    // The source types proposed for a pair of readings that its row names.
    private static final int ROWS_SAID = 4;

    private SourceFieldForm() {
        // Static only.
    }

    /// The table shown before the form: a row for each candidate, its values with the share of the records read
    /// holding each, and what tells them apart; under it, what was read, and what follows the answer.
    ///
    /// @param candidates The candidates, counted ([SourceValueCounts#count]).
    /// @param counted    What their values were counted over.
    /// @param records    The records the candidates were chosen from.
    /// @param read       What they were read from, e.g. `the first records of 5 streams spread over the build's
    ///                   sample (2,000 records)`.
    /// @param more       True when more could be read before the user answers.
    /// @param indication True when the values are an indication only, every one of them counted once the field is
    ///                   confirmed.
    /// @return The table, as Markdown, with one or two plain lines under it.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static String table(final List<SourceTypeFields.Candidate> candidates,
                        final SourceValueCounts.Counted counted,
                        final List<Map<String, Object>> records,
                        final String read,
                        final boolean more,
                        final boolean indication) {
        return table(candidates, counted, records, read, more, indication, Map.of());
    }

    /// The table shown before the form ([#table(List, SourceValueCounts.Counted, List, String, boolean,
    /// boolean)]), its candidates read from the parts' headers ([SourceTypeHeaders], decided by the user 2026-12-18)
    /// each with the parts holding its values and what those parts hold.
    ///
    /// @param candidates The candidates, counted ([SourceValueCounts#count]), the headers' among them.
    /// @param counted    What their values were counted over.
    /// @param records    The records the candidates were chosen from.
    /// @param read       What they were read from.
    /// @param more       True when more could be read before the user answers.
    /// @param indication True when the values are an indication only.
    /// @param headers    The parts' headers among the candidates, by field (`meta:<Attribute>`).
    /// @return The table, as Markdown, with one or two plain lines under it.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static String table(final List<SourceTypeFields.Candidate> candidates,
                        final SourceValueCounts.Counted counted,
                        final List<Map<String, Object>> records,
                        final String read,
                        final boolean more,
                        final boolean indication,
                        final Map<String, SourceTypeHeaders.Header> headers) {
        final List<String> lines = new ArrayList<>();
        lines.add("| Field | Values (share of " + plural(counted.records(), "record") + ") | Told apart by |");
        lines.add("| --- | --- | --- |");
        candidates.forEach(candidate -> {
            final SourceTypeHeaders.Header header = headers.get(candidate.field());
            lines.add("| " + CatalogueTables.cell(candidate.field()) + " | " + CatalogueTables.cell(header != null
                    ? header.valuesSaid()
                    : values(candidate, counted)) + " | " + CatalogueTables.cell(header != null
                    ? header.evidence()
                    : toldApart(candidate, records)) + " |");
        });
        lines.add("");
        final StringBuilder said = new StringBuilder("Read from " + read + " so far.");
        if (counted.streams() < counted.picked()) {
            said.append(" Only ").append(counted.streams()).append(" of ").append(counted.picked())
                    .append(" streams were read in time, so there may be more values.");
        }
        lines.add(said.toString());
        if (indication) {
            // Decided by the user (2026-12-04): a quick look, labelled as one; every value is counted after.
            lines.add("An indication only: every value found is put to you before the source types are recorded.");
        } else if (more) {
            lines.add("You can ask for more streams or records to be read before answering.");
        } else {
            lines.add("Once confirmed, each source type is profiled, and you choose the ones this build covers.");
        }
        return String.join("\n", lines);
    }

    /// @param feed The feed.
    /// @return The form's message: short, naming the feed, the table above it holding the detail.
    static String message(final String feed) {
        return "Feed '" + feed + "' looks like it mixes several sources. Which field in the table above says which "
               + "source each record came from?";
    }

    /// @param candidate A candidate.
    /// @return How the form offers it: a field by its name and how many values it has, e.g. `Workload (5
    /// values)`; a pair of readings by its own label.
    static String option(final SourceTypeFields.Candidate candidate) {
        if (candidate.combination()) {
            return candidate.label();
        }
        return candidate.field() + " (" + plural(candidate.values().size(), "value") + ")";
    }

    /// The table for a client over /mcp to show, where its form can't be asked yet: not shown, shown for other
    /// candidates or reading, or shown longer ago than it stays in view ([ShownAgain#SHOWN_FRESH_MS]), as the Data
    /// names' table is shown ([WrapperChoice#showing]). Nothing in Stroom AI's chat, which shows the table itself
    /// right above its form, in the same call ([#shownBeforeForm]).
    ///
    /// @param call      The call.
    /// @param context   Its context.
    /// @param records   The build records, keeping the table's mark.
    /// @param build     The build.
    /// @param feed      The feed.
    /// @param table     The table.
    /// @param keyedBy   What the table is about: the fields it offers and what they were read from.
    /// @param startedMs When the call started, before its own work, in epoch milliseconds.
    /// @param readMore  How the agent has more read before the user answers, or blank.
    /// @return The result showing the table, marked as shown now; empty where the form may be asked now.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Optional<Map<String, Object>> showing(final ToolCall call,
                                                 final ToolCallContext context,
                                                 final BuildRecords records,
                                                 final String build,
                                                 final String feed,
                                                 final String table,
                                                 final String keyedBy,
                                                 final long startedMs,
                                                 final String readMore) {
        if (!context.userQuestions().canAsk() || context.userQuestions().canShow()) {
            return Optional.empty();
        }
        final String digest = digest(build, feed, keyedBy);
        final Map<String, Object> mark = shownMark(records, build, digest);
        if (mark != null && (Objects.equals(call.id(), mark.get(ASKED_BY))
                             || (mark.get(AT) instanceof final Number at
                                 && ShownAgain.fresh(at.longValue(), startedMs)))) {
            return Optional.empty();
        }
        final String again = call.name() + " again with the same arguments";
        final String why = mark != null && mark.get(AT) instanceof final Number at
                ? ShownAgain.late(at.longValue(), startedMs)
                        .map(elapsed -> ShownAgain.why(elapsed, ShownAgain.SHOWN_FRESH_MS, again))
                        .orElse("")
                : "";
        final Map<String, Object> showing = new LinkedHashMap<>();
        showing.put("feed", feed);
        showing.put("status", "needs_showing");
        showing.put("table", table);
        showing.put("hint", why + "Show the table to the user in your reply, as it is, whole (Markdown: don't "
                            + "shorten, restyle or summarise it), then, in the same turn and without waiting for a "
                            + "reply (the form is what asks the user), call " + again + ": a short form asks the "
                            + "user which field in the table says which source each record came from, or whether "
                            + "the feed is one source. Don't choose for them. Nothing was surveyed yet."
                            + (NullSafe.isBlankString(readMore)
                ? ""
                : " " + readMore));
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", call.name());
        next.put("arguments", JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(call)));
        next.put("then", "asks the user in a short form");
        showing.put("next", next);
        // Marked as shown as late as can be, right before the result goes back: the form follows if the next call
        // starts within SHOWN_FRESH_MS of it.
        remember(records, build, mark(digest, System.currentTimeMillis(), null));
        return Optional.of(showing);
    }

    /// The table put before the form the call asks next: in Stroom AI's chat, shown there now, once for the call
    /// (told apart by what it is about, not its counts, which may differ when the chat makes the call again with
    /// the answer); elsewhere ([#showing] gave nothing to show) the call asking is kept with the table's mark, so
    /// made again with the answer, however long the user takes, the table is in view for it still.
    ///
    /// @param call    The call asking.
    /// @param context Its context.
    /// @param records The build records.
    /// @param build   The build.
    /// @param feed    The feed.
    /// @param table   The table.
    /// @param keyedBy What the table is about, as given to [#showing].
    @SuppressWarnings("checkstyle:ParameterNumber")
    static void shownBeforeForm(final ToolCall call,
                                final ToolCallContext context,
                                final BuildRecords records,
                                final String build,
                                final String feed,
                                final String table,
                                final String keyedBy) {
        if (ShownAgain.shownInChat(call, context, table, keyedBy)) {
            return;
        }
        final String digest = digest(build, feed, keyedBy);
        final Map<String, Object> mark = shownMark(records, build, digest);
        if (mark != null && call.id() != null && !call.id().equals(mark.get(ASKED_BY))) {
            remember(records, build, mark(digest, ((Number) mark.get(AT)).longValue(), call.id()));
        }
    }

    // A candidate's values: the commonest with the share of the records read holding each (a pair of readings'
    // pairs, by their count alone), and for a reading into held values the formats it reads and the records it gives
    // no value.
    private static String values(final SourceTypeFields.Candidate candidate, final SourceValueCounts.Counted counted) {
        if (candidate.combination()) {
            return plural(candidate.values().size(), "pair") + ": " + listed(candidate.values(), VALUES_SAID);
        }
        final StringBuilder out = new StringBuilder(SourceValueCounts.shares(candidate, counted));
        if (candidate.held()) {
            out.append("; read inside a held field (").append(formats(candidate)).append(")");
            if (candidate.noValue() > 0) {
                out.append("; ").append(plural(candidate.noValue(), "record")).append(" with no value");
            }
        }
        return out.toString();
    }

    // What tells a candidate's values apart: the fields and message formats only some of them have, and for a pair
    // of readings why it is offered and the source types proposed for it.
    private static String toldApart(final SourceTypeFields.Candidate candidate,
                                    final List<Map<String, Object>> records) {
        final List<String> parts = new ArrayList<>();
        final String evidence = SourceTypeEvidence.of(records, candidate.field()).listed();
        if (!evidence.isEmpty()) {
            parts.add(evidence);
        }
        if (candidate.combination()) {
            parts.addAll(candidate.combined().evidence());
            parts.add("proposed source types: " + listed(candidate.combined().rows().stream()
                    .map(row -> row.row().name())
                    .toList(), ROWS_SAID));
        }
        return parts.isEmpty()
                ? "Only their messages' wording"
                : String.join("; ", parts);
    }

    // The first few, and how many more.
    private static String listed(final List<String> items, final int most) {
        final List<String> said = new ArrayList<>(items.subList(0, Math.min(most, items.size())));
        if (items.size() > most) {
            said.add("+" + (items.size() - most) + " more");
        }
        return String.join(", ", said);
    }

    // The formats a held reading reads, with their records.
    private static String formats(final SourceTypeFields.Candidate candidate) {
        final List<String> said = new ArrayList<>();
        new TreeSet<>(candidate.formats().keySet()).forEach(format -> said.add(format + " "
                                                                              + String.format(Locale.ROOT, "%,d",
                candidate.formats().get(format))));
        return String.join(", ", said);
    }

    private static String plural(final int count, final String noun) {
        return String.format(Locale.ROOT, "%,d", count) + " " + noun + (count == 1
                ? ""
                : "s");
    }

    // The table's digest: the same build, feed, fields and reading are the same showing.
    private static String digest(final String build, final String feed, final String keyedBy) {
        return Consent.reviewId(build + "\n" + feed + "\n" + keyedBy);
    }

    // The build's mark of the table shown, where it is this table's; else null.
    private static Map<String, Object> shownMark(final BuildRecords records, final String build, final String digest) {
        try {
            final Map<String, Object> mark = records.draftChoice(build, SHOWN).map(JsonValues::mapOrEmpty)
                    .orElse(Map.of());
            return digest.equals(mark.get(DIGEST)) && mark.get(AT) instanceof Number
                    ? mark
                    : null;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, SHOWN, e.getMessage()));
            return null;
        }
    }

    private static Map<String, Object> mark(final String digest, final long at, final String askedBy) {
        final Map<String, Object> mark = new LinkedHashMap<>();
        mark.put(DIGEST, digest);
        mark.put(AT, at);
        if (askedBy != null) {
            mark.put(ASKED_BY, askedBy);
        }
        return mark;
    }

    private static void remember(final BuildRecords records, final String build, final Map<String, Object> mark) {
        try {
            records.rememberDraftChoice(build, SHOWN, mark);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", SHOWN, build,
                    e.getMessage()), e);
        }
    }
}
