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

package stroom.query.language.functions;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

/// Puts values in the order of a sort, ascending. Values are in order as `<` puts them: numbers by their exact
/// values, text by its code points, a date with a datetime at its midnight in the time zone of the query, and so on.
/// Values that have no `<` still have a place: false is before true, periods are by months and then days, lists are
/// by their values, one by one, a list that starts another first, and JSON and XML are by their text. A period of
/// only days is among the durations, by its length of 24 hours a day, as `<` puts it. Values of different kinds are
/// in order of kind: boolean, number, date, duration, period, IP address, text, list, JSON and XML. Nulls are first,
/// as if they were the smallest value, and errors last, by their messages. A descending sort is the reverse of this.
public final class SortOrder implements Comparator<Val> {

    private final Supplier<ZoneId> zone;
    private final boolean caseSensitive;

    private SortOrder(final Supplier<ZoneId> zone, final boolean caseSensitive) {
        this.zone = zone;
        this.caseSensitive = caseSensitive;
    }

    /// Makes the order of a sort.
    ///
    /// @param zone          The time zone of the query, in which a date is put in order with a datetime.
    /// @param caseSensitive False to put text in order ignoring case, by Unicode's simple folding.
    /// @return The order.
    public static SortOrder of(final Supplier<ZoneId> zone, final boolean caseSensitive) {
        return new SortOrder(zone, caseSensitive);
    }

    @Override
    public int compare(final Val a, final Val b) {
        final int place = Integer.compare(placeOf(a), placeOf(b));
        if (place != 0) {
            return place;
        } else if (isNull(a)) {
            return 0;
        } else if (a.type().isError()) {
            return Compare.compareText(a.toString(), b.toString());
        }
        final int kind = Integer.compare(kindOf(a), kindOf(b));
        return kind != 0
                ? kind
                : orderOfOneKind(a, b);
    }

    // Nulls first, then values, then errors.
    private static int placeOf(final Val value) {
        if (isNull(value)) {
            return 0;
        }
        return value.type().isError()
                ? 2
                : 1;
    }

    // The place of a value's kind among the kinds of a column of any.
    private static int kindOf(final Val value) {
        if (Compare.isLength(value)) {
            return 3;
        }
        final Type type = StaticTypes.kind(value.type());
        return switch (type) {
            case BOOLEAN -> 0;
            case LONG, DOUBLE, DECIMAL -> 1;
            case DATE, DATETIME -> 2;
            case DURATION -> 3;
            case PERIOD -> 4;
            case IP -> 5;
            case STRING -> 6;
            case LIST -> 7;
            case JSON -> 8;
            case XML -> 9;
            default -> 10;
        };
    }

    private int orderOfOneKind(final Val a, final Val b) {
        final Type type = StaticTypes.kind(a.type());
        return switch (type) {
            case BOOLEAN -> Boolean.compare(a.toBoolean(), b.toBoolean());
            case PERIOD -> a instanceof final ValPeriod first && b instanceof final ValPeriod second
                    ? comparePeriods(first, second)
                    : Compare.order(a, b, zone);
            case STRING -> compareText(a.toString(), b.toString());
            case LIST -> compareLists(((ValList) a).getValues(), ((ValList) b).getValues());
            case JSON -> Compare.compareText(((ValJson) a).getText(), ((ValJson) b).getText());
            case XML -> Compare.compareText(a.toString(), b.toString());
            case DATE, DATETIME -> compareDates(a, b);
            case LONG, DOUBLE, DECIMAL, DURATION, IP -> Compare.order(a, b, zone);
            default -> Compare.compareText(a.toString(), b.toString());
        };
    }

    // A date with a datetime is at its midnight in the time zone of the query, or of UTC if that can't be used, so
    // that a sort always has an order.
    private int compareDates(final Val a, final Val b) {
        try {
            return Compare.order(a, b, zone);
        } catch (final DateTimeException e) {
            return Compare.order(a, b, () -> ZoneOffset.UTC);
        }
    }

    private static int comparePeriods(final ValPeriod a, final ValPeriod b) {
        final int months = Integer.compare(a.getMonths(), b.getMonths());
        return months != 0
                ? months
                : Integer.compare(a.getDays(), b.getDays());
    }

    private int compareText(final String a, final String b) {
        return caseSensitive
                ? Compare.compareText(a, b)
                : compareFolded(a, b);
    }

    // Text by its code points with each folded, as Unicode's simple folding does, which is to upper case and then
    // lower, without making new text.
    private static int compareFolded(final String a, final String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            final int first = a.codePointAt(i);
            final int second = b.codePointAt(j);
            if (first != second) {
                final int foldedFirst = fold(first);
                final int foldedSecond = fold(second);
                if (foldedFirst != foldedSecond) {
                    return Integer.compare(foldedFirst, foldedSecond);
                }
            }
            i += Character.charCount(first);
            j += Character.charCount(second);
        }
        return Boolean.compare(i < a.length(), j < b.length());
    }

    private static int fold(final int codePoint) {
        return Character.toLowerCase(Character.toUpperCase(codePoint));
    }

    // Value by value, as a sort puts them, and then a list that starts another first.
    private int compareLists(final List<Val> a, final List<Val> b) {
        final int length = Math.min(a.size(), b.size());
        for (int i = 0; i < length; i++) {
            final int order = compare(a.get(i), b.get(i));
            if (order != 0) {
                return order;
            }
        }
        return Integer.compare(a.size(), b.size());
    }

    private static boolean isNull(final Val value) {
        return value == null || value.type().isNull();
    }
}
