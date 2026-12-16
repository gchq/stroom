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
import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.HeldText;
import stroom.ai.impl.tools.sample.JsonFieldNames;
import stroom.ai.impl.tools.sample.NameValueLists;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// How the translation generator writes each kind of XPath expression, one method each. The XSLT reader ([XsltReader])
/// reads an XSLT back with patterns made by calling these same functions with slots, so the reader follows whatever the
/// generator writes (asked for by the user: one definition, not two that drift apart).
public final class XPathText {

    /// Epoch values other than milliseconds, to milliseconds: seconds (a fraction kept), microseconds and
    /// nanoseconds, cut to the millisecond; and Windows FILETIME (100 ns ticks since 1601-01-01).
    public static final Map<String, String> EPOCH_SCALE = Map.of("epoch_s", "* 1000", "epoch_us", "div 1000",
            "epoch_ns", "div 1000000", "windows_filetime", "div 10000 - 11644473600000");
    /// The epoch time formats (FILETIME among them: a number, converted as they are).
    public static final List<String> EPOCH_FORMATS = List.of("epoch_ms", "epoch_s", "epoch_us", "epoch_ns",
            "windows_filetime");
    /// XML's white space (space, tab, new line, CR) as a regex character class's content: what XPath's `\s` and
    /// normalize-space() take.
    public static final String XML_SPACE = " \\t\\n\\r";
    /// Transforms worth a function of their own when repeated; lower, upper and trim are one XPath call already.
    public static final List<String> FUNCTION_TRANSFORMS = List.of("strip_domain", "domain", "digits");

    // The control characters no XML 1.0 text holds.
    // A predicate's attribute, with or without a prefix: read by local name in held XML.
    private static final Pattern PREDICATE_ATTRIBUTE = Pattern.compile("\\[\\s*@(?:(?:[\\w.-]+|\\*):)?([\\w.-]+)");
    private static final Pattern XML_10_FORBIDDEN = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]");

    private XPathText() {
        // Static only.
    }

    /// @param text Text.
    /// @return It as an XPath string literal, a quote in it doubled: `'o''neil'`; without the control characters
    /// XML 1.0 can't hold (all but tab, new line and CR), which the XSLT can't hold either (found testing awkward
    /// values, 2026-11-18: a source type's value holding a form feed made its group's XSLT not well-formed).
    public static String literal(final String text) {
        return "'" + literalText(text).replace("'", "''") + "'";
    }

    /// @param text Text.
    /// @return The text an XPath literal of it ([#literal(String)]) holds: without the control characters XML 1.0
    /// can't hold.
    public static String literalText(final String text) {
        return XML_10_FORBIDDEN.matcher(text).replaceAll("");
    }

    /// @param key A JSON key, its white space normalised ([FieldNames]).
    /// @return The step to it among a JSON object's members, its key read normalised (`*[normalize-space(@key)='x']`):
    /// a key padded or spaced in the records (` x `) is read by its normalised name (decided by the user 2026-12-13).
    public static String jsonKeyStep(final String key) {
        return "*[normalize-space(@key)=" + literal(key) + "]";
    }

    /// @param key A JSON key, exactly as the records spell it.
    /// @return The step to it among a JSON object's members, its key read as spelt (`*[@key=' x ']`): one of two keys
    /// whose names normalise alike ([TranslationMapping#rawNames()]).
    public static String exactJsonKeyStep(final String key) {
        return "*[@key=" + literal(key) + "]";
    }

    /// @param name A Data Splitter data element's name, its white space normalised ([FieldNames]).
    /// @return The step to it, its name read normalised (`data[normalize-space(@name)='x']`).
    public static String dataStep(final String name) {
        return "data[normalize-space(@name)=" + literal(name) + "]";
    }

    /// @param name A Data Splitter data element's name, exactly as Stroom writes it.
    /// @return The step to it, its name read as written (`data[@name='x']`).
    public static String exactDataStep(final String name) {
        return "data[@name=" + literal(name) + "]";
    }

    /// @param kind      The mapping's input: `data_splitter`, `json`, `xml` or `xml_fragments`.
    /// @param fieldName An input field.
    /// @return The field as the parser presents it: a Data Splitter's data element (its value; a name holding a slash
    /// read as one element so named or as nested ones, whichever the record has), a JSON key (a dotted path of keys),
    /// or an XML path as given. A Data Splitter's names and a JSON input's keys are read with their white space
    /// normalised ([FieldNames]), as the tools name the records' fields.
    public static String fieldText(final String kind, final String fieldName) {
        if ("data_splitter".equals(kind)) {
            final List<String> names = ToolText.split(fieldName, "/");
            if (names.size() == 1) {
                return nestedDataText(names) + "/@value";
            }
            // A name holding a slash: one data element so named (a CSV heading `src/ip`), or data nested in data
            // (a keyed line's `SYSCALL/exe`, a hand-written converter's groups). The mapping doesn't say which, so
            // both are read: only one is in a record (found in the audit of 2026-11-26: a heading's slash was read
            // as nesting, and its value as nothing).
            return "(" + dataStep(fieldName) + " | " + nestedDataText(names) + ")/@value";
        }
        if ("json".equals(kind)) {
            return JsonFieldNames.keys(fieldName).stream()
                    .map(XPathText::jsonKeyStep)
                    .collect(Collectors.joining("/"));
        }
        return fieldName;
    }

    /// [#fieldText(String, String)] for a mapping's field: a name the mapping's `columns` give a position read as
    /// the record's data element at that position (`data[57]/@value`), which a positional Data Splitter writes with
    /// no name; one of fields whose names normalise alike read by its name as spelt ([RawNames]).
    ///
    /// @param mapping   The mapping.
    /// @param fieldName An input field.
    /// @return The field as the parser presents it.
    public static String fieldText(final TranslationMapping mapping, final String fieldName) {
        final int column = "data_splitter".equals(mapping.input())
                ? mapping.columns().indexOf(fieldName)
                : -1;
        if (column >= 0) {
            return "data[" + (column + 1) + "]/@value";
        }
        final String raw = RawNames.read(mapping, fieldName);
        return raw != null
                ? raw
                : fieldText(mapping.input(), fieldName);
    }

    /// @param names A Data Splitter field's names, the outermost first.
    /// @return The data element they name, each nested in the one before it.
    public static String nestedDataText(final List<String> names) {
        return names.stream()
                .map(XPathText::dataStep)
                .collect(Collectors.joining("/"));
    }

    /// @param source An input.
    /// @return A key for a lookup or a dictionary: the input's first value, as a string.
    public static String keyText(final String source) {
        return "string((" + source + ")[1])";
    }

    /// @param mapName A reference data map.
    /// @param key     The key's expression.
    /// @param path    The path below the value found, or null.
    /// @return A reference data lookup, and the path below the value it finds (its elements are in no namespace).
    public static String lookupText(final String mapName, final String key, final String path) {
        final String found = "stroom:lookup(" + literal(mapName) + ", " + key + ")";
        if (path == null || path.isEmpty()) {
            return found;
        }
        final String steps = ToolText.split(ToolText.strip(path, "/"), "/").stream()
                .filter(step -> !step.isEmpty())
                .map(step -> step.contains(":") || step.startsWith("@") || ".".equals(step) || "*".equals(step)
                        ? step
                        : "*:" + step)
                .collect(Collectors.joining("/"));
        return found + "//" + steps;
    }

    /// @param variable The stylesheet variable holding a dictionary.
    /// @param key      The key's expression.
    /// @return A value looked up in a dictionary of key=value lines.
    public static String dictionaryLookupText(final String variable, final String key) {
        return "$" + variable + "?(" + key + ")";
    }

    /// @param name A Dictionary doc's name.
    /// @param kind `map` for its key=value lines, or `set` for the list of its lines.
    /// @return The stylesheet variable's expression holding it.
    public static String dictionaryText(final String name, final String kind) {
        final String lines = "tokenize(stroom:dictionary(" + literal(name) + "), '\\r?\\n')";
        if ("map".equals(kind)) {
            return "map:merge(for $line in " + lines + "[contains(., '=')] return map{normalize-space("
                   + "substring-before($line, '=')): normalize-space(substring-after($line, '='))})";
        }
        return lines + " ! normalize-space(.)";
    }

    /// @param source A single-valued input where only whether it has a value matters (a test, a map key).
    /// @return The input, trimmed. Told from the trim transform by its `[1]`: that reads the input's first value,
    /// this the input itself.
    public static String hasValueText(final String source) {
        return "normalize-space(" + source + ")";
    }

    /// @param sources Inputs.
    /// @return The first of them with a value.
    public static String anyOfText(final List<String> sources) {
        return anyOfText(sources, "");
    }

    /// @param sources Inputs.
    /// @param nil     The predicate leaving out the mapping's nil values (`[not(normalize-space(.) = ('-'))]`), or
    ///                empty.
    /// @return The first of them with a value that isn't a nil value. Seen in Ask Stroom AI: with the nil values
    /// left out after the first was picked, a '-' in the first column hid a real value in the next.
    public static String anyOfText(final List<String> sources, final String nil) {
        return "(" + String.join(", ", sources) + ")[normalize-space(.)]" + nil + "[1]";
    }

    /// @param sources   The fields' selectors, in order.
    /// @param separator What goes between their values.
    /// @return Each one's first value that has text, joined with the separator: empty when none has one, as an
    /// empty input is.
    public static String joinText(final List<String> sources, final String separator) {
        return joinText(sources, separator, "");
    }

    /// @param sources   The fields' selectors, in order.
    /// @param separator What goes between their values.
    /// @param nil       The predicate leaving out the mapping's nil values, or empty.
    /// @return Each one's first value that has text and isn't a nil value, joined with the separator: empty when
    /// none has one, as an empty input is.
    public static String joinText(final List<String> sources, final String separator, final String nil) {
        return "string-join((" + sources.stream()
                .map(source -> "(" + source + ")[normalize-space(.)]" + nil + "[1]")
                .collect(Collectors.joining(", ")) + "), " + literal(separator) + ")";
    }

    /// @param mapReference The xsl:map variable, e.g. `$action_to_success`.
    /// @param key          The key's expression.
    /// @param defaultValue The default, or null.
    /// @return A value looked up in an xsl:map (an empty input gives no value, not an error), else the default.
    public static String mapLookupText(final String mapReference, final String key, final String defaultValue) {
        final String lookup = mapReference + "?(" + key + ")";
        return defaultValue != null
                ? "(" + lookup + ", " + literal(defaultValue) + ")[1]"
                : lookup + "[1]";
    }

    /// @param mapReference The xsl:map variable, e.g. `$organisation_to_organisation`.
    /// @param key          The key's expression.
    /// @return A value looked up in an xsl:map, else the key itself, as read (`keep_unmapped`): an empty input gives
    /// no value.
    public static String mapLookupElseReadText(final String mapReference, final String key) {
        return "(" + mapReference + "?(" + key + "), " + key + ")[1]";
    }

    /// @param key       The key's expression.
    /// @param match     A key of the map.
    /// @param out       Its value.
    /// @param otherwise What follows.
    /// @return One key of a value map written inline: if the input is the key, its value, else what follows.
    public static String mapStepText(final String key, final String match, final String out, final String otherwise) {
        return "if (" + key + " = " + literal(match) + ") then " + literal(out) + " else " + otherwise;
    }

    /// @param has          The test that the input has a value.
    /// @param expression   The value.
    /// @param defaultValue The default.
    /// @return A value, or the default when the input has none.
    public static String defaultText(final String has, final String expression, final String defaultValue) {
        return "if (" + has + ") then " + expression + " else " + literal(defaultValue);
    }

    /// @param text  The text an extraction reads.
    /// @param regex Its regex.
    /// @param flags Its flags, or null.
    /// @return The extraction's analyze-string() of the text.
    public static String partsText(final String text, final String regex, final String flags) {
        return "analyze-string(string(" + text + "[1]), " + literal(regex) + (flags != null && !flags.isEmpty()
                ? ", " + literal(flags)
                : "") + ")";
    }

    /// @param parts The extraction's analyze-string() result.
    /// @param nr    The group's number.
    /// @return One regex group of it.
    public static String groupText(final String parts, final Object nr) {
        return parts + "/fn:match//fn:group[@nr=" + nr + "]";
    }

    /// @param before The regex before the key.
    /// @param after  The regex after it.
    /// @param flags  The regex flags, or null.
    /// @return The body of a key=value function: the first group of the regex, the key put between before and after.
    public static String keyedText(final String before, final String after, final String flags) {
        return "for $g in (analyze-string(string($text[1]), concat(" + literal(before) + ", $key, " + literal(after)
               + ")" + (flags != null && !flags.isEmpty()
                ? ", " + literal(flags)
                : "") + ")//fn:group[@nr=1])[1] return string($g)";
    }

    /// The step reading a JSON field's values one by one: an array's items (Stroom's JSON as XML gives an array's
    /// items run together as its text), any other value itself. Items that are objects or arrays are one item each,
    /// their own text run together. The body of the values function ([#VALUES_FUNCTION]); written inline in a
    /// condition's test by the generator before 2026-12-09, so XSLTs promoted then still hold it (the reader takes it
    /// off as it does the call).
    public static final String ITEMS_STEP = "/(if (self::*:array) then * else .)";
    /// The generator's function giving a JSON field's values one by one ([#ITEMS_STEP]), blanks left out:
    /// `mcp:values($field)`, declared in the XSLT that calls it; a source type group's named with its mode first
    /// (`mcp:<mode>_values`, in the mapping's naming), as all its own functions are.
    public static final String VALUES_FUNCTION = "mcp:values";
    /// A name of the values function ([#VALUES_FUNCTION]), a group's too, in any naming: its last word `values`.
    public static final Pattern VALUES_FUNCTION_NAME = Pattern.compile(
            "mcp:(?:(?:[\\w.-]*[-_])?values|[\\w.-]*Values)", Pattern.UNICODE_CHARACTER_CLASS);

    /// @param function The values function's name, with its prefix ([#VALUES_FUNCTION]).
    /// @param source   A JSON field's input.
    /// @return Its values one by one, blank ones left out: a call of the function.
    public static String valuesText(final String function, final String source) {
        return function + "(" + source + ")";
    }

    /// @param source The input.
    /// @param value  The value.
    /// @return The test that the input is the value.
    public static String equalsText(final String source, final String value) {
        return source + " = " + literal(value);
    }

    /// @param source The input.
    /// @param values The values.
    /// @return The test that the input is one of the values.
    public static String oneOfText(final String source, final List<String> values) {
        return source + " = (" + values.stream().map(XPathText::literal).collect(Collectors.joining(", ")) + ")";
    }

    /// @param source The input.
    /// @param regex  A regex.
    /// @return The test that the input matches it.
    public static String matchesText(final String source, final String regex) {
        return "exists(" + source + "[matches(., " + literal(regex) + ")])";
    }

    /// @param source The input.
    /// @param text   The text.
    /// @return The test that one of the input's values starts with the text.
    public static String startsWithText(final String source, final String text) {
        return "exists(" + source + "[starts-with(., " + literal(text) + ")])";
    }

    /// @param source The input.
    /// @param text   The text.
    /// @return The test that one of the input's values holds the text.
    public static String containsText(final String source, final String text) {
        return "exists(" + source + "[contains(., " + literal(text) + ")])";
    }

    /// @param test A test.
    /// @return The test that it doesn't hold.
    public static String notText(final String test) {
        return "not(" + test + ")";
    }

    /// @param source   The input.
    /// @param variable The stylesheet variable holding a dictionary's lines.
    /// @return The test that the input is one of them.
    public static String inDictionaryText(final String source, final String variable) {
        return source + " = $" + variable;
    }

    /// @param format   A time format: a Java pattern, or one of [#EPOCH_FORMATS].
    /// @param timezone The time zone, or null.
    /// @param one      The value's expression.
    /// @return The value as Stroom's ISO 8601 time, to the millisecond: finer digits cut, not rounded, as an event's
    /// time is never moved on (rounded half up, 23:59:59.9996 became the next day; seen in eval case 31, an epoch_ns
    /// time a millisecond late). Stroom's format-date cuts a pattern's
    /// digits below the millisecond itself.
    public static String timeExpression(final String format, final String timezone, final String one) {
        return timeOfTrimmed(format, timezone, trimmedText(one));
    }

    /// @param format   A time format, as for [#timeExpression(String, String, String)].
    /// @param timezone The time zone, or null.
    /// @param trimmed  The value's expression, already trimmed: by the generator's own trim, or by one an XSLT
    ///                 saved before was written with ([ReadShapes]).
    /// @return The time's expression.
    static String timeOfTrimmed(final String format, final String timezone, final String trimmed) {
        if (EPOCH_FORMATS.contains(format)) {
            final String scaled = EPOCH_SCALE.containsKey(format)
                    ? epochNumberText(trimmed) + " " + EPOCH_SCALE.get(format)
                    : epochNumberText(trimmed);
            return "stroom:format-date(string(xs:integer(floor(" + scaled + "))))";
        }
        return "stroom:format-date(" + trimmed + ", " + literal(format) + (timezone != null && !timezone.isEmpty()
                ? ", " + literal(timezone)
                : "") + ")";
    }

    /// @param one A value's expression.
    /// @return The value without the white space round it (space, tab, new line, CR), as a time is read: Stroom's
    /// format-date reads ` 2026-11-26` as nothing, and its epoch reading a number with a space before it as none
    /// (found in the audit of 2026-11-26: the check stripped such values, and passed them).
    public static String trimmedText(final String one) {
        return trimmedText(one, null, null);
    }

    /// The value without the characters given round it, as `replace(value, '^[lead]+|[trail]+$', '')` takes them
    /// off, but read once: from the first character not in `lead` to the last not in `trail`, a value of `lead`
    /// characters alone being ''. Written as that replace, the end's run was tried from every place in a run inside
    /// the value, quadratic (the regex audit of 2026-12-08: in Saxon, 16 KB of spaces inside a value took 1.1 s,
    /// 51 KB 10.4 s, for every value trimmed).
    ///
    /// @param one   A value's expression.
    /// @param lead  The characters taken off its start, as a regex character class's content (`trail`'s among
    ///              them), or null for XPath's white space (`\s`: space, tab, new line, CR).
    /// @param trail The characters taken off its end, likewise, or null for XPath's white space.
    /// @return The trimmed value.
    public static String trimmedText(final String one, final String lead, final String trail) {
        final String regex = lead == null
                ? "^\\s*(\\S(.*\\S)?)\\s*$"
                : "^[" + lead + "]*([^" + lead + "](.*[^" + trail + "])?)[" + trail + "]*$";
        // normalize-space() takes XML's white space, XPath's \s.
        final String blank = lead == null || XML_SPACE.equals(lead)
                ? "normalize-space($v) = ''"
                : "not(matches($v, " + literal("[^" + lead + "]") + "))";
        return "(let $v := " + one + " return if (" + blank + ") then '' else replace($v, " + literal(regex)
               + ", '$1', 's'))";
    }

    /// @param text A number's text.
    /// @return The number, to scale an epoch time by: exact (xs:decimal) as written plainly, as a double where it
    /// has an exponent (`1.7641512001E9`, as a Java or JavaScript writer writes a double), which xs:decimal refuses;
    /// nothing for text that is neither, so format-date warns of it (as it did of any text before) rather than the
    /// cast failing the stream.
    public static String epochNumberText(final String text) {
        return "(if (" + text + " castable as xs:decimal) then xs:decimal(" + text + ") else if (matches(" + text
               + ", '^-?[0-9]+(\\.[0-9]+)?[eE][+-]?[0-9]{1,2}$')) then xs:double(" + text + ") else ())";
    }

    /// @param format   A time format with digits below the millisecond.
    /// @param timezone The time zone, or "".
    /// @param one      The value's expression.
    /// @return The call of the XSLT's own function rounding to the millisecond, as earlier versions of the generator
    /// wrote it (read back from XSLTs saved then).
    public static String timeMsText(final String format, final String timezone, final String one) {
        return "mcp:time-ms(string(" + one + "), " + literal(format) + ", " + literal(timezone) + ")";
    }

    /// @param one The value's expression.
    /// @return Whether the value names a domain the `domain` transform takes: a backslash after the domain, or an `@`
    /// before it (`user@domain`).
    public static String hasDomain(final String one) {
        return "matches(string(" + one + "), '[\\\\@]')";
    }

    /// @param transform A transform, or null.
    /// @param one       The value's expression.
    /// @return The transform applied to the value.
    public static String transformExpression(final String transform, final String one) {
        if (transform == null) {
            return one;
        }
        return switch (transform) {
            case "lower" -> "lower-case(" + one + ")";
            case "upper" -> "upper-case(" + one + ")";
            case "trim" -> "normalize-space(" + one + ")";
            case "strip_domain" -> "replace(replace(" + one + ", '^[^\\\\]*\\\\', ''), '@.*$', '')";
            case "domain" -> "replace(" + one + ", '^(?:([^\\\\]*)\\\\.*|[^@]*@(.*))$', '$1$2')";
            case "digits" -> "replace(" + one + ", '[^0-9]', '')";
            // An ANSI escape (ESC [ ... letter), then any other control character. Matched by class: Stroom's XPath
            // can't make an ESC to match with (codepoints-to-string(27): "invalid XML character", seen in eval case
            // 51).
            case "strip_control" -> "replace(" + one + ", '\\p{Cc}\\[[0-9;]*[A-Za-z]|[\\p{Cc}-[\\t\\n\\r]]', '')";
            // The tools' reading of a value (a source type's, HeldText.normalised): its control characters (but
            // tab, new line and CR, which normalize-space makes spaces) taken out, then trimmed.
            case "clean" -> "normalize-space(replace(" + one + ", " + literal(HeldText.CONTROL) + ", ''))";
            case "unescape_quotes" -> "replace(" + one + ", '\"\"', '\"')";
            // A quote or a backslash escaped with a backslash, as one: key=value values quoted so keep the escape in
            // Stroom (a backslash before anything else is the source's own, kept).
            case "unescape_backslashes" -> "replace(" + one + ", '\\\\([\"\\\\])', '$1')";
            // A form's or query string's encoding read (Stroom's decode-url: %XX as its byte, + as a space), a value
            // decode-url can't read (a % not before two hexadecimal digits) left as written; each value of a
            // sequence, so an empty one gives none.
            // A long value of binary data as its media type and length (the user's long_values choice to leave it
            // out).
            case FieldMapping.LEAVE_OUT -> BinaryText.leftOutExpression(one);
            // JSON text of one string or scalar unwrapped, as ListChange's values are; else as it is.
            case FieldMapping.UNWRAP_JSON -> "(" + one + ") ! (if (matches(string(.), "
                                             + literal(NameValueLists.JSON_ONE_VALUE_REGEX) + ")) then "
                                             + "string(mcp:json-to-xml(string(.))) else string(.))";
            case Pairs.URL_DECODE -> "(for $v in " + one + " return if (matches($v, " + literal(Pairs.NOT_URL_ENCODED)
                                     + ")) then string($v) else stroom:decode-url(string($v)))";
            default -> one;
        };
    }

    /// @param one       The value's expression.
    /// @param maxLength The most characters kept, or null for all.
    /// @return The value cut to that many characters (a mapping entry's `max_length`), or as it is.
    public static String capText(final String one, final Integer maxLength) {
        return maxLength == null
                ? one
                : capText(one, String.valueOf(maxLength));
    }

    /// @param one       The value's expression.
    /// @param maxLength The expression of the most characters kept (the cap's shape has a slot here).
    /// @return The value cut to that many characters.
    static String capText(final String one, final String maxLength) {
        return "substring(" + one + ", 1, " + maxLength + ")";
    }

    /// @param path A path into XML held in a field (`/Envelope/Body/User`, `//User`, `/Login/@id`,
    ///             `/EventData/Data[@Name='TargetUserName']`).
    /// @return It as XPath steps matched by local name, whatever the XML's namespaces: each name's prefix (if any)
    /// made `*:`, an attribute's (a predicate's too) `@*:`; split at slashes outside predicates and quotes.
    public static String xmlSteps(final String path) {
        final StringBuilder out = new StringBuilder();
        int at = 0;
        while (at < path.length()) {
            String separator = "/";
            if (path.startsWith("//", at)) {
                separator = "//";
                at += 2;
            } else if (path.charAt(at) == '/') {
                at++;
            }
            final int end = stepEnd(path, at);
            if (end > at) {
                out.append(separator).append(localStep(path.substring(at, end)));
            }
            at = end;
        }
        return out.toString();
    }

    // Where a step ends: the next slash outside brackets and quotes, or the path's end.
    private static int stepEnd(final String path, final int from) {
        int depth = 0;
        char quote = 0;
        for (int i = from; i < path.length(); i++) {
            final char c = path.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == '/' && depth == 0) {
                return i;
            }
        }
        return path.length();
    }

    // One step matched by local name: `Data[@Name='x']` as `*:Data[@*:Name='x']`, `@kind` as `@*:kind`.
    private static String localStep(final String step) {
        if (".".equals(step) || step.isEmpty()) {
            return step;
        }
        if (step.startsWith("@")) {
            return "@*:" + withoutPrefix(step.substring(1));
        }
        final int bracket = step.indexOf('[');
        final String name = withoutPrefix(bracket < 0
                ? step
                : step.substring(0, bracket));
        final String predicates = bracket < 0
                ? ""
                : PREDICATE_ATTRIBUTE.matcher(step.substring(bracket)).replaceAll("[@*:$1");
        return ("*".equals(name)
                ? "*"
                : "*:" + name) + predicates;
    }

    private static String withoutPrefix(final String name) {
        final int colon = name.indexOf(':');
        return colon < 0
                ? name
                : name.substring(colon + 1);
    }
}
