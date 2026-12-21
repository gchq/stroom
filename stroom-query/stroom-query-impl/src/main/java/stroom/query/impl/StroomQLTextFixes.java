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
import stroom.query.language.grammar.StroomQLParser.AndExpressionContext;
import stroom.query.language.grammar.StroomQLParser.CompareConditionContext;
import stroom.query.language.grammar.StroomQLParser.ComparisonContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionSelectItemContext;
import stroom.query.language.grammar.StroomQLParser.FilterClauseContext;
import stroom.query.language.grammar.StroomQLParser.FunctionPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.HavingClauseContext;
import stroom.query.language.grammar.StroomQLParser.OrExpressionContext;
import stroom.query.language.grammar.StroomQLParser.WhereClauseContext;
import stroom.query.language.types.TextReader;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/// The fixes that the checker of StroomQL makes to the text of a query or an expression, each only where the text
/// means after it what it meant when it was saved:
///
/// - `a and b or c` is written `(a and b) or c`, which is how it is read;
/// - the multiple of `floorTime()`, `ceilingTime()` or `roundTime()` given as text, as `'PT1H'`, which was read
///   as an ISO 8601 duration, is cast, as `toDuration('PT1H')`, whose multiples are counted from 1970 in the time
///   zone as the text's were; where the clocks change, the function rounds as it now does, as it does a duration;
/// - a comparison with `null()`, as `x = null()`, which was true where the value was null, is written
///   `x is null`, and `x != null()` is written `x is not null`, other than in `where`, `having` and `filter`,
///   which refused it.
///
/// Only the text that a fix changes is replaced, so that the rest, with its spaces and comments, is kept, and a
/// fix inside another is made too. A select item with no name, which is named by its text, is given its old text
/// as its name if it is fixed, so that its column keeps its name and ID, which what is saved with the query uses.
/// Text that doesn't read is left as it is, as its check says why.
final class StroomQLTextFixes {

    private static final Set<String> ROUND_TIME_FUNCTIONS = Set.of("floortime", "ceilingtime", "roundtime");
    private static final String NULL_FUNCTION = "null";
    private static final int NANOS_PER_MILLI = 1_000_000;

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
        if (tree instanceof final OrExpressionContext or) {
            addBrackets(text, source, or, edits, fixes);
        } else if (tree instanceof final FunctionPrimaryContext function) {
            castMultiple(text, source, function, edits, fixes);
        } else if (tree instanceof final ComparisonContext comparison && nullFixes) {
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

    // `a and b or c` is read as `(a and b) or c`, as AndOrWithoutBrackets says.
    private static void addBrackets(final String text,
                                    final SourceText source,
                                    final OrExpressionContext or,
                                    final List<Edit> edits,
                                    final List<Change> fixes) {
        if (or.andExpression().size() < 2
            || or.andExpression().stream().noneMatch(and -> and.notExpression().size() > 1)) {
            return;
        }
        final List<String> parts = new ArrayList<>();
        for (final AndExpressionContext and : or.andExpression()) {
            if (and.notExpression().size() > 1) {
                edits.add(new Edit(start(text, and), start(text, and), "("));
                edits.add(new Edit(end(text, and), end(text, and), ")"));
                parts.add("(" + source.text(and) + ")");
            } else {
                parts.add(source.text(and));
            }
        }
        fixes.add(new Change(source.text(or), String.join(" or ", parts)));
    }

    // The multiple of floorTime(), ceilingTime() or roundTime() given as text was read by Duration.parse, and had to
    // be a whole number of milliseconds, at least one, which were counted in the time zone from 1970, as those of a
    // duration are now, whether it is less than a day or more. A period of whole weeks is counted from a Monday, so
    // a multiple of days is cast as a duration too.
    private static void castMultiple(final String text,
                                     final SourceText source,
                                     final FunctionPrimaryContext function,
                                     final List<Edit> edits,
                                     final List<Change> fixes) {
        if (!ROUND_TIME_FUNCTIONS.contains(function.functionName().getText().toLowerCase(Locale.ROOT))
            || function.expression().size() != 2) {
            return;
        }
        final ExpressionContext multiple = function.expression(1);
        final String value = textLiteral(multiple);
        if (value == null) {
            return;
        }
        final String cast = cast(value);
        if (cast != null) {
            edits.add(new Edit(start(text, multiple), end(text, multiple), cast));
            fixes.add(new Change(source.text(function),
                    text.substring(start(text, function), start(text, multiple))
                    + cast
                    + text.substring(end(text, multiple), end(text, function))));
        }
    }

    // The value of an expression that is only a text literal with no escapes, or null if it is anything else.
    private static String textLiteral(final ParserRuleContext ctx) {
        final Token token = ctx.getStart();
        if (token != ctx.getStop() || token.getType() != StroomQLLexer.TEXT) {
            return null;
        }
        final String literal = token.getText();
        return literal.indexOf('\\') >= 0
                ? null
                : literal.substring(1, literal.length() - 1);
    }

    /// Gives the cast of the text multiple of `floorTime()` and the like that means what the text meant, or null if
    /// there is none, as the text wasn't a multiple that was taken. The text is kept if the cast reads it as the
    /// same duration, and is otherwise written as ISO 8601.
    ///
    /// @param value The text.
    /// @return The cast, as `toDuration('PT1H')`, or null.
    static String cast(final String value) {
        final Duration duration;
        try {
            duration = Duration.parse(value);
        } catch (final DateTimeParseException e) {
            return null;
        }
        if (duration.compareTo(Duration.ofMillis(1)) < 0 || duration.getNano() % NANOS_PER_MILLI != 0) {
            return null;
        }
        if (duration.equals(readDuration(value))) {
            return "toDuration('" + value + "')";
        } else if (duration.equals(readDuration(duration.toString()))) {
            return "toDuration('" + duration + "')";
        }
        // Too long for a duration now, as it is longer than the time between any two datetimes.
        return null;
    }

    private static Duration readDuration(final String value) {
        try {
            return TextReader.readDuration(value);
        } catch (final DateTimeException e) {
            return null;
        }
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
