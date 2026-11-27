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

import stroom.query.api.token.Token;
import stroom.query.api.token.TokenType;
import stroom.query.language.token.Tokeniser;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/// Orders a StroomQL query's semantic search hits by their rerank score, highest first. Stroom gives a kNN search's
/// hits in no order of similarity, but where the searched dense vector field has a rerank model, Stroom writes each
/// hit's rerank score to the field's rerank score field: the query is given `sort by <score field> desc`, with the
/// score field selected (Stroom sorts only selected columns), so its limit keeps the highest scored. A query that
/// sorts its own rows keeps its sort; one that groups them (or windows them) is left as it is, as its rows are not
/// the hits. Only the query's own clauses count, not a bracketed query's inside it. The query is read with Stroom's
/// own tokeniser, so text in strings and comments is never taken for a keyword.
public final class RerankOrder {

    // A field name StroomQL reads as one word; any other is written ${name}.
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");
    // The clauses a sort comes before.
    private static final Set<TokenType> AFTER_SORT = Set.of(TokenType.HAVING, TokenType.LIMIT, TokenType.SELECT,
            TokenType.SHOW);
    // The clauses ending a select.
    private static final Set<TokenType> AFTER_SELECT = Set.of(TokenType.LIMIT, TokenType.SHOW);
    private static final Set<TokenType> IGNORED = Set.of(TokenType.WHITESPACE, TokenType.COMMENT,
            TokenType.BLOCK_COMMENT);

    private RerankOrder() {
        // Static methods only.
    }

    /// @param query    A StroomQL query, which Stroom will check itself when it runs it.
    /// @param searched The dense vector fields the query's own search has a condition on, in the order of its
    ///                 conditions; only those with a rerank score to sort by ([VectorFields.VectorField#ranked])
    ///                 count.
    /// @return The query sorted by the first such field's rerank score, or as given, with why.
    static Ordered apply(final String query, final List<VectorFields.VectorField> searched) {
        final List<VectorFields.VectorField> ranked = NullSafe.list(searched).stream()
                .filter(VectorFields.VectorField::ranked)
                .distinct()
                .toList();
        if (ranked.isEmpty()) {
            return new Ordered(query, Outcome.NONE, null, List.of());
        }
        final VectorFields.VectorField by = ranked.getFirst();
        final List<VectorFields.VectorField> others = ranked.subList(1, ranked.size());
        final List<Token> tokens;
        try {
            tokens = Tokeniser.parse(query);
        } catch (final RuntimeException e) {
            return new Ordered(query, Outcome.NONE, null, List.of());
        }
        final Clauses clauses = clauses(tokens);
        if (clauses.sort() != -1) {
            return new Ordered(query, Outcome.OWN_SORT, by, others);
        }
        if (clauses.grouped()) {
            return new Ordered(query, Outcome.GROUPED, by, others);
        }
        if (clauses.select() == -1) {
            // Without a select there is no column to sort.
            return new Ordered(query, Outcome.NONE, null, List.of());
        }

        // The select's last token, after which the fields it lacks are added.
        int selectEnd = clauses.select();
        for (int i = clauses.select() + 1; i < clauses.selectEndExclusive(); i++) {
            if (!IGNORED.contains(tokens.get(i).getTokenType())) {
                selectEnd = i;
            }
        }
        final List<String> missing = new ArrayList<>();
        for (final String field : by.rerankSelect()) {
            if (!clauses.selected().contains(field)) {
                missing.add(written(field));
            }
        }
        // Last first, so adding one doesn't move the other.
        final StringBuilder sb = new StringBuilder(query);
        if (!missing.isEmpty()) {
            sb.insert(tokens.get(selectEnd).getEnd() + 1, (selectEnd == clauses.select()
                    ? " "
                    : ", ") + String.join(", ", missing));
        }
        sb.insert(tokens.get(clauses.sortAt()).getStart(), "sort by " + written(by.rerankScore()) + " desc\n");
        return new Ordered(sb.toString(), Outcome.SORTED, by, others);
    }

    // The query's own clauses: where its sort, select and the clause a sort goes before are, and whether it groups.
    private static Clauses clauses(final List<Token> tokens) {
        int sort = -1;
        int select = -1;
        int sortAt = -1;
        int selectEndExclusive = tokens.size();
        boolean grouped = false;
        final Set<String> selected = new LinkedHashSet<>();
        int depth = 0;
        for (int i = 0; i < tokens.size(); i++) {
            final Token token = tokens.get(i);
            final TokenType type = token.getTokenType();
            if (TokenType.OPEN_BRACKET.equals(type)) {
                depth++;
            } else if (TokenType.CLOSE_BRACKET.equals(type)) {
                depth = Math.max(0, depth - 1);
            } else if (depth == 0) {
                if (TokenType.SORT.equals(type) && sort == -1) {
                    sort = i;
                } else if (TokenType.GROUP.equals(type) || TokenType.WINDOW.equals(type)) {
                    grouped = true;
                }
                if (AFTER_SORT.contains(type) && sortAt == -1) {
                    sortAt = i;
                }
                if (TokenType.SELECT.equals(type) && select == -1) {
                    select = i;
                } else if (select != -1 && selectEndExclusive == tokens.size() && AFTER_SELECT.contains(type)) {
                    selectEndExclusive = i;
                } else if (select != -1 && selectEndExclusive == tokens.size() && TokenType.isString(token)) {
                    // A field the select names (or a column name it gives one).
                    selected.add(token.getUnescapedText());
                }
            }
        }
        return new Clauses(sort, select, sortAt, selectEndExclusive, grouped, selected);
    }

    // A field name as StroomQL reads it.
    private static String written(final String field) {
        return PLAIN_NAME.matcher(field).matches()
                ? field
                : "${" + field + "}";
    }

    /// @param by     The field whose rerank score orders the hits.
    /// @param others The other searched fields with a rerank score, which don't order them.
    /// @return What a result says of the order, e.g. "The hits are ordered by the rerank score of message
    /// (message_rerank_score), highest first."
    static String orderedBy(final VectorFields.VectorField by, final List<VectorFields.VectorField> others) {
        return "The hits are ordered by the rerank score of " + by.name() + " (" + by.rerankScore()
               + "), highest first." + othersNote(NullSafe.list(others));
    }

    private static String othersNote(final List<VectorFields.VectorField> others) {
        if (others.isEmpty()) {
            return "";
        }
        return " " + String.join(", ", others.stream()
                .map(VectorFields.VectorField::name)
                .toList()) + (others.size() == 1
                ? " also has a rerank model, but its score doesn't"
                : " also have rerank models, but their scores don't") + " order the hits (one score orders them).";
    }


    // --------------------------------------------------------------------------------


    /// What [#apply(String, List)] did.
    public enum Outcome {
        /// No searched field has a rerank score to sort by (or the query can't be read, or has no select).
        NONE,
        /// The query was sorted by the rerank score.
        SORTED,
        /// The query sorts its own rows, so its sort was kept.
        OWN_SORT,
        /// The query groups its rows, so they are not the hits to sort.
        GROUPED
    }


    // --------------------------------------------------------------------------------


    /// @param query   The query to run.
    /// @param outcome What was done.
    /// @param by      The field whose rerank score orders the hits (or would have), or null for none.
    /// @param others  The other searched fields with a rerank score, which don't order them.
    public record Ordered(String query, Outcome outcome, VectorFields.VectorField by,
                          List<VectorFields.VectorField> others) {

        /// @return Whether the query was changed.
        public boolean changed() {
            return outcome == Outcome.SORTED;
        }

        /// @return What the result says of the order, starting with a space; nothing where no field has a rerank
        /// score.
        public String note() {
            return switch (outcome) {
                case NONE -> "";
                // The field's description says the hits are ordered by its rerank score.
                case SORTED -> " 'sort by " + written(by.rerankScore()) + " desc' was added to the query, so its "
                               + "limit keeps the highest scored." + othersNote(others);
                case OWN_SORT -> " The query's own sort was kept, so the rerank order wasn't applied ('sort by "
                                 + written(by.rerankScore()) + " desc' gives the highest rerank score first).";
                case GROUPED -> " The query groups its rows, so the rerank order wasn't applied.";
            };
        }
    }


    // --------------------------------------------------------------------------------


    private record Clauses(int sort, int select, int sortAt, int selectEndExclusive, boolean grouped,
                           Set<String> selected) {

    }
}
