/*
 * Copyright 2020 Crown Copyright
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

package stroom.index.lucene;

import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.dictionary.shared.WordList;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.MockIndexFieldCache;

import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.memory.MemoryIndex;
import org.apache.lucene.search.Query;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

public class TestSearchExpressionQueryBuilder {

    @Test
    public void testDictionaryAlphaNumeric() {
        test(AnalyzerType.ALPHA_NUMERIC);
    }

    @Test
    public void testDictionaryKeyword() {
        test(AnalyzerType.KEYWORD);
    }

    private void test(final AnalyzerType analyzerType) {
//        final DocRef dictionaryRef = dictionaryStore.createDocument("test");
//        DictionaryDoc dictionaryDoc = dictionaryStore.readDocument(dictionaryRef);
//        dictionaryDoc.setData("1\n2\n3\n4");
//        dictionaryDoc = dictionaryStore.writeDocument(dictionaryDoc);

        final DocRef dictionaryRef = new DocRef(DictionaryDoc.TYPE, "test", "test");

        final WordListProvider wordListProvider = new WordListProvider() {
            @Override
            public List<DocRef> findByName(final String name) {
                return List.of(dictionaryRef);
            }

            @Override
            public Optional<DocRef> findByUuid(final String uuid) {
                return Optional.empty();
            }

            @Override
            public String getCombinedData(final DocRef dictionaryRef) {
                return null;
            }

            @Override
            public String[] getWords(final DocRef dictionaryRef) {
                return "1\n2\n3\n4".split("\n");
            }

            @Override
            public WordList getCombinedWordList(final DocRef dictionaryRef) {
                return WordList.builder(true)
                        .addWord("1", dictionaryRef)
                        .addWord("2", dictionaryRef)
                        .addWord("3", dictionaryRef)
                        .addWord("4", dictionaryRef)
                        .build();
            }
        };

        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put("test", LuceneIndexField.createField("test", analyzerType));

        final SearchExpressionQueryBuilder searchExpressionQueryBuilder = new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                wordListProvider,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                null);

        final ExpressionOperator expressionOperator = ExpressionOperator.builder()
                .addDocRefTerm(
                        "test",
                        ExpressionTerm.Condition.IN_DICTIONARY,
                        dictionaryRef)
                .build();
        final SearchExpressionQueryBuilder.SearchExpressionQuery query1 = searchExpressionQueryBuilder.buildQuery(
                expressionOperator);
        System.out.println(query1.toString());

//        dictionaryDoc.setData("1\r\n2\r\n3\r\n4\r\n");
//        dictionaryDoc = dictionaryStore.writeDocument(dictionaryDoc);

        final SearchExpressionQueryBuilder.SearchExpressionQuery query2 = searchExpressionQueryBuilder.buildQuery(
                expressionOperator);
        System.out.println(query2.toString());

        assertThat(query2.getQuery()).isEqualTo(query1.getQuery());
    }

    // Every double below a value is found, the negative ones too, as the lowest double isn't Double.MIN_VALUE.
    @Test
    void lessThanFindsNegativeDoubles() {
        final String query = build(LuceneIndexField.builder().fldName("Size").fldType(FieldType.DOUBLE).build(),
                ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("Size")
                                .condition(Condition.LESS_THAN)
                                .literal("0")
                                .build())
                        .build());

        assertThat(query).contains("-Infinity");
    }

    // Not of an or, which is a query of only negated clauses, is given every row to take them from, as Lucene finds
    // nothing for such a query.
    @Test
    void notOfAnOrFindsTheRowsOfNeither() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.KEYWORD),
                ExpressionOperator.builder()
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addOperator(ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(ExpressionTerm.equals("Name", "a"))
                                        .addTerm(ExpressionTerm.equals("Name", "b"))
                                        .build())
                                .build())
                        .build());

        assertThat(query).contains("*:*");
    }

    // A typed = on an analysed field is narrowed by the words of its text, which Stroom then checks.
    @Test
    void typedEqualsOnAnAnalysedFieldIsSearchedByItsWords() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC),
                ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("Name")
                                .condition(Condition.EQUALS)
                                .literal("'apple pie'")
                                .build())
                        .build());

        assertThat(query).contains("apple").contains("pie");
    }

    // A typed != on an analysed field can't be searched by the index, as not of the rows with a word is fewer rows
    // than the right ones, so every row is found for Stroom to check.
    @Test
    void typedNotEqualsOnAnAnalysedFieldIsLeftToStroom() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC),
                ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("Name")
                                .condition(Condition.NOT_EQUALS)
                                .literal("'apple'")
                                .build())
                        .build());

        assertThat(query).isEqualTo("*:*");
    }

    // Not of several children is none of them, with a child that is a not unwrapped, as not of not X is X, and a
    // child that is an and negated whole.
    @Test
    void notOfSeveralChildrenIsNoneOfThem() {
        final LuceneIndexField field = LuceneIndexField.createField("Name", AnalyzerType.KEYWORD);
        // Not (not a, b) is a and not b.
        final ExpressionOperator notOfNot = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addTerm(ExpressionTerm.equals("Name", "a"))
                                .build())
                        .addTerm(ExpressionTerm.equals("Name", "b"))
                        .build())
                .build();
        assertThat(matches(field, notOfNot, "a")).isTrue();
        assertThat(matches(field, notOfNot, "b")).isFalse();
        assertThat(matches(field, notOfNot, "c")).isFalse();

        // Not (a and b, c) leaves out a only with b, and c.
        final ExpressionOperator notOfAnd = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addOperator(ExpressionOperator.builder()
                                .addTerm(ExpressionTerm.equals("Name", "a"))
                                .addTerm(ExpressionTerm.equals("Name", "b"))
                                .build())
                        .addTerm(ExpressionTerm.equals("Name", "c"))
                        .build())
                .build();
        assertThat(matches(field, notOfAnd, "a")).isTrue();
        assertThat(matches(field, notOfAnd, "a", "b")).isFalse();
        assertThat(matches(field, notOfAnd, "c")).isFalse();
        assertThat(matches(field, notOfAnd, "d")).isTrue();
    }

    // Whether a document with the given values of a field matches a where.
    private static boolean matches(final LuceneIndexField field,
                                   final ExpressionOperator where,
                                   final String... values) {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(field.getFldName(), field);
        final Query query = new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                null,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                null)
                .buildQuery(where)
                .getQuery();
        final MemoryIndex memoryIndex = new MemoryIndex();
        for (final String value : values) {
            memoryIndex.addField(new StringField(field.getFldName(), value, Store.NO), new KeywordAnalyzer());
        }
        return memoryIndex.search(query) > 0;
    }

    // The query that a where is searched by, of an index with one field.
    private static String build(final LuceneIndexField field, final ExpressionOperator where) {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(field.getFldName(), field);
        return new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                null,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                null)
                .buildQuery(where)
                .getQuery()
                .toString();
    }
}
