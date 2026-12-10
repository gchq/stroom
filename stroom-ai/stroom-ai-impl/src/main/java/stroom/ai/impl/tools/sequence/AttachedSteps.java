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

package stroom.ai.impl.tools.sequence;

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.query.AttachedSources.Attached;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// sequence_query's steps given no index, defaulted from the table or dashboard attached to the chat (decided by the
/// user 2026-11-28): a step with no index takes the attached table's data source, its query's conditions added to
/// the step's own (all must hold), and the table's time range as the period where the call gives none; else the
/// attached dashboard's data source, where it has one. A step naming its index is as given.
final class AttachedSteps {

    private AttachedSteps() {
        // Static only.
    }

    /// @param request The call.
    /// @return True if a step (or the until step) gives no index.
    static boolean anyWithoutIndex(final ToolCall request) {
        final Map<?, ?> args = AbstractBuiltInTool.argsMap(request);
        final List<Map<?, ?>> steps = steps(args.get(SequenceQueryTool.STEPS_ARG));
        final Object until = args.get(SequenceQueryTool.UNTIL_ARG);
        if (until instanceof final Map<?, ?> map) {
            steps.add(map);
        }
        return steps.stream().anyMatch(AttachedSteps::noIndex);
    }

    /// The call with each step given no index defaulted from what is attached.
    ///
    /// @param request  The call.
    /// @param attached The table or dashboard attached to the chat.
    /// @param notes    Where what was defaulted is said, added to.
    /// @return The call, as it is where every step gives its index.
    /// @throws WorkspaceException if a step gives no index and nothing attached gives one data source, or the
    ///                            table's conditions can't be a step's.
    static ToolCall apply(final ToolCall request, final Attached attached, final List<String> notes) {
        if (!anyWithoutIndex(request)) {
            return request;
        }
        if (!attached.present()) {
            throw new WorkspaceException("A step has no index: give each step's data source (its uuid or name)"
                                         + NullSafe.getOrElse(attached.problem(), problem -> ". " + problem, "")
                                         + ".");
        }
        if (attached.sources().size() > 1) {
            throw new WorkspaceException("A step has no index, and " + attached.how() + " are several: give each "
                                         + "step's index.");
        }
        final DocRef source = attached.sources().getFirst();
        final List<Map<String, Object>> conditions = attached.table()
                ? conditions(attached.filter())
                : List.of();
        final Map<String, Object> args = new LinkedHashMap<>();
        AbstractBuiltInTool.argsMap(request).forEach((key, value) -> args.put(String.valueOf(key), value));
        final List<Object> steps = new ArrayList<>();
        for (final Map<?, ?> step : steps(args.get(SequenceQueryTool.STEPS_ARG))) {
            steps.add(defaulted(step, source, conditions));
        }
        args.put(SequenceQueryTool.STEPS_ARG, steps);
        if (args.get(SequenceQueryTool.UNTIL_ARG) instanceof final Map<?, ?> until) {
            args.put(SequenceQueryTool.UNTIL_ARG, defaulted(until, source, conditions));
        }
        notes.add("Steps given no index read " + attached.how() + (attached.table()
                ? ". " + attached.tableNote()
                : "."));
        final ToolCall defaulted = new ToolCall(request.id(), request.name(), JsonUtil.writeValueAsString(args,
                false));
        return attached.withPeriod(defaulted, SequenceQueryTool.TIME_FROM_ARG, SequenceQueryTool.TIME_TO_ARG);
    }

    /// A table's conditions as a step's `where`: each a `{field, condition, value}`, all to hold.
    ///
    /// @param filter The table's conditions, or null for none.
    /// @return Them; empty for none.
    /// @throws WorkspaceException if they aren't all plain conditions that must all hold (an OR or NOT group, a
    ///                            dictionary), which a step's `where` can't take.
    static List<Map<String, Object>> conditions(final ExpressionOperator filter) {
        final List<Map<String, Object>> out = new ArrayList<>();
        if (filter != null) {
            add(filter, out);
        }
        return out;
    }

    private static void add(final ExpressionOperator operator, final List<Map<String, Object>> out) {
        if (!operator.enabled()) {
            return;
        }
        final List<ExpressionItem> children = NullSafe.list(operator.getChildren()).stream()
                .filter(ExpressionItem::enabled)
                .toList();
        if (operator.op() != Op.AND && !(operator.op() == Op.OR && children.size() == 1)) {
            throw notConditions();
        }
        for (final ExpressionItem child : children) {
            if (child instanceof final ExpressionOperator nested) {
                add(nested, out);
            } else if (child instanceof final ExpressionTerm term) {
                out.add(condition(term));
            }
        }
    }

    private static Map<String, Object> condition(final ExpressionTerm term) {
        final String condition = NullSafe.get(term.getCondition(), Enum::name);
        if (term.getDocRef() != null || condition == null || !SequenceSteps.conditionNames().contains(condition)) {
            throw notConditions();
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("field", term.getField());
        out.put("condition", condition);
        out.put("value", NullSafe.string(term.getValue()));
        return out;
    }

    private static WorkspaceException notConditions() {
        return new WorkspaceException("A step has no index, and the attached table's query isn't only conditions "
                                      + "that must all hold (it has an OR or NOT group, a dictionary, or a "
                                      + "condition a step doesn't take), so it can't be a step's where: give the "
                                      + "step's index and where.");
    }

    // The step with the source as its index and the table's conditions added to its own, where it gives no index.
    private static Map<?, ?> defaulted(final Map<?, ?> step,
                                       final DocRef source,
                                       final List<Map<String, Object>> conditions) {
        if (!noIndex(step)) {
            return step;
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        step.forEach((key, value) -> out.put(String.valueOf(key), value));
        out.put(SequenceQueryTool.INDEX_KEY, source.getUuid());
        if (!conditions.isEmpty()) {
            final List<Object> where = new ArrayList<>(conditions);
            if (out.get(SequenceQueryTool.WHERE_KEY) instanceof final List<?> own) {
                where.addAll(own);
            } else if (out.get(SequenceQueryTool.WHERE_KEY) instanceof final Map<?, ?> one) {
                where.add(one);
            }
            out.put(SequenceQueryTool.WHERE_KEY, where);
        }
        return out;
    }

    private static Object parsed(final String text) {
        try {
            return JsonUtil.readValue(text, List.class);
        } catch (final RuntimeException e) {
            // Said by the steps' own checks.
            return null;
        }
    }

    private static boolean noIndex(final Map<?, ?> step) {
        return NullSafe.isBlankString(NullSafe.get(step.get(SequenceQueryTool.INDEX_KEY), String::valueOf));
    }

    // The steps given as objects, a JSON list given as text read (anything else left for the steps' own checks).
    private static List<Map<?, ?>> steps(final Object given) {
        final List<Map<?, ?>> out = new ArrayList<>();
        final Object parsed = given instanceof final String text && text.strip().startsWith("[")
                ? parsed(text)
                : given;
        if (parsed instanceof final List<?> list) {
            list.forEach(item -> {
                if (item instanceof final Map<?, ?> map) {
                    out.add(map);
                }
            });
        }
        return out;
    }
}
