/*
 * Copyright 2016-2025 Crown Copyright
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
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.common.v2.MockIndexFieldCache;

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
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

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
}
