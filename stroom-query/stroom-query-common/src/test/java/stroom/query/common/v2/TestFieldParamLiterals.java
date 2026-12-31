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

package stroom.query.common.v2;

import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.Param;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.SearchRequest;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFieldParamLiterals {

    private static final List<QueryField> FIELDS = List.of(
            QueryField.createText("Feed"),
            QueryField.builder().fldName("Count").fldType(FieldType.LONG).build(),
            QueryField.builder().fldName("Score").fldType(FieldType.DOUBLE).build(),
            QueryField.builder().fldName("Amount").fldType(FieldType.DECIMAL).build(),
            QueryField.builder().fldName("Flag").fldType(FieldType.BOOLEAN).build(),
            QueryField.builder().fldName("EventTime").fldType(FieldType.DATE).build(),
            QueryField.builder().fldName("Day").fldType(FieldType.DAY).build(),
            QueryField.builder().fldName("Elapsed").fldType(FieldType.DURATION).build(),
            QueryField.builder().fldName("Ip").fldType(FieldType.IPV4_ADDRESS).build());
    private static final long REFERENCE_TIME = Instant.parse("2024-07-03T10:00:00Z").toEpochMilli();

    // A value that is a parameter alone is read as the type of its field, and written as StroomQL writes a value
    // of that type in a where.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "Feed      | 5                      | '5'",
            "Count     | 5                      | 5",
            "Count     | \" 5 \"                | 5",
            "Score     | 2.5                    | 2.5",
            "Score     | 3                      | 3.0",
            "Amount    | 0.10                   | 0.1",
            "Flag      | TRUE                   | true",
            "EventTime | 2024-07-01T09:00:00Z   | datetime('2024-07-01T09:00:00Z')",
            // A datetime with no offset is in the time zone of the search.
            "EventTime | 2024-07-01T09:00       | datetime('2024-07-01T08:00:00Z')",
            // And one can be relative, as a date term is.
            "EventTime | startOfDay() - P1D            | datetime('2024-07-01T23:00:00Z')",
            "EventTime | now() - 1d             | datetime('2024-07-02T10:00:00Z')",
            "Day       | 2024-07-01             | date('2024-07-01')",
            "Elapsed   | 90m                    | 1h30m",
            "Elapsed   | PT1H30M                | 1h30m",
            // There is no literal of an IP address, so it is text, as StroomQL writes one.
            "Ip        | 10.0.0.1               | '10.0.0.1'",
            // A field that the source doesn't declare is text, as a parameter that declares no type is.
            "Other     | 5                      | '5'"})
    void parameterAloneIsReadAsTheTypeOfItsField(final String field, final String value, final String literal) {
        assertThat(replaced(term(field, Condition.EQUALS, "${p}"), value).getLiteral()).isEqualTo(literal);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Count     | five",
            "Count     | 5.5",
            "Flag      | maybe",
            "EventTime | soon",
            "Elapsed   | an hour",
            "Elapsed   | 01:30:00",
            "Elapsed   | 1.5h",
            "Ip        | 10.0.0.256"})
    void parameterThatCantBeReadAsItsFieldsTypeIsRefused(final String field, final String value) {
        assertThatThrownBy(() -> replaced(term(field, Condition.EQUALS, "${p}"), value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("The value '" + value + "' of a parameter can't be read as")
                .hasMessageContaining("for the field '" + field + "'");
    }

    @Test
    void parameterOfInGivesEachOfItsValuesAsTheTypeOfItsField() {
        assertThat(replaced(term("Count", Condition.IN, "(${p}, 7)"), "1, 2").getLiteral()).isEqualTo("(1, 2, 7)");
    }

    // A datetime's value of in is split at the commas that aren't in brackets, as a date term's is.
    @Test
    void parameterOfInForADatetimeKeepsAFunctionWhole() {
        assertThat(replaced(term("EventTime", Condition.IN, "(${p})"),
                "floor(now(), P1D), 2024-01-01T00:00:00Z").getLiteral())
                .isEqualTo("(datetime('2024-07-02T23:00:00Z'), datetime('2024-01-01T00:00:00Z'))");
    }

    // A term that takes no parameters, as StroomQL writes one whose text has ${ in it, is kept as it is.
    @Test
    void termThatTakesNoParametersIsKept() {
        final ExpressionTerm term = term("Feed", Condition.EQUALS, "'${p}'").copy().takesParams(false).build();
        assertThat(replaced(term, "5")).isEqualTo(term);
    }

    // A parameter in text is joined to it as text, for a field of text only.
    @Test
    void parameterInTextIsJoinedToItForAFieldOfTextOnly() {
        assertThat(replaced(term("Feed", Condition.EQUALS, "'host-${p}'"), "5").getLiteral()).isEqualTo("'host-5'");
        assertThatThrownBy(() -> replaced(term("Count", Condition.EQUALS, "'1${p}'"), "5"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has a parameter in text, which is joined to it as text, so is only for a "
                                      + "field of text");
    }

    // The pattern of has is text, whatever the field.
    @Test
    void patternOfHasIsText() {
        assertThat(replaced(term("Count", Condition.HAS, "${p}"), "5").getLiteral()).isEqualTo("'5'");
    }

    // A term with no literal keeps its plain text, which is read as its field's type, as it always has been.
    @Test
    void untypedTermIsPlainText() {
        final ExpressionTerm term = ExpressionTerm.builder().field("Count").condition(Condition.EQUALS)
                .value("${p}").build();
        final ExpressionTerm replaced = replaced(term, "5");
        assertThat(replaced.hasLiteral()).isFalse();
        assertThat(replaced.getValue()).isEqualTo("5");
    }

    private static ExpressionTerm term(final String field, final Condition condition, final String literal) {
        return ExpressionTerm.builder().field(field).condition(condition).literal(literal).build();
    }

    private static ExpressionTerm replaced(final ExpressionTerm term, final String value) {
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder()
                .timeZone(UserTimeZone.fromId("Europe/London"))
                .referenceTime(REFERENCE_TIME)
                .build();
        final SearchRequest request = new SearchRequest(
                null,
                new QueryKey("test"),
                Query.builder()
                        .dataSource(new DocRef("Index", "index"))
                        .expression(ExpressionOperator.builder().addTerm(term).build())
                        .params(List.of(new Param("p", value)))
                        .build(),
                List.of(),
                dateTimeSettings,
                false);
        final SearchRequest result = ExpressionUtil.replaceExpressionParameters(request,
                new FieldParamLiterals(FIELDS, dateTimeSettings));
        return (ExpressionTerm) result.getQuery().getExpression().getChildren().getFirst();
    }
}
