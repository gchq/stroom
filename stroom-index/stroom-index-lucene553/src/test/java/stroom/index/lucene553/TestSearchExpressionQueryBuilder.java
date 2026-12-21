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

package stroom.index.lucene553;

import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.dictionary.shared.WordList;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.search.impl.SearchException;

import org.apache.lucene553.analysis.core.KeywordAnalyzer;
import org.apache.lucene553.document.Document;
import org.apache.lucene553.document.Field.Store;
import org.apache.lucene553.document.StringField;
import org.apache.lucene553.index.DirectoryReader;
import org.apache.lucene553.index.IndexReader;
import org.apache.lucene553.index.IndexWriter;
import org.apache.lucene553.index.IndexWriterConfig;
import org.apache.lucene553.search.IndexSearcher;
import org.apache.lucene553.search.Query;
import org.apache.lucene553.search.ScoreDoc;
import org.apache.lucene553.store.Directory;
import org.apache.lucene553.store.RAMDirectory;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestSearchExpressionQueryBuilder {

    private static final String FEED_FIELD = "feed";
    private static final String ID_FIELD = "id";
    // Each row's feed is the first letter of its id.
    private static final List<String> ROWS = List.of("x1", "x2", "x3", "y1", "y2");

    @Test
    void testNotInsideNotFindsTheInnerRows() throws IOException {
        // NOT (NOT feed = x)
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .build())
                .build();

        assertThat(search(expression))
                .containsExactlyInAnyOrder("x1", "x2", "x3");
    }

    @Test
    void testOrOfNotsFindsRowsThatMeetEither() throws IOException {
        // NOT feed = x OR NOT feed = y, which every row meets.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.OR)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "y")
                        .build())
                .build();

        assertThat(search(expression))
                .containsExactlyInAnyOrder("x1", "x2", "x3", "y1", "y2");
    }

    @Test
    void testNotOfSeveralChildrenExcludesOnlyRowsThatMeetOne() throws IOException {
        // NOT (feed = x AND feed = y, feed = z): no row is in both x and y, and none is in z.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addTerm(FEED_FIELD, Condition.EQUALS, "y")
                        .build())
                .addTerm(FEED_FIELD, Condition.EQUALS, "z")
                .build();

        assertThat(search(expression))
                .containsExactlyInAnyOrder("x1", "x2", "x3", "y1", "y2");
    }

    /// Searches a small in-memory index of [#ROWS] and returns the ids of the rows that match.
    private List<String> search(final ExpressionOperator expression) throws IOException {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(FEED_FIELD, LuceneIndexField.createField(FEED_FIELD, AnalyzerType.KEYWORD));
        final Query query = new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                null,
                1024,
                DateTimeSettings.builder().build())
                .buildQuery(expression)
                .getQuery();

        try (final Directory directory = new RAMDirectory()) {
            try (final IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(new KeywordAnalyzer()))) {
                for (final String id : ROWS) {
                    final Document document = new Document();
                    document.add(new StringField(ID_FIELD, id, Store.YES));
                    document.add(new StringField(FEED_FIELD, id.substring(0, 1), Store.NO));
                    writer.addDocument(document);
                }
            }
            try (final IndexReader reader = DirectoryReader.open(directory)) {
                final IndexSearcher searcher = new IndexSearcher(reader);
                final List<String> ids = new ArrayList<>();
                for (final ScoreDoc scoreDoc : searcher.search(query, ROWS.size()).scoreDocs) {
                    ids.add(searcher.doc(scoreDoc.doc).get(ID_FIELD));
                }
                return ids;
            }
        }
    }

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
                1024,
                DateTimeSettings.builder().build());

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

        assertThat(query).contains("[* TO 0.0}");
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

    // A condition item, as StroomQL makes of `has`, is left to Stroom's check, so the index finds every row for it and
    // searches the rest, rather than refusing the search.
    @Test
    void conditionItemIsLeftToStroom() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.KEYWORD),
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder()
                                .expression("Name has 'fox'")
                                .fields(List.of("Name"))
                                .build())
                        .addTerm(ExpressionTerm.equals("Name", "a"))
                        .build());

        assertThat(query).isEqualTo("Name:a");
    }

    // Not of not a and b unwraps the inner not, as not of not X is X, rather than negating every row.
    @Test
    void notOfANotAndATermIsTheTermsOfTheInnerNotLessTheOther() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.KEYWORD),
                ExpressionOperator.builder()
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addOperator(ExpressionOperator.builder()
                                        .op(Op.NOT)
                                        .addTerm(ExpressionTerm.equals("Name", "a"))
                                        .build())
                                .addTerm(ExpressionTerm.equals("Name", "b"))
                                .build())
                        .build());

        assertThat(query).isEqualTo("+Name:a -Name:b");
    }

    // The query that a where is searched by, of an index with one field.
    private static String build(final LuceneIndexField field, final ExpressionOperator where) {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(field.getFldName(), field);
        return new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                null,
                1024,
                DateTimeSettings.builder().build())
                .buildQuery(where)
                .getQuery()
                .toString();
    }

    // Has of an analysed field is the index's own search: every word that the analyser makes, and each phrase at
    // its positions.
    @Test
    void hasFindsEachWordAndEachPhrase() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC, false, false,
                        true, true),
                hasWhere("Name", Condition.HAS, "'Failed \"user login\"'"));

        assertThat(query).isEqualTo("+Name:failed +Name:\"user login\"");
    }

    // A field without positions of words finds each word of a phrase, which Stroom checks.
    @Test
    void hasOfAPhraseWithoutPositionsFindsEachWord() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC),
                hasWhere("Name", Condition.HAS, "'\"user login\"'"));

        assertThat(query).isEqualTo("+Name:user +Name:login");
    }

    // A word that the analyser drops is left out, but a pattern of which it keeps none is refused.
    @Test
    void hasLeavesOutWordsTheAnalyserDropsAndRefusesAPatternOfNone() {
        final LuceneIndexField field = LuceneIndexField.createField("Name", AnalyzerType.ALPHA);

        assertThat(build(field, hasWhere("Name", Condition.HAS, "'error 10'"))).isEqualTo("+Name:error");
        assertThatThrownBy(() -> build(field, hasWhere("Name", Condition.HAS, "'10 20'")))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("keeps no word of the pattern '10 20'");
    }

    // A keyword field has has checked by Stroom, so every row is found.
    // Stroom's check of has of an analysed field finds what the index does: the words of the analyser, each phrase
    // at the positions of its words, and with has_cs, has's own words with their case too.
    @Test
    void hasTestFindsTheAnalysersWords() {
        final LuceneIndexField words = LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC);
        final Predicate<String> fox = SearchExpressionQueryBuilder.hasTest(hasTerm(Condition.HAS, "'fox'"),
                LuceneIndexField.createField("Name", AnalyzerType.WHITESPACE));
        final Predicate<String> phrase = SearchExpressionQueryBuilder.hasTest(
                hasTerm(Condition.HAS, "'jumps \"quick brown fox\"'"), words);
        final Predicate<String> stopped = SearchExpressionQueryBuilder.hasTest(
                hasTerm(Condition.HAS, "'\"fox in the box\"'"),
                LuceneIndexField.createField("Name", AnalyzerType.STOP));
        final Predicate<String> cased = SearchExpressionQueryBuilder.hasTest(
                hasTerm(Condition.HAS_CASE_SENSITIVE, "'Fox'"), words);

        assertThat(fox.test("a fox jumps")).isTrue();
        assertThat(fox.test("a fox, jumps")).isFalse();
        assertThat(phrase.test("The quick brown fox jumps")).isTrue();
        assertThat(phrase.test("The brown quick fox jumps")).isFalse();
        assertThat(stopped.test("a fox on a box")).isTrue();
        assertThat(stopped.test("a fox box")).isFalse();
        assertThat(cased.test("a Fox")).isTrue();
        assertThat(cased.test("a fox")).isFalse();
        assertThatThrownBy(() -> SearchExpressionQueryBuilder.hasTest(hasTerm(Condition.HAS, "'10 20'"),
                LuceneIndexField.createField("Name", AnalyzerType.ALPHA)))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("keeps no word of the pattern '10 20'");
    }

    @Test
    void hasOfAKeywordFieldIsLeftToStroom() {
        assertThat(build(LuceneIndexField.createField("Name", AnalyzerType.KEYWORD),
                hasWhere("Name", Condition.HAS, "'apple'"))).isEqualTo("*:*");
    }

    // Options of has are only Elasticsearch's.
    @Test
    void hasWithOptionsIsRefused() {
        final ExpressionOperator where = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Name")
                        .condition(Condition.HAS)
                        .literal("'apple'")
                        .options(Map.of("fuzziness", "AUTO"))
                        .build())
                .build();

        assertThatThrownBy(() -> build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC), where))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("has no options of has");
    }

    private static ExpressionTerm hasTerm(final Condition condition, final String literal) {
        return ExpressionTerm.builder().field("Name").condition(condition).literal(literal).build();
    }

    private static ExpressionOperator hasWhere(final String field, final Condition condition, final String literal) {
        return ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(field).condition(condition).literal(literal).build())
                .build();
    }
}
