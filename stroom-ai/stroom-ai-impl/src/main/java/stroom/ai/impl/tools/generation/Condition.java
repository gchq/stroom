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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.sample.ToolJson;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/// A test on the record (or, with `for_each`, the item): give field or xpath and one of equals, one_of, matches,
/// starts_with, contains, present or in_dictionary; `not` for the test not to hold.
///
/// @param field        An input field, or a name from extract.
/// @param xpath        Or an XPath expression.
/// @param equalTo      `equals`: the value it is.
/// @param oneOf        `one_of`: the values it is one of.
/// @param matches      Regular expression (XPath flavour) it matches.
/// @param present      True: the field has a non-empty value; false: it does not.
/// @param inDictionary `in_dictionary`: the value is one of the lines of the Dictionary doc of this name (a list,
///                     one entry per line).
/// @param startsWith   `starts_with`: text the value starts with (exact, case-sensitive, as XPath's
///                     `starts-with()`).
/// @param contains     Text the value holds (exact, case-sensitive, as XPath's `contains()`).
/// @param not          True: the test must not hold (a field that is missing makes it hold, as XPath's
///                     `not(f = 'x')`); never with present, which says it with `present: false`.
/// @param scope        With for_each: `record` to test the record rather than the item.
public record Condition(String field,
                        String xpath,
                        String equalTo,
                        List<String> oneOf,
                        String matches,
                        Boolean present,
                        String inDictionary,
                        String startsWith,
                        String contains,
                        boolean not,
                        String scope) {

    /// The scopes a field may have with `for_each`.
    public static final List<String> SCOPES = List.of("record", "item");
    /// The keys a condition may have: what it tests (a field or an xpath), its one test, `not` and `scope`.
    public static final List<String> KEYS = List.of("field", "xpath", "equals", "one_of", "matches", "present",
            "in_dictionary", "starts_with", "contains", "not", "scope");

    // How [#neverTogether] joins the input to its two tests.
    private static final String CANT_BOTH = " can't both ";
    private static final List<String> TESTS = List.of("equals", "one_of", "matches", "in_dictionary", "starts_with",
            "contains");

    // A condition written as text, `name=value` or `name!=value` (the value optionally quoted): read only to show the
    // condition it would be, never accepted as one (other readers of a mapping's when take only objects).
    private static final Pattern SHORTHAND = ToolText.re(
            "\\s*([A-Za-z_][\\w.\\-]*)\\s*(!=|==|=)\\s*(?:\"([^\"=]*)\"|'([^'=]*)'|([^\"'=]*?))\\s*");

    /// @param json A condition as JSON-like values.
    /// @return It validated, with the model's own checks.
    /// @throws MappingValidationException if it doesn't validate.
    public static Condition fromJson(final Map<String, Object> json) {
        final ModelReader reader = new ModelReader();
        return reader.orThrow("Condition", read(reader, json, List.of()));
    }

    /// Reads one from JSON-like values: lax types, defaults and the model's own checks, every error collected.
    ///
    /// @param reader The reader, collecting the errors.
    /// @param input  The value given.
    /// @param loc    Where it is.
    /// @return It, or null (with the errors noted) if it doesn't validate.
    public static Condition read(final ModelReader reader, final Object input, final List<Object> loc) {
        if (input instanceof final String text) {
            // Chat 194: all 11 proposals' conditions written as "evt=logon"; the refusal now shows the form.
            reader.error(loc, "model_type", "Input should be a valid dictionary or instance of Condition: "
                                            + textHint(text), input);
            return null;
        }
        final Object data = spread(input);
        final ModelReader.Fields fields = reader.fields(data, loc, "Condition");
        if (fields == null) {
            return null;
        }
        final Condition condition = new Condition(fields.optionalString("field"), fields.optionalString("xpath"),
                fields.optionalString("equals"), fields.optionalStrings("one_of"), fields.optionalString("matches"),
                fields.optionalBool("present"), fields.optionalString("in_dictionary"),
                fields.optionalString("starts_with"), fields.optionalString("contains"), fields.bool("not", false),
                fields.optionalLiteral("scope", SCOPES));
        if (!fields.ok()) {
            return null;
        }
        if ((condition.field == null) == (condition.xpath == null)) {
            reader.valueError(loc, "A condition needs exactly one of field or xpath", input);
            return null;
        }
        final String called = MappingFacts.functionCall(condition.field == null
                ? ""
                : condition.field);
        if (called != null) {
            reader.valueError(loc, "A condition's field " + ToolText.repr(condition.field) + " " + called, input);
            return null;
        }
        final long tests = Stream.of(condition.equalTo, condition.oneOf, condition.matches, condition.present,
                condition.inDictionary, condition.startsWith, condition.contains).filter(test -> test != null).count();
        if (tests != 1) {
            reader.valueError(loc, "A condition needs exactly one of equals, one_of, matches, starts_with, contains, "
                                   + "present or in_dictionary", input);
            return null;
        }
        if (condition.not && condition.present != null) {
            reader.valueError(loc, "A condition's not can't go with present: present: false says a field has no "
                                   + "value", input);
            return null;
        }
        return condition;
    }

    /// Two of the conditions on the same input that can never hold together while it holds one value, as all of one
    /// rule's `when` (or one catalogue way's) must (a field holding several values can meet two equals at once, so
    /// callers warn, never refuse): two different equals, two starts_with neither of which starts with the other, an
    /// equals (or one_of) whose values another test on the input rules out, a test with a value beside `present:
    /// false`. Only these plain pairs are told; a matches or in_dictionary test is never judged. Seen in a SAP
    /// onboarding test (2026-12-11): a rule's two conditions on one field with different values, meant as either,
    /// took no record.
    ///
    /// @param when Conditions that must all hold.
    /// @return E.g. `col1 can't both be 'A' and be 'B'`; empty when no two are told to contradict.
    public static Optional<String> neverTogether(final List<Condition> when) {
        for (int first = 0; first < when.size(); first++) {
            for (int second = first + 1; second < when.size(); second++) {
                final Condition one = when.get(first);
                final Condition other = when.get(second);
                if (one.sameInput(other) && (one.excludes(other) || other.excludes(one))) {
                    return Optional.of(one.input() + CANT_BOTH + one.test() + " and " + other.test());
                }
            }
        }
        return Optional.empty();
    }

    /// @param neverTogether What [#neverTogether] says, e.g. `col1 can't both be 'A' and be 'B'`.
    /// @return It as said of a rule or way that can never match, e.g. `while col1 holds one value: it can't both be
    /// 'A' and be 'B'`: a field holding several values (a repeated element, an array, a duplicated key) can meet
    /// both.
    public static String whileOneValue(final String neverTogether) {
        final int at = neverTogether.indexOf(CANT_BOTH);
        return at < 0
                ? "while each field holds one value: " + neverTogether
                : "while " + neverTogether.substring(0, at) + " holds one value: it" + neverTogether.substring(at);
    }

    // Whether the other condition tests the same input as this one: the same field (or xpath), in the same scope.
    private boolean sameInput(final Condition other) {
        return Objects.equals(field, other.field) && Objects.equals(xpath, other.xpath)
               && Objects.equals(scope, other.scope);
    }

    // Whether, this condition holding, the other (on the same input) can't: told only of an equals or one_of (its
    // values all ruled out by the other), two starts_with, and present: false beside a test needing a value.
    private boolean excludes(final Condition other) {
        if (Boolean.FALSE.equals(present)) {
            return Boolean.TRUE.equals(other.present) || (!other.not && Stream.of(other.equalTo, other.startsWith,
                    other.contains).anyMatch(value -> value != null && !value.isEmpty()));
        }
        if (not || other.not && other.equalTo == null) {
            return false;
        }
        if (startsWith != null && other.startsWith != null) {
            return !startsWith.startsWith(other.startsWith) && !other.startsWith.startsWith(startsWith);
        }
        final List<String> values = equalTo != null
                ? List.of(equalTo)
                : oneOf;
        if (values == null || values.isEmpty()) {
            return false;
        }
        return values.stream().noneMatch(other::allows);
    }

    // Whether this condition (not negated, or a negated equals) can hold for the value; a test not told from a value
    // alone (matches, in_dictionary, present) is taken to.
    private boolean allows(final String value) {
        if (not) {
            return !value.equals(equalTo);
        }
        if (equalTo != null) {
            return equalTo.equals(value);
        }
        if (oneOf != null) {
            return oneOf.contains(value);
        }
        if (startsWith != null) {
            return value.startsWith(startsWith);
        }
        if (contains != null) {
            return value.contains(contains);
        }
        // matches, in_dictionary, present: true; not judged.
        return true;
    }

    // The input as a refusal names it.
    private String input() {
        return (field != null
                ? field
                : xpath) + ("record".equals(scope)
                ? " (of the record)"
                : "");
    }

    // The test as a refusal says it, after "can't both".
    private String test() {
        final String negation = not
                ? "not "
                : "";
        if (equalTo != null) {
            return negation + "be '" + equalTo + "'";
        }
        if (oneOf != null) {
            return negation + "be one of '" + String.join("', '", oneOf) + "'";
        }
        if (startsWith != null) {
            return negation + "start with '" + startsWith + "'";
        }
        if (contains != null) {
            return negation + "contain '" + contains + "'";
        }
        if (matches != null) {
            return negation + "match " + matches;
        }
        if (inDictionary != null) {
            return negation + "be in the dictionary " + inDictionary;
        }
        return Boolean.TRUE.equals(present)
                ? "have a value"
                : "be empty";
    }

    /// @param text A condition given as text.
    /// @return What a condition is, with the one the text would be when it reads as `name=value` or `name!=value`.
    static String textHint(final String text) {
        final String form = "a condition is an object {field (or xpath), <one test>}, the test one of equals, one_of, "
                            + "matches, starts_with, contains, present or in_dictionary";
        final Matcher matcher = SHORTHAND.matcher(text);
        if (!matcher.matches()) {
            return form + ", e.g. {\"field\": \"<field>\", \"equals\": \"<value>\"}";
        }
        final Map<String, Object> condition = shorthand(text).orElseThrow();
        if (condition.containsKey("present")) {
            return form + ", e.g. " + ToolJson.dumps(condition) + " for a field with no value";
        }
        return form + ": " + ToolJson.dumps(text) + " is " + ToolJson.dumps(condition);
    }

    /// Reads a condition written as text, `name=value` or `name!=value` (the value optionally quoted), as the object
    /// it would be: only to show a model the form, never accepted as a condition.
    ///
    /// @param text A condition given as text, e.g. `evt=logon`.
    /// @return The condition it would be, e.g. `{field: evt, equals: logon}` (`{field, present: false}` for no
    /// value), or empty if the text isn't written so.
    public static Optional<Map<String, Object>> shorthand(final String text) {
        final Matcher matcher = SHORTHAND.matcher(text);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        final String value = Stream.of(matcher.group(3), matcher.group(4), matcher.group(5))
                .filter(group -> group != null)
                .findFirst()
                .orElse("");
        final Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("field", matcher.group(1));
        if (value.isEmpty()) {
            condition.put("present", false);
            return Optional.of(condition);
        }
        condition.put("equals", value);
        if ("!=".equals(matcher.group(2))) {
            condition.put("not", true);
        }
        return Optional.of(condition);
    }

    // Seen: "matches": {"value": "Event: \\[User\\]", "xpath": "/Event/EventData/Data"}. The test's value and its
    // input given together: the same condition, spread out.
    @SuppressWarnings("unchecked")
    private static Object spread(final Object input) {
        if (!(input instanceof Map)) {
            return input;
        }
        Map<String, Object> data = (Map<String, Object>) input;
        for (final String test : TESTS) {
            if (data.get(test) instanceof final Map<?, ?> given) {
                Object value = null;
                for (final String key : List.of("value", "values", "regex", "pattern", test)) {
                    if (given.containsKey(key)) {
                        value = given.get(key);
                        break;
                    }
                }
                final Map<String, Object> spread = new LinkedHashMap<>(data);
                spread.put(test, value);
                for (final String key : List.of("field", "xpath", "scope")) {
                    if (given.containsKey(key) && data.get(key) == null) {
                        spread.put(key, given.get(key));
                    }
                }
                data = spread;
            }
        }
        return data;
    }

    /// @param mode How to write it.
    /// @return It as JSON, as the mode says, keys in the model's field order.
    public Map<String, Object> toJson(final DumpMode mode) {
        return mode.builder()
                .put("field", field, null)
                .put("xpath", xpath, null)
                .put("equals", equalTo, null)
                .put("one_of", oneOf, null)
                .put("matches", matches, null)
                .put("present", present, null)
                .put("in_dictionary", inDictionary, null)
                .put("starts_with", startsWith, null)
                .put("contains", contains, null)
                .put("not", not, false)
                .put("scope", scope, null)
                .build();
    }
}
