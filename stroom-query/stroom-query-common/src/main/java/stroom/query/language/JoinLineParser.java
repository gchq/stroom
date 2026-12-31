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

package stroom.query.language;

import stroom.query.api.JoinKey;
import stroom.query.api.JoinType;
import stroom.query.api.JoinWindow;
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLLexer;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.AliasContext;
import stroom.query.language.grammar.StroomQLParser.CompareConditionContext;
import stroom.query.language.grammar.StroomQLParser.ComparisonContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionContext;
import stroom.query.language.grammar.StroomQLParser.JoinClauseContext;
import stroom.query.language.grammar.StroomQLParser.JoinWindowContext;
import stroom.query.language.grammar.StroomQLParser.NamePrimaryContext;
import stroom.query.language.grammar.StroomQLParser.NotExpressionContext;
import stroom.query.language.token.TimeLiteral;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.time.DateTimeException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/// Reads the parts of a StroomQL join line that need nothing but what is written: its kind, its alias, its keys and
/// its time window.
///
/// A field of a joined source is written `<alias>.<field>`, or `${<alias>.<field>}` when the alias or field holds
/// characters such as spaces.
final class JoinLineParser {

    private static final String JOIN = "join";
    private static final String WINDOW_EXAMPLE = "e.g. within 10m after EventTime";

    private JoinLineParser() {
        // Static methods only.
    }

    /// Gets the kind of a join line from the words before `join`, as in `left outer join`.
    ///
    /// @param source The text of the query.
    /// @param ctx    The join line.
    /// @return The kind of join.
    /// @throws TokenException If the words before `join` are not a kind of join.
    static JoinType getJoinType(final SourceText source, final JoinClauseContext ctx) {
        final List<String> words = new ArrayList<>();
        for (final TerminalNode word : ctx.NAME()) {
            words.add(word.getText().toLowerCase(Locale.ROOT));
        }
        words.add(JOIN);
        final String spelling = String.join(" ", words);
        final JoinType type = JoinType.fromSpelling(spelling);
        if (type == null) {
            final Token first = ctx.getStart();
            throw source.refuse(first, "'" + spelling + "' is not a kind of join");
        }
        return type;
    }

    /// Reads the optional `as <alias>` after the source of a from clause or join line.
    ///
    /// @param source The text of the query.
    /// @param ctx    The alias, or null if there is none.
    /// @return The alias, or `null` if there is none.
    static String parseAlias(final SourceText source, final AliasContext ctx) {
        if (ctx == null) {
            return null;
        }
        final String alias = ctx.name() != null
                ? ConditionReader.name(ctx.name())
                : ExpressionParser.quotedText(source, ctx.getStop());
        if (alias.isBlank()) {
            throw source.refuse(ctx, "Expected an alias after as");
        }
        return alias;
    }

    /// Reads the keys of a join line, as in `UserId = hr.Username and Host = hr.Host`.
    ///
    /// @param source           The text of the query.
    /// @param keys             The keys after on.
    /// @param alias            The alias of the join line.
    /// @param fieldlessAliases The aliases of earlier semi and anti joins, whose fields don't exist.
    /// @param expressionParser Makes the expression text of one side of a key.
    /// @return The keys, never empty.
    static List<JoinKey> parseKeys(final SourceText source,
                                   final ExpressionContext keys,
                                   final String alias,
                                   final Collection<String> fieldlessAliases,
                                   final Function<AdditiveContext, String> expressionParser) {
        final List<JoinKey> joinKeys = new ArrayList<>();
        for (final ParserRuleContext part : ConditionReader.andParts(keys)) {
            joinKeys.add(parseKey(source, part, alias, fieldlessAliases, expressionParser));
        }
        return joinKeys;
    }

    // One pair of keys, as in 'lowerCase(UserId) = hr.Username'. The side that names fields of the joined source
    // is its right side, whichever way round it is written.
    private static JoinKey parseKey(final SourceText source,
                                    final ParserRuleContext part,
                                    final String alias,
                                    final Collection<String> fieldlessAliases,
                                    final Function<AdditiveContext, String> expressionParser) {
        final String example = getKeyExample(alias);
        final ComparisonContext comparison = part instanceof final NotExpressionContext not && not.NOT() == null
                ? not.comparison()
                : null;
        if (comparison == null
            || comparison.condition().isEmpty()
            || !comparison.condition().stream().allMatch(JoinLineParser::isEquals)) {
            throw source.refuse(part, "A key must be two expressions with = between them, " + example);
        } else if (comparison.condition().size() > 1) {
            throw source.refuse(part, "A key can only have one =, " + example);
        }
        for (final String fieldlessAlias : fieldlessAliases) {
            if (namesAliasField(part, fieldlessAlias)) {
                throw source.refuse(part, getFieldlessMessage(fieldlessAlias));
            }
        }

        AdditiveContext left = comparison.additive();
        AdditiveContext right = ((CompareConditionContext) comparison.condition().getFirst()).additive();
        final boolean leftNamesJoined = namesAliasField(left, alias);
        final boolean rightNamesJoined = namesAliasField(right, alias);
        if (leftNamesJoined && !rightNamesJoined) {
            final AdditiveContext swap = left;
            left = right;
            right = swap;
        } else if (leftNamesJoined || !rightNamesJoined) {
            throw source.refuse(part, "A key must compare a field of '" + alias + "' with a field of the rows "
                                      + "it is joined to, " + example);
        }
        return new JoinKey(expressionParser.apply(left), expressionParser.apply(right));
    }

    private static boolean isEquals(final ParseTree condition) {
        return condition instanceof final CompareConditionContext compare
               && ConditionReader.isEquals(compare);
    }

    /// Finds whether any name in a part of a query is a field of the given alias, as `hr.UserId` or
    /// `${hr.User Id}` are of `hr`.
    ///
    /// @param tree  The part of a query.
    /// @param alias The alias.
    /// @return True if a field with the alias as its prefix is named.
    static boolean namesAliasField(final ParseTree tree, final String alias) {
        if (tree instanceof final NamePrimaryContext namePrimary) {
            return ConditionReader.name(namePrimary.name()).startsWith(alias + ".");
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (namesAliasField(tree.getChild(i), alias)) {
                return true;
            }
        }
        return false;
    }

    /// Reads the time window of an event-to-event join, as in `within 10m after logon.EventTime`.
    ///
    /// @param source The text of the query.
    /// @param ctx    The window.
    /// @return The window.
    static JoinWindow parseWindow(final SourceText source, final JoinWindowContext ctx) {
        if (ctx.size == null || ctx.direction == null || ctx.qualifiedName() == null) {
            throw source.refuse(ctx, "Expected a window after the keys, " + WINDOW_EXAMPLE);
        }
        final Token duration = ctx.size;
        checkSize(source, duration, "Expected a duration such as 10m or a period such as P1D, " + WINDOW_EXAMPLE);
        final Token direction = ctx.direction;
        final String directionText = direction.getText().toLowerCase(Locale.ROOT);
        if (!("after".equals(directionText) || "before".equals(directionText))) {
            throw source.refuse(direction, "Expected after or before, " + WINDOW_EXAMPLE);
        }
        return new JoinWindow(duration.getText(), "after".equals(directionText),
                ConditionReader.name(ctx.qualifiedName()));
    }

    /// Checks the size of a `within` or of a `window`: a literal of a duration or of a period that
    /// [TimeLiteral#parseSize(String)] reads.
    ///
    /// @param source   The text of the query.
    /// @param size     The token of the size.
    /// @param expected What to say if the token is not a literal of a duration or a period.
    /// @throws TokenException If it is not a size. The message says what to write.
    static void checkSize(final SourceText source, final Token size, final String expected) {
        final String refusal = switch (size.getType()) {
            case StroomQLLexer.BAD_DURATION -> TimeLiteral.refuseDuration(size.getText());
            case StroomQLLexer.BAD_PERIOD -> TimeLiteral.refusePeriod(size.getText());
            case StroomQLLexer.DURATION, StroomQLLexer.PERIOD -> null;
            default -> expected;
        };
        if (refusal != null) {
            throw source.refuse(size, refusal);
        }
        try {
            TimeLiteral.parseSize(size.getText());
        } catch (final DateTimeException e) {
            throw source.refuse(size, e.getMessage());
        }
    }

    /// Gets the message for a join line that has no keys.
    ///
    /// @param alias The alias of the join line.
    /// @return The message.
    static String getMissingKeysMessage(final String alias) {
        return "Expected on with the keys to join on, " + getKeyExample(alias);
    }

    /// Checks that no field of a semi or anti join is used outside its own keys and search. Such a join adds no
    /// fields to the rows, so the field would never have a value.
    ///
    /// @param fieldsUsed The fields named outside the join lines' keys and searches.
    /// @param joins      The join lines of the query.
    static void checkFieldlessFieldsUnused(final Collection<String> fieldsUsed, final List<PendingJoin> joins) {
        final List<String> fieldlessAliases = getFieldlessAliases(joins);
        for (final String field : fieldsUsed) {
            final String alias = JoinWhereSplitter.findAlias(field, fieldlessAliases);
            if (alias != null) {
                final PendingJoin join = joins.stream()
                        .filter(other -> other.alias.equals(alias))
                        .findFirst()
                        .orElseThrow();
                throw new TokenException(join.token, getFieldlessMessage(alias));
            }
        }
    }

    /// Gets the aliases of the semi and anti joins, which add no fields to the rows.
    ///
    /// @param joins The join lines so far.
    /// @return The aliases of the semi and anti joins among them.
    static List<String> getFieldlessAliases(final List<PendingJoin> joins) {
        return joins.stream()
                .filter(join -> !join.type.addsFields())
                .map(join -> join.alias)
                .toList();
    }

    /// Gets the message for a field of a semi or anti join used where its rows' fields would be needed.
    ///
    /// @param alias The alias of the semi or anti join.
    /// @return The message.
    static String getFieldlessMessage(final String alias) {
        return "The fields of '" + alias + "' can only be used in its own keys, as a semi or anti join adds no "
               + "fields to the rows. To match only some of its rows, filter them in a bracketed query, "
               + "e.g. semi join (from source where Field = 'x' select Key) as " + alias + " on ...";
    }

    // An example key for the alias, written so that it reads as a name whatever the alias holds.
    private static String getKeyExample(final String alias) {
        return "e.g. on UserId = " + getFieldReference(alias, "UserId");
    }

    /// Writes a reference to a joined field so that it reads as a name, using `${...}` when the alias holds
    /// anything but letters, digits and underscores.
    ///
    /// @param alias The alias.
    /// @param field The field name.
    /// @return The reference, e.g. `hr.UserId` or `${HR Users.UserId}`.
    static String getFieldReference(final String alias, final String field) {
        final String name = alias + "." + field;
        return alias.matches("[A-Za-z_]\\w*")
                ? name
                : "${" + name + "}";
    }
}
