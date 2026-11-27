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

import stroom.ai.impl.tools.query.IndexEvents.Term;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.NullSafe;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/// esql_query's `where` conditions on an Elastic Index's fields of a type Stroom doesn't map ([UnmappedFields];
/// decided by the user 2026-11-27): Stroom's query builder can't name them, so each is written as an ES|QL condition
/// for a WHERE put first in the pipeline. Only where ES|QL can compare the type: IS_NULL and IS_NOT_NULL for any type
/// ES|QL reads, a token_count as a whole number, semantic_text as text; the others are refused saying how to use them
/// in the pipeline, and a type ES|QL can't read is refused as such.
final class UnmappedConditions {

    // ES|QL reads semantic_text as text, and a token_count as a whole number.
    private static final String SEMANTIC_TEXT = "semantic_text";
    private static final String TOKEN_COUNT = "token_count";
    private static final Set<String> SPATIAL = Set.of("geo_point", "geo_shape", "point", "shape");
    private static final Set<String> METRICS = Set.of("histogram", "exponential_histogram",
            "aggregate_metric_double");
    private static final Set<Condition> TEXT_CONDITIONS = Set.of(Condition.EQUALS, Condition.NOT_EQUALS,
            Condition.CONTAINS, Condition.STARTS_WITH, Condition.ENDS_WITH, Condition.IN);
    private static final Set<Condition> NUMBER_CONDITIONS = Set.of(Condition.EQUALS, Condition.NOT_EQUALS,
            Condition.GREATER_THAN, Condition.GREATER_THAN_OR_EQUAL_TO, Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO, Condition.BETWEEN, Condition.IN);
    // A name ES|QL takes as it is; any other is quoted in backticks.
    private static final Pattern PLAIN_NAME = Pattern.compile("[A-Za-z_@][A-Za-z0-9_.@]*");
    private static final Pattern WHOLE_NUMBER = Pattern.compile("-?\\d{1,18}");

    private UnmappedConditions() {
        // Static only.
    }

    /// The ES|QL condition for a `where` term on a field of a type Stroom doesn't map.
    ///
    /// @param term The term.
    /// @param type The field's Elasticsearch type.
    /// @return The condition, for a WHERE.
    /// @throws WorkspaceException if ES|QL can't read the type, or can't compare it so: saying why, and how to use it
    ///                            in the pipeline where it can.
    static String condition(final Term term, final String type) {
        final String said = term.field() + " (" + type + ", a type Stroom doesn't map)";
        if (UnmappedFields.unreadableByEsql(type)) {
            throw new WorkspaceException(said + ": not readable by ES|QL, so esql_query can't take a condition on "
                                         + "it.");
        }
        if (!UnmappedFields.readByEsql(type)) {
            throw new WorkspaceException(said + ": not known to be readable by ES|QL, so esql_query's where can't "
                                         + "take a condition on it.");
        }
        final String name = name(term.field());
        final Condition condition = term.condition();
        if (condition == Condition.IS_NULL) {
            return name + " IS NULL";
        } else if (condition == Condition.IS_NOT_NULL) {
            return name + " IS NOT NULL";
        } else if (SEMANTIC_TEXT.equals(type) && TEXT_CONDITIONS.contains(condition)) {
            return text(name, condition, NullSafe.string(term.value()));
        } else if (TOKEN_COUNT.equals(type) && NUMBER_CONDITIONS.contains(condition)) {
            return number(said, name, condition, NullSafe.string(term.value()));
        }
        throw new WorkspaceException(said + ": where can't take " + condition + " on it; " + how(type) + ".");
    }

    // How a field of the type is compared, where where can't.
    private static String how(final String type) {
        if (SEMANTIC_TEXT.equals(type)) {
            return "ES|QL reads it as text: EQUALS, NOT_EQUALS, CONTAINS, STARTS_WITH, ENDS_WITH, IN, IS_NULL or "
                   + "IS_NOT_NULL";
        } else if (TOKEN_COUNT.equals(type)) {
            return "ES|QL reads it as a whole number: EQUALS, NOT_EQUALS, GREATER_THAN, GREATER_THAN_OR_EQUAL_TO, "
                   + "LESS_THAN, LESS_THAN_OR_EQUAL_TO, BETWEEN, IN, IS_NULL or IS_NOT_NULL";
        } else if (SPATIAL.contains(type)) {
            return "only IS_NULL or IS_NOT_NULL: compare a spatial field in the pipeline's WHERE with ES|QL's ST_ "
                   + "functions (e.g. ST_DISTANCE, ST_INTERSECTS, ST_WITHIN)";
        } else if (METRICS.contains(type)) {
            return "only IS_NULL or IS_NOT_NULL: a pre-aggregated metric is read in the pipeline (e.g. in STATS)";
        } else if (UnmappedFields.FLATTENED.equals(type)) {
            return "only IS_NULL or IS_NOT_NULL: ES|QL reads a flattened field whole, as one object, not its keys";
        }
        return "only IS_NULL or IS_NOT_NULL: compare it in the pipeline";
    }

    // A text condition: ES|QL's == and !=, or LIKE with its * wildcard (EQUALS takes Stroom's * wildcards).
    private static String text(final String name, final Condition condition, final String value) {
        return switch (condition) {
            case EQUALS -> value.contains("*")
                    ? name + " LIKE " + string(likeEscaped(value, false))
                    : name + " == " + string(value);
            case NOT_EQUALS -> name + " != " + string(value);
            case CONTAINS -> name + " LIKE " + string("*" + likeEscaped(value, true) + "*");
            case STARTS_WITH -> name + " LIKE " + string(likeEscaped(value, true) + "*");
            case ENDS_WITH -> name + " LIKE " + string("*" + likeEscaped(value, true));
            case IN -> name + " IN (" + String.join(", ", values(value).stream()
                    .map(UnmappedConditions::string)
                    .toList()) + ")";
            default -> throw new IllegalArgumentException(condition.name());
        };
    }

    // A whole number condition, its values checked to be whole numbers.
    private static String number(final String said, final String name, final Condition condition, final String value) {
        if (condition == Condition.BETWEEN) {
            final List<String> range = values(value);
            if (range.size() != 2) {
                throw new WorkspaceException(said + ": BETWEEN takes 'from,to'.");
            }
            return name + " >= " + whole(said, range.get(0)) + " AND " + name + " <= " + whole(said, range.get(1));
        } else if (condition == Condition.IN) {
            return name + " IN (" + String.join(", ", values(value).stream()
                    .map(each -> whole(said, each))
                    .toList()) + ")";
        }
        final String operator = switch (condition) {
            case EQUALS -> "==";
            case NOT_EQUALS -> "!=";
            case GREATER_THAN -> ">";
            case GREATER_THAN_OR_EQUAL_TO -> ">=";
            case LESS_THAN -> "<";
            case LESS_THAN_OR_EQUAL_TO -> "<=";
            default -> throw new IllegalArgumentException(condition.name());
        };
        return name + " " + operator + " " + whole(said, value);
    }

    private static String whole(final String said, final String value) {
        final String trimmed = value.strip();
        if (!WHOLE_NUMBER.matcher(trimmed).matches()) {
            throw new WorkspaceException(said + ": ES|QL reads it as a whole number, so '" + value + "' can't be "
                                         + "compared with it.");
        }
        return trimmed;
    }

    private static List<String> values(final String value) {
        return Arrays.stream(value.split(","))
                .map(String::strip)
                .filter(each -> !each.isEmpty())
                .toList();
    }

    // A value for LIKE: its own ? (and, where wildcards aren't taken, *) escaped, as ES|QL's LIKE reads them.
    private static String likeEscaped(final String value, final boolean literal) {
        final String escaped = value.replace("\\", "\\\\").replace("?", "\\?");
        return literal
                ? escaped.replace("*", "\\*")
                : escaped;
    }

    // An ES|QL string, in double quotes.
    private static String string(final String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    // An ES|QL field name, quoted in backticks where it isn't plain.
    static String name(final String field) {
        return PLAIN_NAME.matcher(field).matches()
                ? field
                : "`" + field.replace("`", "``") + "`";
    }
}
