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

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The arithmetic of numbers by their types, as the record of types and comparisons gives it.
class TestCalculator {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // Longs give a long, exactly.
            "${a} + ${b}|long:5|long:2|long 7",
            "${a} - ${b}|long:5|long:7|long -2",
            "${a} * ${b}|long:5|long:2|long 10",
            "${a} % ${b}|long:-7|long:2|long -1",
            "${a} + ${b}|long:9007199254740993|long:1|long 9007199254740994",
            "${a} + ${b}|integer:5|long:2|long 7",
            "-${a}|long:5|long:0|long -5",
            // Out of range is an error, and never wraps.
            "${a} + ${b}|long:9223372036854775807|long:1|error The result of 9223372036854775807 + 1 is out of the "
            + "range of a long",
            "${a} * ${b}|long:9223372036854775807|long:2|error The result of 9223372036854775807 * 2 is out of the "
            + "range of a long",
            "-${a}|long:-9223372036854775808|long:0|error The negative of -9223372036854775808 is out of the "
            + "range of a long",
            // Longs divided give a double, and div() whole division.
            "${a} / ${b}|long:5|long:2|double 2.5",
            "${a} ^ ${b}|long:2|long:3|double 8",
            "${a} / ${b}|long:5|long:0|error Can't divide by zero",
            "${a} % ${b}|long:5|long:0|error Can't divide by zero",
            // A decimal with a decimal or a long gives a decimal, exactly or to 38 digits.
            "${a} + ${b}|decimal:0.1|decimal:0.2|decimal 0.3",
            "${a} * ${b}|decimal:0.5|long:3|decimal 1.5",
            "${a} / ${b}|decimal:1|long:3|decimal 0.33333333333333333333333333333333333333",
            // Also to 38 places after the point, rather than an error.
            "${a} / ${b}|decimal:0.1|long:3|decimal 0.03333333333333333333333333333333333333",
            "${a} * ${b}|decimal:0.0000000000000000001|decimal:0.00000000000000000001|decimal 0",
            "${a} % ${b}|decimal:-7.5|long:2|decimal -1.5",
            "-${a}|decimal:0.5|long:0|decimal -0.5",
            "${a} / ${b}|decimal:1|decimal:0|error Can't divide by zero",
            "${a} * ${b}|decimal:99999999999999999999999999999999999999|long:10|error The result of",
            // A double with any number gives a double, and one out of range is an error.
            "${a} + ${b}|double:0.5|long:2|double 2.5",
            "${a} + ${b}|decimal:0.5|double:0.5|double 1",
            "${a} + ${b}|float:0.1|double:0.2|double 0.30000000000000004",
            "${a} * ${b}|double:1e300|double:1e300|error The result is out of the range of a double",
            "${a} / ${b}|double:5|double:0|error Can't divide by zero",
            "${a} ^ ${b}|double:-8|double:0.5|error The result is not a number"})
    void arithmetic(final String expression, final String a, final String b, final String expected)
            throws ParseException {
        final String actual = evalTyped(expression, a, b);
        if (expected.startsWith("error ")) {
            assertThat(actual).startsWith(expected);
        } else {
            assertThat(actual).isEqualTo(expected);
        }
    }

    // A total of longs is a long, and of decimals a decimal. An average of longs is a double.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "sum(${a}, ${b})|long:5|long:2|long 7",
            "sum(${a}, ${b})|decimal:0.1|decimal:0.2|decimal 0.3",
            "average(${a}, ${b})|long:5|long:2|double 3.5",
            "average(${a}, ${b})|decimal:1|decimal:2|decimal 1.5",
            "average(${a}, ${b})|decimal:1|long:2|decimal 1.5",
            "average(${a}, ${b})|long:2|decimal:1|decimal 1.5",
            "average(${a}, ${b})|decimal:0.1|long:0|decimal 0.05",
            // A total of longs past the largest long isn't an error when the average fits.
            "average(${a}, ${b})|long:9223372036854775807|long:9223372036854775807|double 9223372036854776000",
            "sum(${a}, ${b})|long:9223372036854775807|long:9223372036854775807|error The result of "
            + "9223372036854775807 + 9223372036854775807 is out of the range of a long"})
    void totals(final String expression, final String a, final String b, final String expected)
            throws ParseException {
        assertThat(evalTyped(expression, a, b)).isEqualTo(expected);
    }

    // round(), floor() and ceiling() of a number give the same type.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "round(${a})|long:5|long 5",
            "floor(${a}, 2)|long:5|long 5",
            "round(${a})|double:5.5|double 6",
            "round(${a})|double:-5.5|double -5",
            "round(${a})|decimal:5.5|decimal 6",
            "round(${a})|decimal:-5.5|decimal -5",
            "round(${a}, 1)|decimal:5.55|decimal 5.6",
            "floor(${a})|decimal:-5.5|decimal -6",
            "ceiling(${a})|decimal:5.1|decimal 6",
            "floor(${a}, 1)|decimal:5.19|decimal 5.1",
            "ceiling(${a}, 1)|decimal:5.1|decimal 5.1"})
    void rounding(final String expression, final String a, final String expected) throws ParseException {
        assertThat(evalTyped(expression, a)).isEqualTo(expected);
    }

    // Evaluates an expression whose fields a, b and c are of the types given, as `type:value`, in a query whose
    // time zone is Europe/London.
    static String evalTyped(final String expression, final String... fields) throws ParseException {
        return evalTyped(DateFunctionTestUtil.LONDON, expression, fields);
    }

    // As evalTyped(String, String...), in the context given.
    static String evalTyped(final ExpressionContext expressionContext,
                            final String expression,
                            final String... fields) throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        final Val[] values = new Val[fields.length];
        for (int i = 0; i < fields.length; i++) {
            fieldIndex.create(String.valueOf((char) ('a' + i)));
            values[i] = typed(fields[i]);
        }
        final Expression parsed = new ExpressionParser(new ParamFactory(Map.of()))
                .parse(expressionContext, fieldIndex, expression);
        parsed.setStaticMappedValues(Map.of());
        final stroom.query.language.functions.ref.ValueReferenceIndex index =
                new stroom.query.language.functions.ref.ValueReferenceIndex();
        parsed.addValueReferences(index);
        final stroom.query.language.functions.ref.StoredValues storedValues = index.createStoredValues();
        final Generator generator = parsed.createGenerator();
        generator.set(values, storedValues);
        return describe(generator.eval(storedValues, null));
    }

    private static Val typed(final String spec) {
        final int colon = spec.indexOf(':');
        final String type = spec.substring(0, colon);
        final String value = spec.substring(colon + 1);
        return switch (type) {
            case "long" -> ValLong.create(Long.parseLong(value));
            case "integer" -> ValInteger.create(Integer.parseInt(value));
            case "double" -> ValDouble.create(Double.parseDouble(value));
            case "float" -> ValFloat.create(Float.parseFloat(value));
            case "decimal" -> ValDecimal.create(new BigDecimal(value));
            case "duration" -> ValDuration.create(Duration.parse(value));
            case "period" -> ValPeriod.create(Period.parse(value));
            case "date" -> ValDate.create(LocalDate.parse(value));
            case "string" -> ValString.create(value);
            case "null" -> ValNull.INSTANCE;
            case "datetime" -> ValDateTime.create(Instant.parse(value));
            default -> throw new IllegalArgumentException(type);
        };
    }

    // The type and text of a value, or `error` and the start of its message.
    private static String describe(final Val val) {
        return val instanceof final ValErr err
                ? "error " + err.getMessage()
                : val.type().getName() + " " + val;
    }
}
