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

package stroom.search.solr.search;

import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.WhereCheck;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ref.LeftOut;
import stroom.search.solr.shared.SolrIndexDoc;
import stroom.search.solr.shared.SolrIndexField;

import org.apache.solr.common.SolrDocument;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// Stroom's check of each Solr hit against every value of each of its fields.
class TestSolrSearchTaskHandler {

    private static final DocRef INDEX = DocRef.builder().type(SolrIndexDoc.TYPE).uuid("solr").name("solr").build();
    private static final String USER = "user";
    private static final String MESSAGE = "message";
    private static final Map<String, SolrIndexField> FIELDS = Map.of(
            USER, field(USER, FieldType.KEYWORD, "strings"),
            MESSAGE, field(MESSAGE, FieldType.TEXT, "text_general"));

    // A hit is kept if any value of a field passes a term, as Solr found it by any of them.
    @Test
    void aHitIsKeptIfAnyValuePasses() {
        final List<Val[]> rows = new ArrayList<>();
        final LongAdder hits = new LongAdder();
        final SolrSearchTaskHandler.Callback callback = callback(
                where(typed(MESSAGE, Condition.EQUALS, "'b'")), hits, rows, null);

        callback.streamSolrDocument(doc(MESSAGE, "a", "b"));
        callback.streamSolrDocument(doc(MESSAGE, "a", "b c"));

        assertThat(hits.sum()).isEqualTo(2);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()[1]).isEqualTo(ValString.create("a"));
    }

    // != keeps a hit only if none of a field's values is equal.
    @Test
    void notEqualsKeepsAHitWithNoValueEqual() {
        final List<Val[]> rows = new ArrayList<>();
        final SolrSearchTaskHandler.Callback callback = callback(
                where(typed(USER, Condition.NOT_EQUALS, "'a'")), new LongAdder(), rows, null);

        callback.streamSolrDocument(doc(USER, "b", "a"));
        callback.streamSolrDocument(doc(USER, "b", "c"));

        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()[0]).isEqualTo(ValString.create("b"));
    }

    // A hit whose fields have too many values to check is kept, and counted.
    @Test
    void aHitWithTooManyValuesIsKeptAndCounted() {
        final List<Val[]> rows = new ArrayList<>();
        final List<String> reasons = new ArrayList<>();
        final SolrSearchTaskHandler.Callback callback = callback(
                where(ExpressionCondition.builder().expression("user = 'z' and message = 'y'").build()),
                new LongAdder(),
                rows,
                new LeftOut((reason, example) -> reasons.add(reason)));
        final SolrDocument doc = new SolrDocument();
        for (int i = 0; i < 40; i++) {
            doc.addField(USER, "u" + i);
            doc.addField(MESSAGE, "m" + i);
        }

        callback.streamSolrDocument(doc);

        assertThat(rows).hasSize(1);
        assertThat(reasons).containsExactly(WhereCheck.TOO_MANY_VALUES);
    }

    // Every value of a field is given to the check as the row reads it.
    @Test
    void valuesOfGivesEveryValue() {
        final SolrDocument doc = new SolrDocument();
        doc.addField("f", 5L);
        doc.addField("f", 1.5D);
        doc.addField("f", new Date(1000L));
        doc.addField("f", "x");

        assertThat(SolrSearchTaskHandler.valuesOf(doc, "f", false)).containsExactly(
                ValLong.create(5L),
                ValDouble.create(1.5D),
                ValDateTime.ofStored(1000L),
                ValString.create("x"));
        assertThat(SolrSearchTaskHandler.valuesOf(doc, "missing", false)).isEmpty();
    }

    // A float is given as a float, which as a double would never equal the float it was written as.
    @Test
    void aFloatIsAFloat() {
        final SolrDocument doc = new SolrDocument();
        doc.addField("f", 1.1F);

        assertThat(SolrSearchTaskHandler.valuesOf(doc, "f", false)).containsExactly(ValFloat.create(1.1F));
    }

    // A Stroom date that Solr holds as milliseconds is given as a datetime.
    @Test
    void aDateHeldAsMillisecondsIsADatetime() {
        final SolrDocument doc = new SolrDocument();
        doc.addField("t", 1704067200000L);

        assertThat(SolrSearchTaskHandler.valuesOf(doc, "t", true)).containsExactly(
                ValDateTime.ofStored(1704067200000L));
        assertThat(SolrSearchTaskHandler.valuesOf(doc, "t", false)).containsExactly(ValLong.create(1704067200000L));
    }

    // Solr searches a where of only exact parts itself, so there is no check.
    @Test
    void noCheckForAnExactWhere() {
        assertThat(SolrSearchTaskHandler.createCheck(builder().plan(),
                where(typed(USER, Condition.EQUALS, "'a'")),
                coprocessors())).isEmpty();
    }

    private static SolrSearchTaskHandler.Callback callback(final ExpressionOperator where,
                                                           final LongAdder hits,
                                                           final List<Val[]> rows,
                                                           final LeftOut leftOut) {
        final WhereCheck check = SolrSearchTaskHandler.createCheck(builder().plan(), where, coprocessors())
                .orElseThrow();
        return new SolrSearchTaskHandler.Callback(
                hits,
                new String[]{USER, MESSAGE},
                Set.of(),
                rows::add,
                null,
                check,
                leftOut);
    }

    private static SearchExpressionQueryBuilder builder() {
        return new SearchExpressionQueryBuilder(
                INDEX,
                (key, name) -> FIELDS.get(name),
                mock(WordListProvider.class),
                1024,
                DateTimeSettings.builder().build());
    }

    private static Coprocessors coprocessors() {
        final Coprocessors coprocessors = mock(Coprocessors.class);
        when(coprocessors.getExpressionContext()).thenReturn(ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder().build())
                .build());
        return coprocessors;
    }

    private static SolrDocument doc(final String field, final String... values) {
        final SolrDocument doc = new SolrDocument();
        for (final String value : values) {
            doc.addField(field, value);
        }
        return doc;
    }

    private static SolrIndexField field(final String name, final FieldType type, final String nativeType) {
        return SolrIndexField.builder().fldName(name).fldType(type).nativeType(nativeType).stored(true).build();
    }

    private static ExpressionTerm typed(final String field, final Condition condition, final String literal) {
        return ExpressionTerm.builder().field(field).condition(condition).literal(literal).build();
    }

    private static ExpressionOperator where(final ExpressionItem item) {
        return ExpressionOperator.builder().op(Op.AND).addItem(item).build();
    }
}
