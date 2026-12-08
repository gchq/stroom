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

import stroom.ai.impl.tools.RegexSamples;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// The white space trims the generated XSLT runs ([XPathText#trimmedText(String)] and the XML-space forms written
/// for source types and lists), rewritten on 2026-12-08 (the regex audit): `replace(v, '^\s+|\s+$', '')` tried the
/// end's run from every place in a run of white space inside the value, quadratic (Saxon: 16 KB of spaces 1.1 s,
/// 51 KB 10.4 s, for every value trimmed). The new form takes the value from its first character that isn't white
/// space to its last, once. Old and new are run side by side in Saxon, as the XSLT runs them, over hostile values,
/// random strings (white space XPath doesn't take as such among them: no-break and other Unicode spaces) and every
/// sample held, and must give every value alike.
class TestXPathTextTrims {

    private static final String XML_SPACE = "[ \\t\\n\\r]";
    // The old trims: their regexes, as written before.
    private static final String OLD_TRIM = "^\\s+|\\s+$";
    private static final String OLD_XML_SPACE_AROUND = "^" + XML_SPACE + "+|" + XML_SPACE + "+$";
    private static final String OLD_AROUND = "^[﻿ \\t\\n\\r]+|" + XML_SPACE + "+$";
    private static final int LONGEST_TEXT = 64 * 1024;

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aLongRunOfSpaceInsideAValueIsTrimmedQuickly() {
        final String value = "  a" + " ".repeat(51_200) + "b \n";
        final String expected = value.strip();

        // Before: 10.4 s at this size, each value trimmed.
        for (final String expression : forms().values()) {
            assertThat(RegexSamples.saxon(expression).apply(value)).isEqualTo(expected);
        }
        assertThat(RegexSamples.saxon("string-join(" + XsltGenerator.pieces("$t", ",") + ", '|')")
                .apply(value + ", c" + " ".repeat(51_200) + "d ,")).isEqualTo(expected + "|c" + " ".repeat(51_200)
                                                                            + "d|");
    }

    @Test
    void edgeCasesAreTrimmedAsBefore() {
        final List<String> values = List.of("", " ", " \t\n\r ", "a", " a ", "﻿", "﻿ a ﻿",
                " ﻿﻿ a", "a ", " a ", "  a　 ", "a\u0085", "\u0085 ", "a \n b",
                "\n\na\n\n", "'quoted'", "a''b", "$1", "\\", "日本 語 ");
        final Map<String, String> differences = new LinkedHashMap<>();
        compare(values, differences);

        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
        assertThat(RegexSamples.saxon(XPathText.trimmedText("$t")).apply("  a b  \n"))
                .isEqualTo(" a b ");
    }

    @Test
    void randomStringsAreTrimmedAsBefore() {
        final Map<String, String> differences = new LinkedHashMap<>();
        compare(RegexSamples.random(" \ta\nb\r﻿  ", 9, 30_000, 42), differences);

        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    @Test
    void everySampleIsTrimmedAsBefore() {
        final Set<String> values = new LinkedHashSet<>();
        for (final String line : RegexSamples.lines()) {
            values.add(line);
            // A line's pieces, as a list's items are trimmed.
            for (final String piece : line.split("[,;|]")) {
                values.add(piece);
            }
        }
        RegexSamples.samples().stream().map(RegexSamples.Sample::text).filter(t -> t.length() <= LONGEST_TEXT)
                .forEach(values::add);
        final Map<String, String> differences = new LinkedHashMap<>();
        compare(new ArrayList<>(values), differences);

        System.out.println("Trims: " + values.size() + " values; differences " + differences.size());
        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    // Each value trimmed by each old form and its new one, in Saxon.
    private static void compare(final List<String> values, final Map<String, String> differences) {
        final Map<String, String> old = Map.of("\\s", "replace($t, " + RegexSamples.literal(OLD_TRIM) + ", '')",
                "xml", "replace($t, " + RegexSamples.literal(OLD_XML_SPACE_AROUND) + ", '')",
                "bom", "replace($t, " + RegexSamples.literal(OLD_AROUND) + ", '')");
        for (final Map.Entry<String, String> form : forms().entrySet()) {
            final Function<String, String> before = RegexSamples.saxon(old.get(form.getKey()));
            final Function<String, String> now = RegexSamples.saxon(form.getValue());
            for (final String value : values) {
                final String a = before.apply(value);
                final String b = now.apply(value);
                if (!a.equals(b)) {
                    differences.put(value, form.getKey() + " before '" + a + "' now '" + b + "'");
                }
            }
        }
    }

    // The new trims, by the old they stand for: XPath's \s, XML's white space, and that with a byte order mark
    // taken off the start too (HeldText.AROUND).
    private static Map<String, String> forms() {
        final Map<String, String> out = new LinkedHashMap<>();
        out.put("\\s", XPathText.trimmedText("$t"));
        out.put("xml", XPathText.trimmedText("$t", XPathText.XML_SPACE, XPathText.XML_SPACE));
        out.put("bom", XPathText.trimmedText("$t", "\uFEFF" + XPathText.XML_SPACE, XPathText.XML_SPACE));
        return out;
    }
}
