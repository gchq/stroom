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

package stroom.query.language.functions;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// Gives every function a null, and then an error, in each of its arguments, and checks that it gives null or that
/// error, and the error when it is given both, as types-and-comparisons.md says, but for the functions that it
/// names as exceptions. Each argument is given sample values of its types until the call gives a value, and a call
/// that none give a value for can't be checked, so is counted, and that count is kept from growing.
class TestFunctionNullsAndErrors {

    private static final ValErr ERROR = ValErr.create("A mistake in the row");
    private static final String FIELD = "${field}";

    // The functions that leave nulls out, or give true or false for them, as the record says: those that join
    // their values, as concat() and the links do, those that total them, as max(a, b) and sum(a, b) do, those that
    // choose between them, and the logic of nulls.
    private static final Set<String> NULLS_LEFT_OUT = Set.of(
            "concat", "coalesce", "if", "case", "decode", "max", "min", "sum", "average", "stDev", "variance",
            "and", "or", "in", "in~", "isDistinctFrom");

    // The functions that round, whose third argument is an origin or a time zone.
    private static final Set<String> ROUNDING = Set.of("floor", "ceiling", "round");

    // The functions that choose a value, which only work out what they give, so an error elsewhere isn't seen.
    private static final Set<String> CHOOSING = Set.of("if", "case", "decode", "coalesce");

    // The functions that are a source's own search, which a where reads as a term, so are refused anywhere else.
    private static final Set<String> SOURCE_SEARCHES = Set.of("similar");

    // The calls that no sample values give a value for: those that need a store, AI, XML or a query parameter, the
    // operators like, startswith, endswith and in, which are not called as functions, and some with a unit, a
    // pattern or a time zone that the samples don't have.
    private static final int MOST_UNCHECKED = 18;

    // The most sets of sample values that are tried for a call.
    private static final int MOST_TRIES = 400;

    @Test
    void nullsGiveNullAndErrorsTheError() {
        final List<String> wrong = new ArrayList<>();
        final List<String> unchecked = new ArrayList<>();
        int checked = 0;
        for (final FunctionDef def : FunctionFactory.getFunctionDefinitions()) {
            final Set<FunctionCategory> categories = Set.of(def.commonCategory());
            final String name = callName(def);
            if (name == null
                || SOURCE_SEARCHES.contains(def.name())
                || categories.contains(FunctionCategory.AGGREGATE)
                || categories.contains(FunctionCategory.TYPE_CHECKING)) {
                // Aggregates leave nulls and errors out, the tests of type see them, and a source's own search has
                // no value of its own.
                continue;
            }
            final boolean leavesNullsOut = NULLS_LEFT_OUT.contains(def.name())
                                           || categories.contains(FunctionCategory.LINK);
            final boolean choosing = CHOOSING.contains(def.name());
            for (final FunctionSignature signature : def.signatures()) {
                for (final List<FunctionArg> args : argLists(signature)) {
                    final List<String> samples = samplesThatWork(name, args);
                    if (samples == null) {
                        unchecked.add(name + args.stream().map(FunctionArg::name).toList());
                        continue;
                    } else if (isAggregate(call(name, samples))) {
                        // Aggregates leave nulls and errors out, as a call of sum() of one value is.
                        continue;
                    }
                    for (int i = 0; i < samples.size(); i++) {
                        final Val sample = eval(samples.get(i), ValNull.INSTANCE);
                        final List<String> withField = with(samples, i, FIELD);
                        if (!eval(call(name, withField), sample).type().isValue()) {
                            // The argument only takes a literal, as a pattern can be.
                            continue;
                        }
                        checked++;
                        final String call = call(name, withField);
                        final Val withNull = eval(call, ValNull.INSTANCE);
                        if (!leavesNullsOut && !withNull.type().isNull()) {
                            wrong.add(call + " with a null gives " + withNull);
                        }
                        // A null that is written is worked out when the expression is compiled, and a comparison
                        // with one is refused, as it is always null.
                        final String written = call(name, with(samples, i, "null"));
                        final Val withWrittenNull = eval(written, ValNull.INSTANCE);
                        // In the third place of rounding a null that is written is no origin, as it has been, and
                        // not a time zone, until stage 15 takes the null that holds an origin's place away.
                        final boolean noOrigin = ROUNDING.contains(def.name()) && i == 2 && samples.size() == 3;
                        if (!noOrigin
                            && !isComparisonWithNull(withWrittenNull)
                            && (withWrittenNull.type().isError()
                                || (!leavesNullsOut && !withWrittenNull.type().isNull()))) {
                            wrong.add(written + " gives " + withWrittenNull);
                        }
                        final Val withError = eval(call, ERROR);
                        if (!choosing && !isTheError(withError)) {
                            wrong.add(call + " with an error gives " + withError);
                        }
                        // An error comes before a null, wherever each is.
                        for (final int other : new int[]{i - 1, i + 1}) {
                            if (!choosing && other >= 0 && other < samples.size()) {
                                final String withBoth = call(name, with(withField, other, "null"));
                                final Val result = eval(withBoth, ERROR);
                                if (!isTheError(result) && !isRefusal(result)) {
                                    wrong.add(withBoth + " with an error gives " + result);
                                }
                            }
                        }
                    }
                }
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(checked).isGreaterThan(250);
        assertThat(unchecked).hasSizeLessThanOrEqualTo(MOST_UNCHECKED);
    }

    // The name that the function is called by, as an operator such as '=' has one too, or null if it has none.
    private static String callName(final FunctionDef def) {
        final List<String> names = new ArrayList<>();
        names.add(def.name());
        names.addAll(Arrays.asList(def.aliases()));
        for (final String name : names) {
            if (name.matches("[A-Za-z][A-Za-z0-9]*")) {
                return name;
            }
        }
        return null;
    }

    // The arguments of a call with only those that are needed, and of one with all, with one of each varargs.
    private static List<List<FunctionArg>> argLists(final FunctionSignature signature) {
        final List<FunctionArg> needed = new ArrayList<>();
        final List<FunctionArg> all = new ArrayList<>();
        for (final FunctionArg arg : signature.args()) {
            final int count = arg.isVarargs()
                    ? Math.max(1, arg.minVarargsCount())
                    : 1;
            for (int i = 0; i < count; i++) {
                all.add(arg);
                if (!arg.isOptional() && (!arg.isVarargs() || i < arg.minVarargsCount())) {
                    needed.add(arg);
                }
            }
        }
        final List<List<FunctionArg>> lists = new ArrayList<>();
        if (!needed.isEmpty()) {
            lists.add(needed);
        }
        if (all.size() != needed.size()) {
            lists.add(all);
        }
        return lists;
    }

    // The first set of sample values that the call gives a value for, or null if none does.
    private static List<String> samplesThatWork(final String name, final List<FunctionArg> args) {
        final List<List<String>> choices = args.stream().map(TestFunctionNullsAndErrors::samples).toList();
        final int[] index = new int[args.size()];
        for (int tries = 0; tries < MOST_TRIES; tries++) {
            final List<String> samples = new ArrayList<>();
            for (int i = 0; i < index.length; i++) {
                samples.add(choices.get(i).get(index[i]));
            }
            if (eval(call(name, samples), ValNull.INSTANCE).type().isValue()) {
                return samples;
            }
            // The next set, as an odometer turns.
            int i = index.length - 1;
            while (i >= 0 && ++index[i] == choices.get(i).size()) {
                index[i] = 0;
                i--;
            }
            if (i < 0) {
                return null;
            }
        }
        return null;
    }

    // The sample values of an argument, as they are written, for each of the types that it takes.
    private static List<String> samples(final FunctionArg arg) {
        final Set<String> samples = new LinkedHashSet<>();
        // A time zone that is written is in one of three forms, so other text is never one.
        if ("timezone".equals(arg.name())) {
            return List.of("'UTC'");
        }
        for (final String allowed : arg.allowedValues()) {
            samples.add("'" + allowed + "'");
        }
        if (!arg.defaultValue().isEmpty()) {
            samples.add("'" + arg.defaultValue() + "'");
        }
        for (final Class<? extends Val> type : arg.argType()) {
            if (ValString.class.equals(type)) {
                samples.addAll(List.of("'a'", "'UTC'", "'yyyy'", "'2024-07-01T00:00:00Z'", "'P1D'", "'10.0.0.1'",
                        "'http://user@host:8080/path?query#fragment'", "'{\"a\": 1}'", "'.'", "'SHA-256'",
                        "'hh:mm'", "'second'", "'$.a'",
                        // What the constructors and the readers of a duration take.
                        "'2024-07-01T09:30'", "'2024-07-01'", "'1h30m'", "'01:30'"));
            } else if (ValBoolean.class.equals(type)) {
                samples.add("true");
            } else if (ValDateTime.class.equals(type)) {
                samples.add("datetime('2024-07-01T00:00:00Z')");
            } else if (ValDate.class.equals(type)) {
                samples.add("date('2024-07-01')");
            } else if (ValDuration.class.equals(type)) {
                samples.add("1h");
            } else if (ValPeriod.class.equals(type)) {
                samples.add("P1D");
            } else if (ValIp.class.equals(type)) {
                samples.add("toIp('10.0.0.1')");
            } else if (ValList.class.equals(type)) {
                samples.addAll(List.of("['a', 'b']", "[2]"));
            } else if (ValJson.class.equals(type)) {
                samples.add("parseJson('{\"a\": [1]}')");
            } else if (Val.class.equals(type)) {
                samples.addAll(List.of("2", "'a'", "datetime('2024-07-01T00:00:00Z')", "1h", "'2024-07-01T00:00:00Z'",
                        "'P1D'", "'10.0.0.1'"));
            } else {
                samples.addAll(List.of("2", "1"));
            }
        }
        return new ArrayList<>(samples);
    }

    private static List<String> with(final List<String> samples, final int position, final String text) {
        final List<String> result = new ArrayList<>(samples);
        result.set(position, text);
        return result;
    }

    private static String call(final String name, final List<String> args) {
        return name + "(" + String.join(", ", args) + ")";
    }

    private static boolean isTheError(final Val val) {
        return val instanceof final ValErr err && err.getMessage().contains(ERROR.getMessage());
    }

    // A null written where only a literal of another type is taken is refused when the expression is compiled.
    private static boolean isRefusal(final Val val) {
        return val instanceof final ValErr err && err.getMessage().startsWith("TokenException");
    }

    // A comparison with a written null is refused, as it is null whatever the other value is.
    private static boolean isComparisonWithNull(final Val val) {
        return isRefusal(val) && val.toString().contains("A comparison with null is null");
    }

    private static boolean isAggregate(final String call) {
        try {
            final FieldIndex fieldIndex = new FieldIndex();
            fieldIndex.create("field");
            return new ExpressionParser(new ParamFactory(Map.of()))
                    .parse(DateFunctionTestUtil.LONDON, fieldIndex, call)
                    .hasAggregate();
        } catch (final Exception e) {
            return false;
        }
    }

    private static Val eval(final String call, final Val field) {
        try {
            // The time zone of the query is London's, as a query has one.
            return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, call, field);
        } catch (final Exception e) {
            return ValErr.create(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
