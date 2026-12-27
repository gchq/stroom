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

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexVariable;
import stroom.ai.impl.tools.indexing.PlanFunctions;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.validation.XsltExpressions;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/// What an index plan's expressions (its fields' value expressions and its index name's variables) give over the
/// sample's events, as a draft shows them: each field's values, the index names with their events, and what is
/// worth a look (values the source's own unchanged, functions of the plan no expression calls). An expression
/// failing on an event, a number field given a value that isn't a number, or an index name Elasticsearch would
/// refuse is refused before the plan is kept: Stroom would fail those documents.
final class PlanSampleValues {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PlanSampleValues.class);

    /// The records read of each stream.
    static final int PER_STREAM = 100;
    /// The records read in all.
    static final int MOST = 300;
    /// The key of the result holding what the expressions give, shown with the plan's table.
    static final String SAMPLE_VALUES = "sample_values";
    /// The key of the result holding the index names over the sample.
    static final String INDEX_NAMES = "index_names";

    // Characters of the records read of one stream.
    private static final int BUDGET = 5_000_000;
    // The distinct values shown of each field.
    private static final int EXAMPLES = 5;
    private static final Set<String> NUMBERS = Set.of("long", "double", "id");
    private static final Pattern WHOLE = Pattern.compile("^-?\\d+$");
    private static final Pattern DECIMAL = Pattern.compile("^-?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?$");

    private PlanSampleValues() {
        // Static only.
    }

    /// Reads the streams' first events and evaluates the plan's expressions over them, as its indexing XSLT does.
    ///
    /// @param streamReader Reads the Events streams' records.
    /// @param plan         The plan.
    /// @param streamIds    The Events streams the plan is drafted from.
    /// @return What the expressions give; nothing for a plan without any.
    /// @throws ToolRefusal if an expression fails on an event, a number field is given a value that isn't a number,
    /// or an index name is one Elasticsearch refuses.
    static Sampled read(final StreamReader streamReader, final FieldPlan plan, final List<Long> streamIds) {
        if (!evaluates(plan)) {
            return unevaluated(plan);
        }
        return of(plan, records(streamReader, streamIds));
    }

    /// As [#read], from the records already read.
    ///
    /// @param plan The plan.
    /// @param read The streams' first records ([#records]).
    /// @return What the expressions give; nothing for a plan without any.
    /// @throws ToolRefusal as [#read] does.
    static Sampled of(final FieldPlan plan, final Read read) {
        if (!evaluates(plan)) {
            return unevaluated(plan);
        }
        return of(plan, read.records(), read.unread());
    }

    /// Reads the streams' first records, as [#read] reads them, for what else is shown over the same sample.
    ///
    /// @param streamReader Reads the Events streams' records.
    /// @param streamIds    The Events streams the plan is drafted from.
    /// @return The records, and the streams that couldn't be read.
    static Read records(final StreamReader streamReader, final List<Long> streamIds) {
        final List<String> records = new ArrayList<>();
        final List<String> unread = new ArrayList<>();
        for (final long streamId : NullSafe.list(streamIds)) {
            final int want = Math.min(PER_STREAM, MOST - records.size());
            if (want <= 0) {
                break;
            }
            try {
                final StreamReader.Records read = streamReader.readRecords(streamId, 0, want, null, BUDGET);
                if (read != null) {
                    records.addAll(read.records());
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Events of stream {} not read: {}", streamId, e.getMessage()));
                unread.add(streamId + " (" + StreamSummaries.reason(e) + ")");
            }
        }
        return new Read(records, unread);
    }

    // Whether the plan has anything to evaluate over the sample: a value expression or an index variable.
    private static boolean evaluates(final FieldPlan plan) {
        return plan.leafFields().stream().anyMatch(PlannedField::hasExpression) || !plan.indexVariables().isEmpty();
    }

    // A plan with nothing to evaluate: the functions no expression calls are noted all the same.
    private static Sampled unevaluated(final FieldPlan plan) {
        final List<String> unused = PlanFunctions.unusedNotes(plan);
        return unused.isEmpty()
                ? Sampled.NONE
                : new Sampled(null, unused, Map.of());
    }

    /// As [#read], from records already read.
    ///
    /// @param plan    The plan.
    /// @param records Events records.
    /// @param unread  The streams that couldn't be read, each with why.
    /// @return What the expressions give.
    /// @throws ToolRefusal as [#read] does.
    static Sampled of(final FieldPlan plan, final List<String> records, final List<String> unread) {
        final PlannedValues values = PlannedValues.of(plan, records);
        final List<String> notes = new ArrayList<>(PlanFunctions.unusedNotes(plan));
        if (!unread.isEmpty()) {
            notes.add("Streams not read to show what the plan's expressions give: " + String.join(", ", unread));
        }
        if (values.unreadable() != null || values.indexed() == 0) {
            notes.add("No event read to show what the plan's expressions give" + (values.unreadable() == null
                    ? ""
                    : " (the plan's " + values.unreadable() + ")") + ": they are checked once the sample is indexed.");
            return new Sampled(null, notes, Map.of());
        }
        final List<PlannedValues.Sampled> samples;
        final Map<String, Integer> names;
        try {
            samples = values.expressionSamples(EXAMPLES);
            names = values.indexNames();
        } catch (final XsltExpressions.Failure e) {
            throw new ToolRefusal("An expression of the plan fails on the sample's events (" + e.getMessage() + "), "
                                  + "so Stroom would fail those documents. Nothing was kept: correct it (e.g. guard "
                                  + "a conversion with if (matches(., '...')) then ... else ()), or leave it out.");
        }
        refuseNotNumbers(plan, values);
        for (final String name : names.keySet()) {
            final String wrong = IndexVariable.nameProblem(name);
            if (wrong != null) {
                throw new ToolRefusal(wrong + ", given by the index variables for " + names.get(name) + " of the "
                                      + values.indexed() + " events read. Nothing was kept: correct the variables.");
            }
        }
        final List<String> lines = new ArrayList<>();
        final Map<String, Object> data = new LinkedHashMap<>();
        if (!samples.isEmpty()) {
            lines.add("### Values the expressions give over the sample (" + ToolText.thousands(values.indexed())
                      + " events)");
            lines.add("");
            lines.add("| Field | Value expression | Events with a value | Examples |");
            lines.add("| --- | --- | --- | --- |");
            final List<Map<String, Object>> given = new ArrayList<>();
            for (final PlannedValues.Sampled sample : samples) {
                lines.add("| " + cell(sample.field()) + " | " + cell(sample.expression()) + " | "
                          + sample.withValue() + " of " + sample.events() + " | " + (sample.examples().isEmpty()
                        ? "none"
                        : String.join(", ", sample.examples().stream().map(PlanSampleValues::cell).toList()))
                          + " |");
                final Map<String, Object> one = new LinkedHashMap<>();
                one.put("field", sample.field());
                one.put("events_with_value", sample.withValue());
                one.put("events", sample.events());
                one.put("examples", sample.examples());
                given.add(one);
                if (sample.values() > 0 && sample.unchanged() > 0) {
                    notes.add(sample.field() + ": " + sample.unchanged() + " of the " + sample.values() + " values "
                              + "its value expression gives are the source's own unchanged (" + sample.source()
                              + "). If every value should change, guard it: replace() gives its input back where "
                              + "its pattern doesn't match, e.g. if (matches(., '<pattern>')) then replace(., "
                              + "'<pattern>', '<replacement>') else ()");
                }
                if (sample.withValue() == 0) {
                    notes.add(sample.field() + ": its value expression gives no value for any of the "
                              + sample.events() + " events read, so the field would be empty: check it");
                }
            }
            data.put(SAMPLE_VALUES, given);
        }
        if (!plan.indexVariables().isEmpty()) {
            if (!lines.isEmpty()) {
                lines.add("");
            }
            lines.add("### Index names over the sample (" + ToolText.thousands(values.indexed()) + " events)");
            lines.add("");
            lines.add("| Index | Events |");
            lines.add("| --- | --- |");
            names.forEach((name, events) -> lines.add("| " + cell(name) + " | " + events + " |"));
            data.put(INDEX_NAMES, new LinkedHashMap<>(names));
        }
        return new Sampled(String.join("\n", lines), notes, data);
    }

    // A number field given a value that isn't a number: Elasticsearch refuses the document.
    private static void refuseNotNumbers(final FieldPlan plan, final PlannedValues values) {
        for (final PlannedField field : plan.leafFields()) {
            if (!field.hasExpression() || !NUMBERS.contains(field.type())) {
                continue;
            }
            final PlannedValues.Written written = values.written(field.name());
            if (!written.known()) {
                continue;
            }
            final Pattern number = "double".equals(field.type())
                    ? DECIMAL
                    : WHOLE;
            final List<String> wrong = written.perEvent().stream()
                    .flatMap(List::stream)
                    .flatMap(value -> field.multiple()
                            ? List.of(value).stream()
                            : List.of(value.split(" ", -1)).stream())
                    .filter(value -> !number.matcher(value).matches())
                    .distinct()
                    .limit(EXAMPLES)
                    .toList();
            if (!wrong.isEmpty()) {
                throw new ToolRefusal(field.name() + " is of type " + field.type() + ", but its value expression "
                                      + "gives values that aren't numbers over the sample (" + ToolText.list(wrong
                        .stream().map(value -> "'" + value + "'").toList()) + "), which Elasticsearch refuses with "
                                      + "the whole document. Nothing was kept: give only the number (e.g. if "
                                      + "(matches(., '^\\d+$')) then . else ()), or another type.");
            }
        }
    }

    // A value in a table cell: as code, its pipes escaped.
    private static String cell(final String value) {
        return "`" + NullSafe.string(value).replace("`", "'").replace("|", "\\|").replace("\n", " ") + "`";
    }


    // --------------------------------------------------------------------------------


    /// The records read of the streams a plan is drafted from.
    ///
    /// @param records The records, in stream order.
    /// @param unread  The streams that couldn't be read, each with why.
    record Read(List<String> records, List<String> unread) {

    }

    /// What the expressions give over the sample.
    ///
    /// @param markdown What the user is shown with the plan's table, or null for nothing.
    /// @param notes    What is worth a look, for the draft's notes.
    /// @param data     The values and index names, for the agent.
    record Sampled(String markdown, List<String> notes, Map<String, Object> data) {

        /// Nothing: a plan without expressions.
        static final Sampled NONE = new Sampled(null, List.of(), Map.of());

        /// Adds it to a draft's result: the markdown to show with the table, the data, and the notes to the draft's
        /// notes.
        ///
        /// @param result The result.
        void addTo(final Map<String, Object> result) {
            if (markdown != null && !markdown.isEmpty()) {
                result.put(IndexPlans.SHOWN_WITH_TABLE, markdown);
            }
            result.putAll(data);
            if (!notes.isEmpty()) {
                final List<Object> all = result.get("draft_notes") instanceof final List<?> given
                        ? new ArrayList<>(given)
                        : new ArrayList<>();
                all.addAll(notes);
                result.put("draft_notes", all);
            }
        }
    }
}
