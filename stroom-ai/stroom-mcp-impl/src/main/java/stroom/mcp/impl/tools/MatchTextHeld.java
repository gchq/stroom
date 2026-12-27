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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueKept;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.draft.CheckedRecords;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.VendorCode;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The codes a confirmed event type's way recognises its records by, inside a longer text (a `contains`,
/// `starts_with` or `matches` test, e.g. `body contains 'SSLVPN LOGIN'`), that no event of those records holds: a
/// problem the build must fix, as the records' own identifying code would otherwise be in no event (a splitter
/// leaving a vendor header `default SSLVPN LOGIN 58735 0` unread in `body`, every rule testing it).
///
/// Only code-like words of the tested text count ([#codes]): words of three or more characters with no lower-case
/// letter and at least one upper-case letter or digit (`SSLVPN`, `LOGIN_FAILED`, `4625`). Prose a way matches by
/// (`contains 'Accepted password'`) says no more than the event's type and outcome do, so it is never asked for.
/// A code counts only in the records whose tested text holds it as a word, and is held when some value the record's
/// rule writes (a field read by its or the common entries, a fixed value, its Data list) holds it as a word. An
/// `equals` or `one_of` test of a field of its own is [VendorCodeKept]'s; `not` tests, the build's source type
/// field, drop rules, the catch-all and event types read back from an existing pipeline are left out, as there.
final class MatchTextHeld {

    /// The draft's key for the problems ([#problems]) build_translation_xslt refuses it for until they are fixed.
    static final String KEY = "must_fix";

    // A word, as codes are told apart: underscores join (LOGIN_FAILED is one word, LOGIN not in it).
    private static final Pattern WORD = Pattern.compile("[A-Za-z0-9_]+");
    // A regex escape naming a class or anchor (\\d, \\s, \\b): never part of a code.
    private static final Pattern ESCAPE = Pattern.compile("\\\\[A-Za-z]");
    private static final int CODE_LENGTH = 3;

    private MatchTextHeld() {
        // Static only.
    }

    /// @param checked   The sample's records, as the mapping reads them.
    /// @param catalogue The build's catalogue, or null when it has none.
    /// @param scope     The build's (or its group's) source type scope, or null for none.
    /// @return A problem per rule taking a confirmed event type's records whose events hold none of a code its way
    /// tests the records' text for, naming the rule, the codes, the field and what to do; none without a catalogue.
    static List<String> problems(final CheckedRecords checked,
                                 final Catalogue catalogue,
                                 final SourceTypeScope scope) {
        final TranslationMapping mapping = checked.mapping();
        if (catalogue == null || checked.size() == 0 || NullSafe.isNonBlankString(mapping.forEach())) {
            return List.of();
        }
        final IntPredicate inScope = ConfirmedEventTypes.inScope(checked, scope);
        // By rule, then by tested field and code: the records holding the code in the text, and those whose events
        // hold it too.
        final Map<String, Map<Tested, Count>> byRule = new LinkedHashMap<>();
        for (final EventType type : catalogue.eventTypes()) {
            if (!type.confirmed() || type.drop() || EventType.EXISTING_PIPELINE.equals(type.basis())) {
                continue;
            }
            for (final Way way : type.recognisedBy()) {
                final List<Condition> tests = way.when().stream()
                        .filter(condition -> testsWithin(condition, catalogue))
                        .toList();
                if (!tests.isEmpty()) {
                    counted(checked, way, tests, inScope, byRule);
                }
            }
        }
        final List<String> out = new ArrayList<>();
        byRule.forEach((rule, counts) -> {
            final Map<String, Set<String>> unheld = new LinkedHashMap<>();
            counts.forEach((tested, count) -> {
                if (count.seen > 0 && count.held == 0) {
                    unheld.computeIfAbsent(tested.field(), k -> new LinkedHashSet<>()).add(tested.code());
                }
            });
            unheld.forEach((field, codes) -> out.add(problem(rule, field, codes)));
        });
        return out;
    }

    /// @param literal The text a condition tests for (a `matches` regex too).
    /// @return Its code-like words, in order, each once: three or more characters of letters, digits and
    /// underscores, no lower-case letter, at least one upper-case letter or digit (a regex's escapes such as `\d`
    /// left out).
    static List<String> codes(final String literal) {
        if (literal == null) {
            return List.of();
        }
        final Set<String> out = new LinkedHashSet<>();
        final Matcher words = WORD.matcher(ESCAPE.matcher(literal).replaceAll(" "));
        while (words.find()) {
            final String word = words.group();
            if (word.length() >= CODE_LENGTH && word.chars().noneMatch(Character::isLowerCase)
                && word.chars().anyMatch(c -> Character.isUpperCase(c) || Character.isDigit(c))) {
                out.add(word);
            }
        }
        return new ArrayList<>(out);
    }

    // A test for text within a field's value, of a field that isn't the build's source type field.
    private static boolean testsWithin(final Condition condition, final Catalogue catalogue) {
        return condition.field() != null && condition.xpath() == null && !condition.not()
               && !VendorCode.isSourceTypeField(condition.field(), catalogue)
               && !codes(literal(condition)).isEmpty();
    }

    private static String literal(final Condition condition) {
        if (condition.contains() != null) {
            return condition.contains();
        }
        if (condition.startsWith() != null) {
            return condition.startsWith();
        }
        return condition.matches();
    }

    // The way's records, each followed to the rule taking it: for each code of each test found in the record's text,
    // whether a value the rule writes holds it.
    private static void counted(final CheckedRecords checked,
                                final Way way,
                                final List<Condition> tests,
                                final IntPredicate inScope,
                                final Map<String, Map<Tested, Count>> byRule) {
        final TranslationMapping mapping = checked.mapping();
        for (int n = 0; n < checked.size(); n++) {
            if (inScope != null && !inScope.test(n) || !Boolean.TRUE.equals(checked.holds(way.when(), n))) {
                continue;
            }
            final String ruleName = checked.ruleOf(n);
            final EventRule rule = ruleName == null
                    ? null
                    : CatalogueKept.rule(mapping, ruleName);
            if (rule == null || rule.catchAll() || rule.drop()) {
                continue;
            }
            final List<String> written = written(checked, mapping, rule, n);
            for (final Condition test : tests) {
                final String text = valueOf(checked, n, test.field());
                if (text == null) {
                    continue;
                }
                for (final String code : codes(literal(test))) {
                    if (holdsWord(text, code)) {
                        final Count count = byRule.computeIfAbsent(rule.name(), k -> new LinkedHashMap<>())
                                .computeIfAbsent(new Tested(test.field(), code), k -> new Count());
                        count.seen++;
                        if (written.stream().anyMatch(value -> holdsWord(value, code))) {
                            count.held++;
                        }
                    }
                }
            }
        }
    }

    // The values the rule writes for a record: the fields its and the common entries read, their fixed values, and
    // the fields its Data list names.
    private static List<String> written(final CheckedRecords checked,
                                        final TranslationMapping mapping,
                                        final EventRule rule,
                                        final int n) {
        final List<FieldMapping> entries = new ArrayList<>(rule.fields());
        entries.addAll(NullSafe.list(mapping.common()));
        final List<String> out = new ArrayList<>();
        for (final FieldMapping entry : entries) {
            if (entry.value() != null) {
                out.add(entry.value());
            }
            final List<String> inputs = new ArrayList<>(NullSafe.list(entry.anyOf()));
            if (entry.field() != null) {
                inputs.add(entry.field());
            }
            inputs.forEach(field -> addValue(out, valueOf(checked, n, field)));
        }
        rule.data().forEach(field -> addValue(out, valueOf(checked, n, field)));
        return out;
    }

    private static void addValue(final List<String> values, final String value) {
        if (value != null) {
            values.add(value);
        }
    }

    // A field's value in a record: the extracted value of that name, else the record's own.
    private static String valueOf(final CheckedRecords checked, final int n, final String field) {
        final Map<String, String> extracted = checked.extracted(n);
        final String value = extracted == null
                ? null
                : extracted.get(field);
        return value != null
                ? value
                : LocalCheck.valueOf(checked.record(n), field);
    }

    // Whether the text holds the code as a whole word.
    private static boolean holdsWord(final String text, final String code) {
        int at = text.indexOf(code);
        while (at >= 0) {
            final int end = at + code.length();
            final boolean startsWord = at == 0 || !isWordChar(text.charAt(at - 1));
            if (startsWord && (end == text.length() || !isWordChar(text.charAt(end)))) {
                return true;
            }
            at = text.indexOf(code, at + 1);
        }
        return false;
    }

    private static boolean isWordChar(final char c) {
        return c == '_' || c < 128 && Character.isLetterOrDigit(c);
    }

    private static String problem(final String rule, final String field, final Set<String> codes) {
        return "[" + rule + "] the catalogue recognises its records by " + String.join(", ", codes.stream()
                .map(ToolText::repr).toList()) + " in '" + field + "', which no event of them holds: "
               + "read that part of '" + field + "' into a field of its own (e.g. an extract splitting its header) "
               + "and write it as Data";
    }


    // --------------------------------------------------------------------------------


    // A code a way tests a field's text for.
    private record Tested(String field, String code) {

    }


    // --------------------------------------------------------------------------------


    // The records holding a code in the tested text, and those whose events hold it too.
    private static final class Count {

        private int seen;
        private int held;
    }
}
