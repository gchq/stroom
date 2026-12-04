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

package stroom.ai.impl.tools.query;

import stroom.config.global.api.GlobalConfigReader;
import stroom.config.global.shared.ConfigProperty;
import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.dictionary.shared.WordList;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.security.api.SecurityContext;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/// A query whose `in dictionary` condition on a Lucene index has more words than Stroom's
/// maxBooleanClauseCount is refused before it runs; Elasticsearch and other data sources are not.
class TestLuceneClauseLimit {

    private static final DocRef LUCENE = new DocRef("Index", "l", "Windows events");
    private static final DocRef ELASTIC = new DocRef("ElasticIndex", "e", "web");
    private static final DocRef VIEW = new DocRef("View", "v", "A view");
    private static final DocRef HOSTS = new DocRef(DictionaryDoc.TYPE, "d", "Hosts");
    private static final DocRef FEW = new DocRef(DictionaryDoc.TYPE, "f", "Few");

    @Test
    void aDictionaryOverTheLimitOnALuceneIndexIsRefusedNamingItsCountTheLimitAndTheWaysRound() {
        final Optional<String> refusal = LuceneClauseLimit.refusal(List.of(new StroomQlSources.Source(LUCENE,
                        inDictionary("Host", HOSTS), false)),
                words(Map.of(HOSTS, 1025)), 1024);

        assertThat(refusal).hasValueSatisfying(text -> assertThat(text)
                .startsWith(LuceneClauseLimit.REFUSAL + "Host in dictionary \"Hosts\": the dictionary has 1025 words")
                .contains("over the 1024 clauses", "stroom.search.maxBooleanClauseCount",
                        "the query's other conditions share the limit", "finds nothing, without an error",
                        "group the data source by the field",
                        "table tool", "keep: unmatched", "an administrator can raise"));
    }

    @Test
    void aDictionaryAtTheLimitOrUnreadableOrOnAnotherBackendIsNotRefused() {
        assertThat(LuceneClauseLimit.refusal(List.of(new StroomQlSources.Source(LUCENE, inDictionary("Host", HOSTS),
                false)), words(Map.of(HOSTS, 1024)), 1024)).isEmpty();
        // Unreadable: Stroom gives its own error when it runs.
        assertThat(LuceneClauseLimit.refusal(List.of(new StroomQlSources.Source(LUCENE, inDictionary("Host", HOSTS),
                false)), dictionary -> null, 1024)).isEmpty();
        // Elasticsearch takes the words in chunks; a view or other source isn't a Lucene search.
        assertThat(LuceneClauseLimit.refusal(List.of(
                new StroomQlSources.Source(ELASTIC, inDictionary("Host", HOSTS), false),
                new StroomQlSources.Source(VIEW, inDictionary("Host", HOSTS), false)),
                words(Map.of(HOSTS, 100_000)), 1024)).isEmpty();
        // No conditions at all.
        assertThat(LuceneClauseLimit.refusal(List.of(new StroomQlSources.Source(LUCENE, null, false)),
                words(Map.of()), 1024)).isEmpty();
        assertThat(LuceneClauseLimit.refusal(null, words(Map.of()), 1024)).isEmpty();
    }

    @Test
    void aNestedOrJoinedDictionaryIsFoundAndADisabledOneIsNot() {
        final ExpressionOperator nested = ExpressionOperator.builder()
                .addTerm("EventTime", Condition.GREATER_THAN, "day()")
                .addOperator(ExpressionOperator.builder().op(Op.NOT)
                        .addTerm(ExpressionTerm.builder().field("User").condition(Condition.IN_DICTIONARY)
                                .docRef(HOSTS).build())
                        .build())
                .addTerm(ExpressionTerm.builder().field("Other").condition(Condition.IN_DICTIONARY).docRef(HOSTS)
                        .enabled(false).build())
                .build();
        final Optional<String> refusal = LuceneClauseLimit.refusal(List.of(
                new StroomQlSources.Source(VIEW, null, false),
                new StroomQlSources.Source(LUCENE, nested, true)), words(Map.of(HOSTS, 5000)), 1024);

        assertThat(refusal).hasValueSatisfying(text -> assertThat(text)
                .contains("User in dictionary \"Hosts\": the dictionary has 5000 words",
                        "in the search of the joined data source")
                .doesNotContain("Other in dictionary"));
    }

    @Test
    void eachDictionaryIsCountedOnceAndOnlyThoseOverTheLimitAreNamed() {
        final ExpressionOperator both = ExpressionOperator.builder().op(Op.OR)
                .addTerm(ExpressionTerm.builder().field("Host").condition(Condition.IN_DICTIONARY).docRef(HOSTS)
                        .build())
                .addTerm(ExpressionTerm.builder().field("Src").condition(Condition.IN_DICTIONARY).docRef(HOSTS)
                        .build())
                .addTerm(ExpressionTerm.builder().field("Dst").condition(Condition.IN_DICTIONARY).docRef(FEW)
                        .build())
                .build();
        final int[] reads = {0};
        final Function<DocRef, Integer> counting = dictionary -> {
            reads[0]++;
            return dictionary.equals(HOSTS)
                    ? 2000
                    : 3;
        };
        final Optional<String> refusal = LuceneClauseLimit.refusal(List.of(new StroomQlSources.Source(LUCENE, both,
                false)), counting, 1024);

        assertThat(reads[0]).isEqualTo(2);
        assertThat(refusal).hasValueSatisfying(text -> assertThat(text)
                .contains("Host in dictionary \"Hosts\"", "Src in dictionary \"Hosts\"")
                .doesNotContain("Dst in dictionary"));
    }

    @Test
    void theLimitIsReadFromStroomsSettingAndTheWordsWithTheirImports() {
        final WordListProvider wordListProvider = Mockito.mock(WordListProvider.class);
        final WordList.Builder builder = WordList.builder(true);
        for (int i = 0; i < 11; i++) {
            builder.addWord("host" + i, HOSTS);
        }
        Mockito.when(wordListProvider.getCombinedWordList(HOSTS)).thenReturn(builder.build());
        final GlobalConfigReader reader = Mockito.mock(GlobalConfigReader.class);
        final ConfigProperty property = ConfigProperty.builder()
                .name(LuceneClauseLimit.MAX_BOOLEAN_CLAUSE_COUNT)
                .defaultValue("1024")
                .databaseOverrideValue("10")
                .build();
        Mockito.when(reader.fetch(LuceneClauseLimit.MAX_BOOLEAN_CLAUSE_COUNT)).thenReturn(Optional.of(property));
        final LuceneClauseLimit limit = new LuceneClauseLimit(() -> wordListProvider,
                new StroomSearchSettings(() -> reader, processingUser()));

        assertThat(limit.refusal(List.of(new StroomQlSources.Source(LUCENE, inDictionary("Host", HOSTS), false))))
                .hasValueSatisfying(text -> assertThat(text).contains("has 11 words", "over the 10 clauses"));
    }

    @Test
    void anUnreadableOrUnsetLimitRefusesNothing() {
        final WordListProvider wordListProvider = Mockito.mock(WordListProvider.class);
        final GlobalConfigReader reader = Mockito.mock(GlobalConfigReader.class);
        Mockito.when(reader.fetch(LuceneClauseLimit.MAX_BOOLEAN_CLAUSE_COUNT)).thenReturn(Optional.empty());
        final LuceneClauseLimit unset = new LuceneClauseLimit(() -> wordListProvider,
                new StroomSearchSettings(() -> reader, processingUser()));
        final List<StroomQlSources.Source> sources = List.of(new StroomQlSources.Source(LUCENE,
                inDictionary("Host", HOSTS), false));

        assertThat(unset.refusal(sources)).isEmpty();

        final GlobalConfigReader failing = Mockito.mock(GlobalConfigReader.class);
        Mockito.when(failing.fetch(Mockito.any())).thenThrow(new RuntimeException("no"));
        assertThat(new LuceneClauseLimit(() -> wordListProvider,
                new StroomSearchSettings(() -> failing, processingUser())).refusal(sources))
                .isEmpty();
        // Nothing is read for a query without a dictionary.
        assertThat(unset.refusal(List.of(new StroomQlSources.Source(LUCENE, ExpressionOperator.builder()
                .addTerm("Host", Condition.EQUALS, "a").build(), false)))).isEmpty();
        Mockito.verifyNoInteractions(wordListProvider);
    }

    private static ExpressionOperator inDictionary(final String field, final DocRef dictionary) {
        return ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(field).condition(Condition.IN_DICTIONARY).docRef(dictionary)
                        .build())
                .build();
    }

    private static Function<DocRef, Integer> words(final Map<DocRef, Integer> counts) {
        return counts::get;
    }

    @SuppressWarnings("unchecked")
    private static SecurityContext processingUser() {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.asProcessingUserResult(Mockito.any(Supplier.class)))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
        return securityContext;
    }
}
