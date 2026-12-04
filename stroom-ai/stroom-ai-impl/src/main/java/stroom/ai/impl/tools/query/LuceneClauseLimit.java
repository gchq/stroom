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
import stroom.docref.DocRef;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PropertyPath;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Function;

/// A StroomQL query whose condition is `in dictionary` on a Lucene index (a Stroom index) finds nothing once the
/// dictionary has more words than Stroom's `stroom.search.maxBooleanClauseCount`: Stroom searches each word (its
/// imports' words too, as it combines them) as one clause of a Lucene boolean query, and Lucene refuses a query of
/// more clauses than that. Seen (TestE2eLuceneClauseLimit): at the limit the query found its 3 rows, one word over
/// it found none, without an error or a warning. Such a query is refused before it runs, naming the dictionary, its
/// word count, the limit and the ways round. Elasticsearch is not limited this way (Stroom sends its terms in
/// chunks).
public class LuceneClauseLimit {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LuceneClauseLimit.class);

    /// The Stroom property that limits the clauses of a Lucene search.
    static final PropertyPath MAX_BOOLEAN_CLAUSE_COUNT =
            PropertyPath.fromPathString("stroom.search.maxBooleanClauseCount");
    /// What a refusal starts with.
    public static final String REFUSAL = "Stroom can't run this query as written: ";

    private final Provider<WordListProvider> wordListProviderProvider;
    private final Provider<GlobalConfigReader> globalConfigReaderProvider;
    private final SecurityContext securityContext;

    @Inject
    LuceneClauseLimit(final Provider<WordListProvider> wordListProviderProvider,
                      final Provider<GlobalConfigReader> globalConfigReaderProvider,
                      final SecurityContext securityContext) {
        this.wordListProviderProvider = wordListProviderProvider;
        this.globalConfigReaderProvider = globalConfigReaderProvider;
        this.securityContext = securityContext;
    }

    /// The refusal for a query that names a dictionary with more words than a Lucene search may have clauses.
    ///
    /// @param sources The data sources the query searches, with their pushed-down conditions ([StroomQlSources]).
    /// @return The refusal, or empty if no Lucene search names such a dictionary, or the limit can't be read.
    public Optional<String> refusal(final List<StroomQlSources.Source> sources) {
        if (dictionaryTerms(sources).isEmpty()) {
            return Optional.empty();
        }
        final OptionalInt limit = limit();
        if (limit.isEmpty()) {
            return Optional.empty();
        }
        return refusal(sources, this::wordCount, limit.getAsInt());
    }

    /// The refusal for a query that names a dictionary with more words than a Lucene search may have clauses.
    ///
    /// @param sources   The data sources the query searches, with their pushed-down conditions.
    /// @param wordCount How many words a dictionary has, its imports' included, or null if it can't be read.
    /// @param limit     The most clauses a Lucene search may have (`stroom.search.maxBooleanClauseCount`).
    /// @return The refusal, or empty if no Lucene search names such a dictionary.
    static Optional<String> refusal(final List<StroomQlSources.Source> sources,
                                    final Function<DocRef, Integer> wordCount,
                                    final int limit) {
        final List<String> problems = new ArrayList<>();
        final Map<DocRef, Integer> counted = new LinkedHashMap<>();
        for (final DictionaryTerm term : dictionaryTerms(sources)) {
            final Integer words = counted.computeIfAbsent(term.dictionary(), wordCount);
            if (words != null && words > limit) {
                problems.add(term.field() + " in dictionary \"" + NullSafe.nonBlankStringElse(
                        term.dictionary().getName(), term.dictionary().getUuid()) + "\": the dictionary has "
                             + words + " words (its imports' included), over the " + limit
                             + " clauses a search of a Lucene index may have (Stroom's "
                             + MAX_BOOLEAN_CLAUSE_COUNT + "; each word is a clause, and the query's other "
                             + "conditions share the limit), so the search finds nothing, without an error"
                             + (term.joined()
                                     ? ", in the search of the joined data source "
                                       + DataSourceAccess.describe(term.dataSource())
                                     : ""));
            }
        }
        if (problems.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(REFUSAL + String.join("; ", problems) + ". Instead, group the data source by the field "
                           + "(no dictionary condition) and join the result with the list using the table tool "
                           + "(keep: unmatched gives the values with no events); or an administrator can raise "
                           + MAX_BOOLEAN_CLAUSE_COUNT + ".");
    }

    /// @param sources The data sources a query searches, with their pushed-down conditions.
    /// @return Each enabled `in dictionary` condition of a search of a Lucene index, at any depth.
    static List<DictionaryTerm> dictionaryTerms(final List<StroomQlSources.Source> sources) {
        final List<DictionaryTerm> terms = new ArrayList<>();
        for (final StroomQlSources.Source source : NullSafe.list(sources)) {
            if (MisleadingSearches.backendOf(source.dataSource())
                    .filter(MisleadingSearches.LUCENE::equals)
                    .isPresent()) {
                addTerms(source, source.expression(), terms);
            }
        }
        return terms;
    }

    private static void addTerms(final StroomQlSources.Source source,
                                 final ExpressionItem item,
                                 final List<DictionaryTerm> terms) {
        if (item == null || !item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator) {
            NullSafe.list(operator.getChildren()).forEach(child -> addTerms(source, child, terms));
        } else if (item instanceof final ExpressionTerm term
                   && term.getCondition() == Condition.IN_DICTIONARY
                   && term.getDocRef() != null) {
            terms.add(new DictionaryTerm(source.dataSource(), source.joined(), term.getField(), term.getDocRef()));
        }
    }

    // The configured limit, read as Stroom reads it (this node's YAML, then the database's override); empty if it
    // can't be read. Reading properties needs Manage Properties, but this one says only how large a search may be.
    private OptionalInt limit() {
        try {
            final Optional<String> value = securityContext.asProcessingUserResult(() ->
                    globalConfigReaderProvider.get().fetch(MAX_BOOLEAN_CLAUSE_COUNT)
                            .flatMap(ConfigProperty::getEffectiveValue));
            return value.isPresent()
                    ? OptionalInt.of(Integer.parseInt(value.get().strip()))
                    : OptionalInt.empty();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read {}: {}", MAX_BOOLEAN_CLAUSE_COUNT, e.getMessage()), e);
            return OptionalInt.empty();
        }
    }

    // How many words the search would use, as the user (as the search reads it); null if it can't be read.
    private Integer wordCount(final DocRef dictionary) {
        try {
            return wordListProviderProvider.get().getCombinedWordList(dictionary).size();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read dictionary {}: {}", dictionary, e.getMessage()), e);
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// An `in dictionary` condition of a search of a Lucene index.
    ///
    /// @param dataSource The index.
    /// @param joined     True if it is a joined data source's search.
    /// @param field      The field.
    /// @param dictionary The dictionary.
    record DictionaryTerm(DocRef dataSource, boolean joined, String field, DocRef dictionary) {

    }
}
