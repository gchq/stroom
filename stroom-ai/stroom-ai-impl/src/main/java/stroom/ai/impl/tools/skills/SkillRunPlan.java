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

package stroom.ai.impl.tools.skills;

import stroom.ai.impl.tools.skills.SkillDoc.ExampleCall;
import stroom.ai.impl.tools.skills.SkillDoc.Skill;
import stroom.ai.impl.tools.skills.SkillDoc.Step;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

/// How `run_skill` runs a skill for each person, read from its numbered steps (decided by the user 2026-11-27):
///
/// * **code**: every step has an example call given in full (its tool named, its arguments complete, each
///   `{name}` in it `{person}` or one of the skill's parameters), so each person's run makes the calls as written,
///   by code, with no model;
/// * **model**: some steps have no call (a judgement step, e.g. "judge whether each transfer is business as usual
///   for the role"), so each person's run makes the calls by code and then asks the model to apply the judgement
///   steps to that person's results alone;
/// * **none**: it can't be run per person: a step's call isn't complete (no tool, arguments that can't be read, a
///   template's `[[...]]` placeholder, an elided `...` value, or a `{name}` that isn't a parameter), it has no
///   numbered steps, or no step makes a call (there would be nothing of the person's to judge).
///
/// The text before the first numbered step is not a step.
public final class SkillRunPlan {

    /// The parameter each person is given as, unless the call says another.
    public static final String PERSON = "person";

    private final Skill skill;
    private final Way way;
    private final List<PlannedCall> calls;
    private final List<Integer> judgementSteps;
    private final List<String> problems;

    private SkillRunPlan(final Skill skill,
                         final Way way,
                         final List<PlannedCall> calls,
                         final List<Integer> judgementSteps,
                         final List<String> problems) {
        this.skill = skill;
        this.way = way;
        this.calls = List.copyOf(calls);
        this.judgementSteps = List.copyOf(judgementSteps);
        this.problems = List.copyOf(problems);
    }

    /// @param skill A skill.
    /// @return How `run_skill` runs it.
    public static SkillRunPlan of(final Skill skill) {
        final Set<String> parameters = new LinkedHashSet<>();
        parameters.add(PERSON);
        skill.parameters().forEach(parameter -> parameters.add(parameter.name()));
        final List<PlannedCall> calls = new ArrayList<>();
        final List<Integer> judgement = new ArrayList<>();
        final List<String> problems = new ArrayList<>();
        final List<Step> steps = skill.steps().stream().filter(step -> step.number() > 0).toList();
        for (final Step step : steps) {
            if (step.calls().isEmpty()) {
                judgement.add(step.number());
                continue;
            }
            for (final ExampleCall call : step.calls()) {
                final String problem = problem(call, parameters);
                if (problem != null) {
                    problems.add("step " + step.number() + "'s call " + problem);
                } else {
                    calls.add(new PlannedCall(step.number(), call.tool(), call.arguments()));
                }
            }
        }
        if (steps.isEmpty()) {
            problems.add("it has no numbered steps");
        } else if (problems.isEmpty() && calls.isEmpty()) {
            problems.add("no step makes a call, so there is nothing of a person's to run or judge");
        }
        final Way way;
        if (!problems.isEmpty()) {
            way = Way.NONE;
        } else if (judgement.isEmpty()) {
            way = Way.CODE;
        } else {
            way = Way.MODEL;
        }
        return new SkillRunPlan(skill, way, calls, judgement, problems);
    }

    /// @return The skill.
    public Skill skill() {
        return skill;
    }

    /// @return How it runs.
    public Way way() {
        return way;
    }

    /// @return The calls each person's run makes, in step order (none where it can't be run).
    public List<PlannedCall> calls() {
        return calls;
    }

    /// @return The numbers of the steps with no call, which the model applies in a model run.
    public List<Integer> judgementSteps() {
        return judgementSteps;
    }

    /// @return Why it can't be run per person, where it can't.
    public List<String> problems() {
        return problems;
    }

    /// @param parameter A parameter's name.
    /// @return True if one of its calls uses it (`{name}`).
    public boolean uses(final String parameter) {
        final String use = "{" + parameter + "}";
        return calls.stream().anyMatch(call -> JsonUtil.writeValueAsString(call.arguments(), false).contains(use));
    }

    /// @return The line `check_skill` gives, e.g. `runs: code (2 calls a person: esql_query, table)`.
    public String describe() {
        return switch (way) {
            case CODE -> "runs: code (run_skill makes its " + callsText() + " a person as written, no model)";
            case MODEL -> "runs: model (judgement step" + (judgementSteps.size() == 1
                    ? " "
                    : "s ") + String.join(", ", judgementSteps.stream().map(String::valueOf).toList())
                          + ": run_skill makes its " + callsText() + " a person by code, then the model applies "
                          + "the judgement steps to that person's results alone)";
            case NONE -> "runs: not by run_skill (" + String.join("; ", problems) + ")";
        };
    }

    /// @param call   One of its calls.
    /// @param values Each parameter's value, by name (the person's under its parameter).
    /// @return The call's arguments as JSON, each `{name}` with a value replaced by it.
    public static String arguments(final PlannedCall call, final Map<String, String> values) {
        return JsonUtil.writeValueAsString(substituted(call.arguments(), values), false);
    }

    private String callsText() {
        final List<String> tools = calls.stream().map(PlannedCall::tool).distinct().toList();
        return calls.size() + " call" + (calls.size() == 1
                ? ""
                : "s") + " (" + String.join(", ", tools) + ")";
    }

    // Why a call isn't complete, or null if it is.
    private static String problem(final ExampleCall call, final Set<String> parameters) {
        if (call.problem() != null) {
            return "can't be read: " + call.problem();
        }
        final String json = NullSafe.string(call.json());
        if (SkillDoc.PLACEHOLDER.matcher(json).find()) {
            return "has a template's [[...]] placeholder still to fill";
        }
        if (hasElidedValue(call.arguments())) {
            return "leaves a value out ('...')";
        }
        final Matcher use = SkillDoc.PARAMETER_USE.matcher(json);
        while (use.find()) {
            if (!parameters.contains(use.group(1))) {
                return "uses {" + use.group(1) + "}, which isn't one of its parameters (or {" + PERSON + "})";
            }
        }
        return null;
    }

    private static boolean hasElidedValue(final Object value) {
        return switch (value) {
            case final Map<?, ?> map -> map.values().stream().anyMatch(SkillRunPlan::hasElidedValue);
            case final List<?> list -> list.stream().anyMatch(SkillRunPlan::hasElidedValue);
            case final String text -> "...".equals(text.strip()) || "…".equals(text.strip());
            case null, default -> false;
        };
    }

    private static Object substituted(final Object value, final Map<String, String> values) {
        return switch (value) {
            case final Map<?, ?> map -> {
                final Map<String, Object> result = new LinkedHashMap<>();
                map.forEach((key, item) -> result.put(String.valueOf(key), substituted(item, values)));
                yield result;
            }
            case final List<?> list -> list.stream().map(item -> substituted(item, values)).toList();
            case final String text -> SkillParameters.substitute(text, values);
            case null, default -> value;
        };
    }


    // --------------------------------------------------------------------------------


    /// How a skill runs for each person.
    public enum Way {
        /// Its calls made as written, by code.
        CODE,
        /// Its calls by code, then the model applies its judgement steps to the person's results.
        MODEL,
        /// It can't be run per person.
        NONE
    }

    /// A call each person's run makes.
    ///
    /// @param step      The step's number.
    /// @param tool      The tool.
    /// @param arguments Its arguments, as the skill gives them (with `{name}` uses).
    public record PlannedCall(int step, String tool, Map<String, Object> arguments) {

    }
}
