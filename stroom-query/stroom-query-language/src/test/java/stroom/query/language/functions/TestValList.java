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

import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValList {

    private static final Supplier<ZoneId> UTC = () -> ZoneOffset.UTC;

    @Test
    void isShownWithTextInQuotes() {
        final ValList list = strings("a", null, "it's");

        assertThat(list.toString()).isEqualTo("['a', null, 'it\\'s']");
        assertThat(ValList.create(Type.LONG, List.of(ValLong.create(1), ValLong.create(2))).toString())
                .isEqualTo("[1, 2]");
        assertThat(ValList.create(Type.STRING, List.of()).toString()).isEqualTo("[]");
    }

    @Test
    void numbersOfOneKindAreOneType() {
        final ValList list = ValList.create(Type.INTEGER, List.of(ValInteger.create(1), ValLong.create(2)));

        assertThat(list.getElementType()).isEqualTo(Type.LONG);
    }

    @Test
    void valueOfAnotherTypeIsRefused() {
        assertThatThrownBy(() -> ValList.create(Type.LONG, List.of(ValString.create("a"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("A list of long can't hold a string");
    }

    @Test
    void errorIsRefused() {
        assertThatThrownBy(() -> ValList.ofAny(List.of(ValErr.create("bad"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listsAreEqualValueByValueWithNullsInTheSamePlaces() {
        assertThat(Compare.equal(strings("a", null), strings("a", null), UTC)).isEqualTo(ValBoolean.TRUE);
        assertThat(Compare.equal(strings("a", null), strings(null, "a"), UTC)).isEqualTo(ValBoolean.FALSE);
        assertThat(Compare.equal(strings("a"), strings("a", "b"), UTC)).isEqualTo(ValBoolean.FALSE);
        assertThat(Compare.equal(
                ValList.create(Type.LONG, List.of(ValLong.create(5))),
                ValList.create(Type.DOUBLE, List.of(ValDouble.create(5.0))),
                UTC)).isEqualTo(ValBoolean.TRUE);
    }

    @Test
    void listsOfAnyWithValuesOfTwoKindsAreNotEqual() {
        assertThat(Compare.equal(
                ValList.ofAny(List.of(ValString.create("5"))),
                ValList.ofAny(List.of(ValLong.create(5))),
                UTC)).isEqualTo(ValBoolean.FALSE);
    }

    @Test
    void listHasNoOrder() {
        assertThat(StaticTypes.comparisonRefusal(Type.LIST, Type.LIST, true)).contains("A list has no order");
        assertThat(StaticTypes.comparisonRefusal(Type.LIST, Type.LIST, false)).isNull();
        assertThat(StaticTypes.comparisonRefusal(Type.LIST, Type.STRING, false)).contains("Can't compare");
    }

    @Test
    void rowsAreSortedByTheValuesOfTheirLists() {
        final List<Val> lists = new ArrayList<>(List.of(strings("b"), strings("a", "b"), strings("a")));

        lists.sort(lists.getFirst().getDefaultComparator(true));

        assertThat(lists).containsExactly(strings("a"), strings("a", "b"), strings("b"));
    }

    @Test
    void listOfOneValueIsCastToTheTypeOfItsValues() {
        final ValList one = ValList.create(Type.LONG, List.of(ValLong.create(7)));
        final ValList two = ValList.create(Type.LONG, List.of(ValLong.create(7), ValLong.create(8)));

        assertThat(Casts.toLong(one)).isEqualTo(ValLong.create(7));
        assertThat(Casts.toDouble(one)).isInstanceOf(ValErr.class);
        assertThat(Casts.toLong(two)).isEqualTo(ValNull.INSTANCE);
    }

    @Test
    void listOfTextIsNotCastToTheTypeOfItsValues() {
        assertThat(Casts.toLong(strings("5")))
                .isInstanceOf(ValErr.class)
                .extracting(Val::toString)
                .asString()
                .contains("x[0]");
        assertThat(Casts.toText(strings("a"))).isEqualTo(ValString.create("['a']"));
    }

    @Test
    void listOfAnyIsCastToNull() {
        // A list of any has values of more than one kind, or none, so has no one value to cast
        assertThat(Casts.toLong(ValList.ofAny(List.of(ValLong.create(5), ValString.create("a")))))
                .isEqualTo(ValNull.INSTANCE);
        assertThat(Casts.toLong(ValList.ofAny(List.of()))).isEqualTo(ValNull.INSTANCE);
        assertThat(Casts.toLong(ValList.ofAny(List.of(ValDecimal.create(new BigDecimal("5.5"))))))
                .isInstanceOf(ValErr.class);
    }

    @Test
    void typeOfValuesComesFromTheValues() {
        assertThat(ValList.ofAny(List.of(ValString.create("a"), ValNull.INSTANCE)).getElementType())
                .isEqualTo(Type.STRING);
        assertThat(ValList.ofAny(List.of(ValString.create("a"), ValLong.create(1))).getElementType()).isNull();
        assertThat(ValList.create(Type.STRING, List.of()).getElementType()).isNull();
        assertThat(ValList.ofAny(List.of(ValLong.create(1))))
                .isEqualTo(ValList.create(Type.LONG, List.of(ValLong.create(1))));
    }

    @Test
    void numbersAreHeldAsTheirKind() {
        final ValList list = ValList.create(Type.LONG, List.of(ValInteger.create(1), ValShort.create((short) 2)));

        assertThat(list).isEqualTo(ValList.create(Type.LONG, List.of(ValLong.create(1), ValLong.create(2))));
        assertThat(ValList.ofAny(List.of(ValFloat.create(0.1F))).getValues())
                .containsExactly(ValDouble.create(0.1));
    }

    @Test
    void jsonAndXmlInAListAreTheSameWhereTheirTextIs() {
        final ValList list = ValList.ofAny(List.of(ValJson.parse("{\"a\":1}")));

        assertThat(Compare.equal(list, ValList.ofAny(List.of(ValJson.parse("{ \"a\" : 1 }"))), UTC))
                .isEqualTo(ValBoolean.TRUE);
        assertThat(Compare.equal(list, ValList.ofAny(List.of(ValJson.parse("{\"a\":2}"))), UTC))
                .isEqualTo(ValBoolean.FALSE);
    }

    @Test
    void jsonInAListIsShownAsItsJsonText() {
        assertThat(ValList.ofAny(List.of(ValJson.parse("\"5\""))).toString()).isEqualTo("[\"5\"]");
    }

    @Test
    void integerAndFloatCastsKeepTheAdviceForAList() {
        assertThat(Casts.toInteger(strings("5")).toString()).contains("x[0]");
        assertThat(Casts.toFloat(strings("5")).toString()).contains("x[0]");
    }

    @Test
    void listIsWrittenAsALiteral() {
        final StringBuilder sb = new StringBuilder();
        ValList.create(Type.STRING, List.of(ValString.create("a"), ValString.create("b"))).appendString(sb);

        assertThat(sb.toString()).isEqualTo("['a', 'b']");
    }

    private static ValList strings(final String... values) {
        final List<Val> vals = new ArrayList<>();
        for (final String value : values) {
            vals.add(value == null
                    ? ValNull.INSTANCE
                    : ValString.create(value));
        }
        return ValList.create(Type.STRING, vals);
    }
}
