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

package stroom.query.impl;

import stroom.query.impl.StroomQLFixes.FixListener;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLLexer;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.CompareConditionContext;
import stroom.query.language.grammar.StroomQLParser.ComparisonContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionSelectItemContext;
import stroom.query.language.grammar.StroomQLParser.FilterClauseContext;
import stroom.query.language.grammar.StroomQLParser.HavingClauseContext;
import stroom.query.language.grammar.StroomQLParser.WhereClauseContext;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/// The fixes that the checker of StroomQL can make to the text of a query or an expression, each only where the
/// text means after it what it meant when it was saved:
///
/// - a comparison with `null()`, as `x = null()`, which was true where the value was null, is written
///   `x is null`, and `x != null()` is written `x is not null`, other than in `where`, `having` and `filter`,
///   which refused it.
///
/// None of them is applied to what is saved in this build: they read text with today's grammar, which is not how
/// text saved before these rules was read, so the checker makes no fix until the upgrade is built on the reader of
/// the old form. `a and b or c` is not rewritten at all: it is a warning, as `AndOrWithoutBrackets` finds it.
///
/// Only the text that a fix changes is replaced, so that the rest, with its spaces and comments, is kept, and a
/// fix inside another is made too. A select item with no name, which is named by its text, is given its old text
/// as its name if it is fixed, so that its column keeps its name and ID, which what is saved with the query uses.
/// Text that doesn't read is left as it is, as its check says why.
final class StroomQLTextFixes {

    private static final String NULL_FUNCTION = "null";

    private StroomQLTextFixes() {
        // Static methods only.
    }

    /// Fixes a query.
    ///
    /// @param query    The query.
    /// @param listener Takes each fix.
    /// @return The query, fixed, or `query` itself if nothing was or it doesn't read.
    static String fixQuery(final String query, final FixListener listener) {
        if (query == null || query.isBlank()) {
            return query;
        }
        try {
            final SourceText source = SourceText.of(query);
            return fix(query, source, source.parser().queryEntry(), listener);
        } catch (final RuntimeException e) {
            // The query doesn't read, which its check says.
            return query;
        }
    }

    /// Fixes an expression, as the column of a table has.
    ///
    /// @param expression The expression.
    /// @param listener   Takes each fix.
    /// @return The expression, fixed, or `expression` itself if nothing was or it doesn't read.
    static String fixExpression(final String expression, final FixListener listener) {
        if (expression == null || expression.isBlank()) {
            return expression;
        }
        try {
            final SourceText source = SourceText.of(expression);
            return fix(expression, source, source.parser().expressionEntry(), listener);
        } catch (final RuntimeException e) {
            // The expression doesn't read, which its check says.
            return expression;
        }
    }

    private static String fix(final String text,
                              final SourceText source,
                              final ParseTree tree,
                              final FixListener listener) {
        final List<Edit> edits = new ArrayList<>();
        final List<Change> fixes = new ArrayList<>();
        walk(text, source, tree, true, edits, fixes);
        if (edits.isEmpty()) {
            return text;
        }
        // Applied from the end, so that each is at its place in the text as it was; none overlap, as each only
        // replaces text that no other does. At the same place, a replacement goes before an insertion, so that a
        // bracket put before a replaced part stays before it, and insertions go in the order they were found, the
        // outer first, so that the text of an inner part, as ` is null`, comes before the bracket that closes the
        // outer one. The sort keeps the order of edits that are the same by these.
        edits.sort(Comparator.comparingInt(Edit::start).reversed()
                .thenComparing(edit -> edit.start() == edit.end()));
        final StringBuilder sb = new StringBuilder(text);
        for (final Edit edit : edits) {
            sb.replace(edit.start(), edit.end(), edit.text());
        }
        fixes.forEach(fix -> listener.fixed(fix.was(), fix.now()));
        return sb.toString();
    }

    // Finds the fixes of a part of the text and of the parts in it. Comparisons with null() are only fixed where
    // nullFixes is true.
    private static void walk(final String text,
                             final SourceText source,
                             final ParseTree tree,
                             final boolean nullFixes,
                             final List<Edit> edits,
                             final List<Change> fixes) {
        if (tree instanceof final ComparisonContext comparison && nullFixes) {
            compareWithNull(text, source, comparison, edits, fixes);
        }
        // The old reader of where, having and filter refused a function in a condition's value, so a comparison
        // with null() there never ran, and has no meaning to keep.
        final boolean nullFixesInside = nullFixes
                                        && !(tree instanceof WhereClauseContext)
                                        && !(tree instanceof HavingClauseContext)
                                        && !(tree instanceof FilterClauseContext);
        final int editsBefore = edits.size();
        final int fixesBefore = fixes.size();
        for (int i = 0; i < tree.getChildCount(); i++) {
            walk(text, source, tree.getChild(i), nullFixesInside, edits, fixes);
        }
        if (tree instanceof final ExpressionSelectItemContext item && item.AS() == null && edits.size() > editsBefore) {
            keepName(text, source, item, editsBefore, fixesBefore, edits, fixes);
        }
    }

    // A select item with no name is named by its text, and its column's ID is made from the name, which the table
    // settings, rules and selection filter saved with the query use, so a fixed one is named by its old text. The
    // name goes before the edits inside the item, so that it is put after any of them at the item's end.
    private static void keepName(final String text,
                                 final SourceText source,
                                 final ExpressionSelectItemContext item,
                                 final int editsBefore,
                                 final int fixesBefore,
                                 final List<Edit> edits,
                                 final List<Change> fixes) {
        final String written = source.text(item.expression());
        final String name = " as '" + escape(written) + "'";
        final int end = end(text, item.expression());
        edits.add(editsBefore, new Edit(end, end, name));
        fixes.add(fixesBefore, new Change(written, written + name));
    }

    // Text as it is written in quotes.
    private static String escape(final String text) {
        return text.replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
    }

    // A comparison with null() was true where the value was null, and is now never true.
    private static void compareWithNull(final String text,
                                        final SourceText source,
                                        final ComparisonContext comparison,
                                        final List<Edit> edits,
                                        final List<Change> fixes) {
        if (comparison.condition().size() != 1
            || !(comparison.condition(0) instanceof final CompareConditionContext condition)) {
            return;
        }
        final int operator = condition.comparisonOperator().getStart().getType();
        if (operator != StroomQLLexer.EQUALS
            && operator != StroomQLLexer.DOUBLE_EQUALS
            && operator != StroomQLLexer.NOT_EQUALS) {
            return;
        }
        final AdditiveContext left = comparison.additive();
        final AdditiveContext right = condition.additive();
        final boolean leftNull = isNullFunction(left);
        final boolean rightNull = isNullFunction(right);
        if (leftNull == rightNull) {
            return;
        }
        final String is = operator == StroomQLLexer.NOT_EQUALS
                ? "is not"
                : "is";
        // Only the operator and null() are replaced, so that a fix inside the value, and a comment, are kept. With
        // null() first, what is between it and the value goes, as the value is moved before the test.
        final Token operatorToken = condition.comparisonOperator().getStart();
        if (rightNull) {
            final int operatorStart = text.offsetByCodePoints(0, operatorToken.getStartIndex());
            final int operatorEnd = text.offsetByCodePoints(0, operatorToken.getStopIndex() + 1);
            edits.add(new Edit(operatorStart, operatorEnd, is));
            edits.add(new Edit(start(text, right), end(text, right), "null"));
        } else {
            edits.add(new Edit(start(text, comparison), start(text, right), ""));
            edits.add(new Edit(end(text, comparison), end(text, comparison), " " + is + " null"));
        }
        fixes.add(new Change(source.text(comparison), source.text(rightNull
                ? left
                : right) + " " + is + " null"));
    }

    // Whether a value is only null(), the function, with no arguments.
    private static boolean isNullFunction(final AdditiveContext additive) {
        final String written = additive.getText();
        return written.equalsIgnoreCase(NULL_FUNCTION + "()");
    }

    // Where a part starts in the text, in chars, as ANTLR counts code points.
    private static int start(final String text, final ParserRuleContext ctx) {
        return text.offsetByCodePoints(0, ctx.getStart().getStartIndex());
    }

    // Where a part ends in the text, in chars, after its last char.
    private static int end(final String text, final ParserRuleContext ctx) {
        return text.offsetByCodePoints(0, ctx.getStop().getStopIndex() + 1);
    }

    // Text to put in place of the chars from start to end, or at start if they are the same.
    private record Edit(int start, int end, String text) {

    }

    // A fix, in words for the author: the text as it was and as it is now.
    private record Change(String was, String now) {

    }
}
