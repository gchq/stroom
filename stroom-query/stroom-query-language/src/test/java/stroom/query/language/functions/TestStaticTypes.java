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

import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.text.ParseException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestStaticTypes {

    /// The type that a data source declares for a field is the type of its values in an expression.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ID|LONG",
            "INTEGER|LONG",
            "LONG|LONG",
            "FLOAT|DOUBLE",
            "DOUBLE|DOUBLE",
            "DECIMAL|DECIMAL",
            "BOOLEAN|BOOLEAN",
            "DATE|DATETIME",
            "DAY|DATE",
            "DURATION|DURATION",
            "TEXT|STRING",
            "KEYWORD|STRING",
            "JSON|JSON"})
    void ofField(final FieldType fieldType, final Type type) {
        assertThat(StaticTypes.ofField(fieldType)).isEqualTo(type);
    }

    /// A field with no declared type, or whose values can be of any type, is of any type.
    @Test
    void ofNoField() {
        assertThat(StaticTypes.ofField(null)).isNull();
        assertThat(StaticTypes.ofField(FieldType.ANY)).isNull();
    }

    /// The type of what an expression gives is worked out when it is compiled, where it can be, and is any type,
    /// shown as null, where it can't.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "1|LONG",
            "1 + 2|LONG",
            "1 / 2|DOUBLE",
            "'a' + 'b'|STRING",
            "datetime('2024-01-01T00:00:00Z') + 1d|DATETIME",
            "datetime('2024-01-01T00:00:00Z') - datetime('2024-01-01T00:00:00Z')|DURATION",
            "1h * 2|DURATION",
            "count()|LONG",
            "if(true(), 1, 2)|LONG",
            "coalesce(${Text}, 'x')|STRING",
            "max(${Number})|LONG",
            "average(${Number})|DOUBLE",
            "typeOf(1)|STRING",
            "${Text}|STRING",
            "${Time}|DATETIME",
            "${Untyped}|",
            "${Untyped} + 1|",
            "if(true(), ${Untyped}, 1)|",
            // A sum's type is what its values add up to.
            "sum(1, 2)|LONG",
            "sum(1, 0.5)|DOUBLE",
            "sum(1d, ${Time})|DATETIME",
            "sum(${Number})|LONG",
            "sum(${Untyped}, 1)|",
            // What a state holds can be of any type.
            "getState('map', 'key')|",
            "${Real} * P1D|PERIOD"})
    void staticType(final String expression, final Type type) throws ParseException {
        assertThat(compile(expression).staticType()).isEqualTo(type);
    }

    /// A field used as a type it isn't is refused when the expression is compiled, with the cast to make it one.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "${Text} * 2|'*' takes a number, a duration or a period as its 1st argument, but is given a string",
            "getYear(${Text})|getYear() takes a date or a datetime, but is given a string. Cast it, as in "
            + "toDateTime(x)",
            "${Text} > ${Number}|Can't compare a string and a long",
            "${Time} = P1D|Can't compare a datetime and a period",
            "${Flag} < true()|A value of type boolean has no order",
            // Text is refused with other values even when the type of another isn't known.
            "add('a', 1, ${Untyped})|'+' joins text only to text",
            "${Text} + 1 + ${Untyped}|'+' joins text only to text",
            "${Number} in (1, 'a')|Can't compare a long and a string"})
    void refused(final String expression, final String message) {
        assertThatThrownBy(() -> compile(expression))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    /// A field with no declared type isn't checked, and a cast makes a field the type it is used as.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "${Untyped} * 2",
            // Only what no value of a type can be used for is refused, so a double may be whole.
            "1d * 2.0",
            // What only some values of a type can't be used for is an error for the row.
            "1d * 2.5",
            "1 / 0",
            "${Real} * 1d",
            "getYear(sum(1d, ${Time}))",
            "getState('map', 'key') > 5",
            "${Text} + 'a' + ${Untyped}",
            "getYear(${Untyped})",
            "toLong(${Text}) * 2",
            "getYear(toDateTime(${Text}))",
            "${Number} > 1.5",
            "${Time} > datetime('2024-01-01T00:00:00Z')"})
    void notRefused(final String expression) throws ParseException {
        assertThat(compile(expression)).isNotNull();
    }

    /// The types are those of the fields that a data source declares, and a field it doesn't name has none.
    @Test
    void fieldTypesOfADataSource() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(List.of(QueryField.createText("Text"), QueryField.createDate("Time")));
        assertThat(fieldIndex.getType("Text")).isEqualTo(Type.STRING);
        assertThat(fieldIndex.getType("Time")).isEqualTo(Type.DATETIME);
        assertThat(fieldIndex.getType("Other")).isNull();
        fieldIndex.setFieldTypes(null);
        assertThat(fieldIndex.getType("Text")).isEqualTo(Type.STRING);
    }

    private static Expression compile(final String expression) throws ParseException {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldType("Text", FieldType.TEXT);
        fieldIndex.setFieldType("Number", FieldType.LONG);
        fieldIndex.setFieldType("Time", FieldType.DATE);
        fieldIndex.setFieldType("Flag", FieldType.BOOLEAN);
        fieldIndex.setFieldType("Real", FieldType.DOUBLE);
        return new ExpressionParser(new ParamFactory(Map.of()))
                .parse(new ExpressionContext(), fieldIndex, expression);
    }
}
