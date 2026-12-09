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

import stroom.query.api.DateTimeSettings;
import stroom.query.language.functions.ref.LeftOut;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;
import java.util.HashMap;

import static org.assertj.core.api.Assertions.assertThat;

class TestErrorsLeftOut {

    private static final String ERROR = "Can't read 'x' as a number";

    // Each aggregate leaves out the errors in its rows' values, so that one bad row doesn't spoil the total, and
    // counts them, with the first error, for the search to report once.
    @ParameterizedTest
    @ValueSource(strings = {
            "sum(${val1})",
            "min(${val1})",
            "max(${val1})",
            "average(${val1})",
            "stDev(${val1})",
            "variance(${val1})",
            "joining(${val1})",
            "distinct(${val1})",
            "countUnique(${val1})",
            "countDistinct(${val1})",
            "dcount(${val1})"})
    void anAggregateCountsTheErrorsItLeavesOut(final String aggregate) throws ParseException {
        final LeftOut leftOut = new LeftOut();
        final Aggregate parsed = parse(aggregate, leftOut);
        final Generator generator = parsed.generator();
        final StoredValues storedValues = parsed.storedValues();

        generator.set(Val.of(ValLong.create(2)), storedValues);
        generator.set(Val.of(ValErr.create(ERROR)), storedValues);
        generator.set(Val.of(ValLong.create(4)), storedValues);
        generator.set(Val.of(ValErr.create("Another error")), storedValues);

        // The rows that aren't errors are still worked out.
        assertThat(generator.eval(storedValues, null).type().isError())
                .as("The result of %s", aggregate)
                .isFalse();
        assertThat(leftOut.drain()).containsExactly("Values left out of " + aggregate + " as errors: 2, " +
                                                    "the first: " + ERROR);
        assertThat(leftOut.isEmpty()).isTrue();
    }

    // A null is no error, so isn't counted.
    @ParameterizedTest
    @ValueSource(strings = {"sum(${val1})", "countUnique(${val1})", "joining(${val1})"})
    void aNullIsNotCounted(final String aggregate) throws ParseException {
        final LeftOut leftOut = new LeftOut();
        final Aggregate parsed = parse(aggregate, leftOut);

        parsed.generator().set(Val.of(ValNull.INSTANCE), parsed.storedValues());
        parsed.generator().set(Val.of(ValLong.create(1)), parsed.storedValues());

        assertThat(leftOut.isEmpty()).isTrue();
    }

    // A store gives an aggregate the same row once for each depth of its groups, which is one row left out.
    @ParameterizedTest
    @ValueSource(strings = {"sum(${val1})", "average(${val1})", "countUnique(${val1})", "joining(${val1})"})
    void aRowGivenAtEachDepthIsCountedOnce(final String aggregate) throws ParseException {
        final LeftOut leftOut = new LeftOut();
        final Aggregate parsed = parse(aggregate, leftOut);
        final Val[] row = Val.of(ValErr.create(ERROR));

        parsed.generator().set(row, parsed.storedValues());
        parsed.generator().set(row, parsed.storedValues());
        parsed.generator().set(row, parsed.storedValues());
        parsed.generator().set(Val.of(ValErr.create(ERROR)), parsed.storedValues());

        assertThat(leftOut.drain()).containsExactly(
                "Values left out of " + aggregate + " as errors: 2, the first: " + ERROR);
    }

    private static Aggregate parse(final String expression, final LeftOut leftOut) throws ParseException {
        final ExpressionContext expressionContext = ExpressionContext.builder()
                .maxStringLength(100)
                .dateTimeSettings(DateTimeSettings.builder().build())
                .leftOut(leftOut)
                .build();
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("val1");
        final Expression parsed = new ExpressionParser(new ParamFactory(new HashMap<>()))
                .parse(expressionContext, fieldIndex, expression);
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        parsed.addValueReferences(valueReferenceIndex);
        return new Aggregate(parsed.createGenerator(), valueReferenceIndex.createStoredValues());
    }

    private record Aggregate(Generator generator, StoredValues storedValues) {

    }
}
