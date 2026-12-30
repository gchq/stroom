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

package stroom.widget.quickfilter.client;

import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.ConditionSet;
import stroom.util.shared.NullSafe;
import stroom.util.shared.filter.FilterFieldDefinition;
import stroom.widget.util.client.HtmlBuilder;
import stroom.widget.util.client.HtmlBuilder.Attribute;
import stroom.widget.util.client.HtmlTableBuilder;
import stroom.widget.util.client.HtmlTableCell;
import stroom.widget.util.client.SafeHtmlUtil;

import com.google.gwt.safehtml.shared.SafeHtml;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class QuickFilterTooltipUtil {

    public static SafeHtml createTooltip(final String header,
                                         final String quickFilterHelpUrl) {
        return createTooltip(header, Collections.emptyList(), quickFilterHelpUrl);
    }

    public static SafeHtml createTooltip(final String header,
                                         final List<FilterFieldDefinition> fieldDefinitions,
                                         final String quickFilterHelpUrl) {

        return createTooltip(header, null, fieldDefinitions, quickFilterHelpUrl);
    }

    public static SafeHtml createTooltip(final String header,
                                         final Consumer<HtmlTableBuilder> preambleBuilder,
                                         final List<FilterFieldDefinition> fieldDefinitions,
                                         final String quickFilterHelpUrl) {
        return createTooltip(header, preambleBuilder, fieldDefinitions, null, quickFilterHelpUrl);
    }

    /**
     * @param supportedConditions the conditions this surface's fields declare, used to hide the
     *                            match types it would reject. Null shows every match type.
     */
    public static SafeHtml createTooltip(final String header,
                                         final Consumer<HtmlTableBuilder> preambleBuilder,
                                         final List<FilterFieldDefinition> fieldDefinitions,
                                         final ConditionSet supportedConditions,
                                         final String quickFilterHelpUrl) {

        final String defaultFieldNames = getDefaultFieldNamesInfo(fieldDefinitions);

        final String description = "By default matches on " +
                                   (defaultFieldNames != null
                                           ? defaultFieldNames + " "
                                           : "") +
                                   "where the values contain the text input, ignoring case.";
        // All this help content needs to match what the server actually does. The authority is
        // "The grammar of a filter" section of stroom-query-language/docs/types-and-comparisons.md,
        // which FilterReader reads by, for the match types below, and the surface's ConditionSet
        // for whether the resulting condition is honoured.
        //
        // The two can disagree, and since the capability check was armed a disagreement is a
        // rejection rather than an empty grid - so a row shown here for a condition the surface
        // does not declare is actively misleading. Callers that know their surface's conditions
        // pass them in; callers that pass null get every row, which is the old behaviour.
        final HtmlTableBuilder tb = new HtmlTableBuilder();
        tb.row(HtmlTableCell.header(header, 2));
        tb.row(HtmlTableCell.data(description, 2));
        tb.row(HtmlTableCell.data("Spaces separate terms, and every term must match. Quotes keep a space in "
                                  + "a value, as in \"failed login\".", 2));
        tb.row(HtmlTableCell.data("'and', 'or', 'not' and brackets combine terms: 'not' first, then 'or', "
                                  + "then 'and', so 'a b or c' is 'a and (b or c)'. To find one of the "
                                  + "words itself, quote it.", 2));

        // Add the supplied pre-amble
        if (preambleBuilder != null) {
            preambleBuilder.accept(tb);
        }

        // Adds a break at the end if there are fields
        addFieldInfo(fieldDefinitions, tb);

        tb.row(HtmlTableCell.header("Example input"), HtmlTableCell.header("Match type"));
        addMatchTypeRow(tb, supportedConditions, Condition.CONTAINS,
                "abc", "Default contains matching. (matches 'xxabcxx').");
        // '~' is rewritten to a regex at parse time, so it is offered wherever regex is.
        addMatchTypeRow(tb, supportedConditions, Condition.MATCHES_REGEX,
                "~abc", "Characters anywhere (in order) matching (matches 'xxaxxbxxcxx').");
        addMatchTypeRow(tb, supportedConditions, Condition.MATCHES_REGEX,
                "/ab.c", "Regular expression matching (matches 'xxabxcxx').");
        addMatchTypeRow(tb, supportedConditions, Condition.WORD_BOUNDARY,
                "?ABC", "Word boundary matching (matches 'AlphaBravoCharlie').");
        addMatchTypeRow(tb, supportedConditions, Condition.EQUALS,
                "=abc", "Exact match (matches 'abc').");
        addMatchTypeRow(tb, supportedConditions, Condition.ENDS_WITH,
                "$abc", "Suffix match (matches 'xxxabc')");
        addMatchTypeRow(tb, supportedConditions, Condition.STARTS_WITH,
                "^abc", "Prefix match (matches 'abcxxx').");
        addMatchTypeRow(tb, supportedConditions, Condition.GREATER_THAN,
                ">5", "After in order, as are '>=5', '<5' and '<=5'. Numbers, true and false "
                      + "are compared as values.");
        addMatchTypeRow(tb, supportedConditions, Condition.EQUALS_CASE_SENSITIVE,
                "==abc", "Exact match with case. '=+', '=^', '=$' and '=/' are contains, prefix, "
                         + "suffix and regular expression with case.");
        // Negation wraps the term in a NOT operator rather than being a condition of its own, so
        // it is available wherever the condition it negates is.
        addMatchTypeRow(tb, supportedConditions, Condition.CONTAINS,
                "!abc", "Negated match (does not match values containing 'abc'). " +
                        "Can be used with other match types, e.g. '!=abc'.");
        tb.row("\\=abc", "'\\' makes the next character part of the value (matches 'xx=abcxx').");

        if (NullSafe.hasItems(fieldDefinitions)) {
            //noinspection SimplifyStreamApiCallChains // Cos GWT
            final List<String> qualifiedFields = fieldDefinitions.stream()
                    .filter(filterFieldDefinition -> !filterFieldDefinition.isDefaultField())
                    .map(FilterFieldDefinition::getFilterQualifier)
                    .sorted()
                    .collect(Collectors.toList());

            if (!qualifiedFields.isEmpty()) {
                tb
                        .row()
                        .row(qualifiedFields.get(0)
                             + ":abc",
                                "Named field matching (using above match types on field '"
                                + qualifiedFields.get(0) + "').");
            }
        }

        tb
                .row()
                .row(HtmlTableCell.header("Examples", 2));

        addFieldExamples(fieldDefinitions, tb);

        if (NullSafe.isNonBlankString(quickFilterHelpUrl)) {
            final HtmlBuilder hb = new HtmlBuilder();
            hb.appendTrustedString("For more information see the ");
            hb.appendLink(quickFilterHelpUrl, "quick filter documentation");
            hb.appendTrustedString(".");

            tb
                    .row()
                    .row(HtmlTableCell.data(hb.toSafeHtml(), 2));
        }

        final HtmlBuilder htmlBuilder = new HtmlBuilder();
        htmlBuilder.div(tb::write, Attribute.className("info-table"));
        return htmlBuilder.toSafeHtml();
    }

    private static void addMatchTypeRow(final HtmlTableBuilder tb,
                                       final ConditionSet supportedConditions,
                                       final Condition condition,
                                       final String example,
                                       final String description) {
        if (supportedConditions == null || supportedConditions.supportsCondition(condition)) {
            tb.row(example, description);
        }
    }

    private static String getDefaultFieldNamesInfo(final List<FilterFieldDefinition> fieldDefinitions) {
        if (fieldDefinitions != null) {
            final List<String> fieldNames = fieldDefinitions.stream()
                    .filter(FilterFieldDefinition::isDefaultField)
                    .map(FilterFieldDefinition::getDisplayName)
                    .map(str -> "\"" + str + "\"")
                    .collect(Collectors.toList());
            if (fieldNames.isEmpty()) {
                return null;
            } else if (fieldNames.size() == 1) {
                return "field " + fieldNames.get(0);
            } else if (fieldNames.size() == 2) {
                return "fields " + fieldNames.get(0) + " or " + fieldNames.get(1);
            } else {
                return "fields "
                       + String.join(", ", fieldNames.subList(0, fieldNames.size() - 1))
                       + " or "
                       + fieldNames.get(fieldNames.size() - 1);
            }
        } else {
            return null;
        }
    }

    private static void addFieldInfo(final List<FilterFieldDefinition> fieldDefinitions,
                                     final HtmlTableBuilder tb) {
        if (fieldDefinitions != null && !fieldDefinitions.isEmpty()) {
            tb.row();

            tb.row(HtmlTableCell.header("Filterable fields"), HtmlTableCell.header("Field qualifier"));

            fieldDefinitions.forEach(fieldDefinition -> {
                final String suffix = fieldDefinition.isDefaultField()
                        ? " (Default)"
                        : "";
                final SafeHtml value = new HtmlBuilder()
                        .code(hb -> hb.append(fieldDefinition.getFilterQualifier()))
                        .italic(suffix)
                        .toSafeHtml();
                tb.row(SafeHtmlUtil.from(fieldDefinition.getDisplayName()), value);
            });
        }
    }

    private static void addFieldExamples(final List<FilterFieldDefinition> fieldDefinitions,
                                         final HtmlTableBuilder tb) {
        tb
                .row("abc \"d ef\"",
                        "Matches default field(s) with values containing 'abc' AND 'd ef'.");


        if (fieldDefinitions != null && !fieldDefinitions.isEmpty()) {
            final List<String> qualifiers = fieldDefinitions.stream()
                    .filter(filterFieldDefinition -> !filterFieldDefinition.isDefaultField())
                    .map(FilterFieldDefinition::getFilterQualifier)
                    .sorted()
                    .collect(Collectors.toList());

            if (qualifiers.size() == 1) {

                tb
                        .row(
                                "/abc " + qualifiers.get(0) + ":^def",
                                "Matches default field(s) with regex 'abc' " +
                                "and " + qualifiers.get(0) + " field values that start with 'def'");
            } else if (qualifiers.size() > 1) {
                tb
                        .row(
                                "/abc " + qualifiers.get(0) + ":^def",
                                "Matches default field(s) with regex 'abc' " +
                                "and " + qualifiers.get(0) + " field values that start with 'def'")
                        .row(

                                qualifiers.get(0) + ":\"ab c\" "
                                + qualifiers.get(1) + ":/(def|xyz)",
                                "Matches " + qualifiers.get(0) + " field values which contain 'ab c' and "
                                + qualifiers.get(1) + " field values which matches " +
                                "regex '(def|xyz)'")
                        .row(
                                "" + qualifiers.get(0) + ":?ABC "
                                + qualifiers.get(1) + ":!/def",
                                "Matches " + qualifiers.get(0)
                                + " field values with word first letters A, B, C " +
                                "and " + qualifiers.get(1) + " field values that " +
                                "don't match regex 'def'");
            }
        }
    }
}
