/*
 * Copyright 2016 Crown Copyright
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

package stroom.util.client;

import stroom.query.api.Param;
import stroom.query.api.ParamUtil;
import stroom.query.api.ParamValues;
import stroom.query.api.ParamValuesImpl;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestParamUtil {

    @Test
    void testSimpleParse() {
        final List<Param> list = ParamUtil.parse("param1=value1");
        final Param param = list.iterator().next();
        assertThat(param.getKey()).isEqualTo("param1");
        assertThat(param.getValue()).isEqualTo("value1");
    }

    @Test
    void testComplexParse() {
        testKV("k1=v1", "k1", "v1");
        testKV("k1=v1 key2=value\"\"2 key3=value\"\"3", "k1", "v1", "key2", "value\"2", "key3", "value\"3");
        testKV("k1=v1 key2=\"quoted string\" key3=value\"\"3", "k1", "v1", "key2", "quoted string", "key3", "value\"3");
        testKV("k1=v1 key2=\"quoted \"\" string\" key3=value\"\"3",
                "k1",
                "v1",
                "key2",
                "quoted \" string",
                "key3",
                "value\"3");
        testKV("k1=v1 key2=\"quoted = string\" key3=value\"\"3",
                "k1",
                "v1",
                "key2",
                "quoted = string",
                "key3",
                "value\"3");
        testKV("k1=v1 key2=escaped \\= string key3=value\"\"3",
                "k1",
                "v1",
                "key2",
                "escaped = string",
                "key3",
                "value\"3");
    }

    @Test
    void testReplacement() {
        ParamValues paramValues = new ParamValuesImpl(getMap("key1=value1"));
        String result = ParamUtil.replaceParameters("this is ${key1}", paramValues);
        assertThat(result).isEqualTo("this is value1");

        paramValues = new ParamValuesImpl(getMap("key1=value1 key2=value2"));
        result = ParamUtil.replaceParameters("this is $${key1} ${key2}", paramValues);
        assertThat(result).isEqualTo("this is $value1 value2");

        result = ParamUtil.replaceParameters("this is $$${key1} ${key2}", paramValues);
        assertThat(result).isEqualTo("this is $$value1 value2");

        result = ParamUtil.replaceParameters("this is $$$${key1} ${key2}", paramValues);
        assertThat(result).isEqualTo("this is $$$value1 value2");

        result = ParamUtil.replaceParameters("this is \"${key1}\" ${key2}", paramValues);
        assertThat(result).isEqualTo("this is \"${key1}\" value2");

        paramValues = new ParamValuesImpl(getMap("user=\"user1 user2\""));
        result = ParamUtil.replaceParameters("${user}", paramValues);
        assertThat(result).isEqualTo("'user1 user2'");
    }

    @Test
    void queryParametersAreWrittenAsParam() {
        final ParamValues paramValues = new ParamValuesImpl(getMap("feed=TEST-FEED user=\"user1 user2\""));
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = ${feed} and UserId = ${user} select ${Event Time}", paramValues, used);

        // A parameter with no value is a field.
        assertThat(result).isEqualTo(
                "where Feed = param('feed') and UserId = param('user') select ${Event Time}");
        assertThat(used).containsExactlyInAnyOrderEntriesOf(Map.of("feed", "TEST-FEED", "user", "user1 user2"));
    }

    @Test
    void queryParameterWithNoValueIsGivenItsDefault() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = ${feed:-EVENTS}", new ParamValuesImpl(Map.of()), used);

        assertThat(result).isEqualTo("where Feed = 'EVENTS'");
        assertThat(used).isEmpty();
    }

    @Test
    void eachUseOfAParameterHasItsOwnDefault() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = ${feed:-A} or Source = ${feed:-B}", new ParamValuesImpl(Map.of()), used);

        assertThat(result).isEqualTo("where Feed = 'A' or Source = 'B'");
    }

    @Test
    void aValueOverridesEachDefault() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = ${feed:-A} or Source = ${feed:-B}", new ParamValuesImpl(Map.of("feed", "C")), used);

        assertThat(result).isEqualTo("where Feed = param('feed') or Source = param('feed')");
        assertThat(used).containsExactlyEntriesOf(Map.of("feed", "C"));
    }

    @Test
    void aDefaultIsEscaped() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = ${feed:-a\tb}", new ParamValuesImpl(Map.of()), used);

        assertThat(result).isEqualTo("where Feed = 'a\\tb'");
    }

    @Test
    void aParameterWithAValueIsAValueWhereAFieldOfItsNameIsMeant() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "select ${Group}", new ParamValuesImpl(Map.of("Group", "G")), used);

        assertThat(result).isEqualTo("select param('Group')");
    }

    @Test
    void queryParameterInQuotesIsText() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = '${feed}'", new ParamValuesImpl(getMap("feed=X")), used);

        assertThat(result).isEqualTo("where Feed = '${feed}'");
        assertThat(used).isEmpty();
    }

    @Test
    void queryParameterNameWithABackslashIsEscaped() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = ${a\\b}", new ParamValuesImpl(Map.of("a\\b", "X")), used);

        assertThat(result).isEqualTo("where Feed = param('a\\\\b')");
    }

    @Test
    void queryParameterNameWithATabIsEscaped() {
        final Map<String, String> used = new HashMap<>();
        final String result = ParamUtil.replaceQueryParameters(
                "where Feed = ${a\tb}", new ParamValuesImpl(Map.of("a\tb", "X")), used);

        assertThat(result).isEqualTo("where Feed = param('a\\tb')");
    }

    @Test
    void withValuesReplacesAndAdds() {
        final List<Param> params = List.of(new Param("a", "1"), new Param("b", "2"));

        assertThat(ParamUtil.withValues(params, Map.of("b", "3", "c", "4")))
                .containsExactly(new Param("a", "1"), new Param("b", "3"), new Param("c", "4"));
        assertThat(ParamUtil.withValues(null, Map.of()))
                .isEmpty();
    }

    @Test
    void testGetKeys() {
        List<String> result = ParamUtil.getKeys("this is ${key1}");
        assertThat(result).containsAll(List.of("key1"));

        result = ParamUtil.getKeys("this is $${key1} ${key2}");
        assertThat(result).containsAll(List.of("key2"));

        result = ParamUtil.getKeys("this is $$${key1} ${key2}");
        assertThat(result).containsAll(List.of("key1", "key2"));

        result = ParamUtil.getKeys("this is $$$${key1} ${key2}");
        assertThat(result).containsAll(List.of("key2"));

        result = ParamUtil.getKeys("this is $$$$${key1} ${key2}");
        assertThat(result).containsAll(List.of("key1", "key2"));

        result = ParamUtil.getKeys("$this is $$$$${key1} ${key2}");
        assertThat(result).containsAll(List.of("key1", "key2"));

        result = ParamUtil.getKeys("${user}");
        assertThat(result).containsAll(List.of("user"));
    }

    private Map<String, String> getMap(final String input) {
        final List<Param> list = ParamUtil.parse(input);
        return ParamUtil.createParamMap(list);
    }

    private void testKV(final String text, final String... expectedParams) {
        final Map<String, String> map = getMap(text);

        assertThat(expectedParams.length > 0).isTrue();
        assertThat(expectedParams.length % 2 == 0).isTrue();
        assertThat(map.size()).isEqualTo(expectedParams.length / 2);

        for (int i = 0; i < expectedParams.length; i += 2) {
            final String key = expectedParams[i];
            final String value = expectedParams[i + 1];
            assertThat(map.get(key)).isEqualTo(value);
        }
    }

    // In an expression, such as a table's column, a value is what StroomQL would read it as, so that text such as
    // prod is not read as the name of a field.
    @Test
    void expressionParametersAreWrittenAsLiterals() {
        final ParamValues paramValues = new ParamValuesImpl(getMap("env=prod n=3 user=\"user1 user2\""));

        assertThat(ParamUtil.replaceExpressionParameters("${env}", paramValues)).isEqualTo("'prod'");
        assertThat(ParamUtil.replaceExpressionParameters("${n} * 2", paramValues)).isEqualTo("3 * 2");
        assertThat(ParamUtil.replaceExpressionParameters("concat(${user}, ${missing:-a b})", paramValues))
                .isEqualTo("concat('user1 user2', 'a b')");
        // A parameter with no value, as one that names a field, is kept.
        assertThat(ParamUtil.replaceExpressionParameters("${EventTime}", paramValues)).isEqualTo("${EventTime}");
    }
}
