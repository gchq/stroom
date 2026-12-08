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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.BudgetText;
import stroom.ai.impl.tools.RegexSamples;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// The regexes reading the JSON or XML a text ends with after words of its own ([DraftMapping#JSON_TAIL],
/// [DraftMapping#XML_TAIL]), written into the mapping's extract entries and so run by the generated XSLT (Saxon),
/// rewritten on 2026-12-08 (the regex audit): a lazy prefix tried at every place, each trying the rest of the text,
/// was quadratic, and on JSON or XML cut short reached Saxon's backtracking limit (an error, the stream failed) at
/// 51 KB. Old and new run side by side, in Java and in Saxon, over hostile text, random strings and every sample
/// held, and must read every text alike.
class TestDraftMappingTails {

    private static final String OLD_JSON_TAIL = "^(.*?)\\s*(\\{.*\\})\\s*$";
    private static final String OLD_XML_TAIL = "^.*?(<[A-Za-z_?].*>)\\s*$";
    private static final long BUDGET = 50_000_000L;
    private static final int LONGEST_SAXON_TEXT = 64 * 1024;

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void jsonCutShortIsReadQuicklyBySaxon() {
        final String text = truncatedJson(51_200);

        // Before: Saxon's backtracking limit (an error) at this size.
        assertThat(saxon(DraftMapping.JSON_TAIL).apply(text)).isEqualTo("0||");
        assertThat(saxon(DraftMapping.JSON_TAIL).apply(text + "}]}")).startsWith("1|Request failed for user alice|{");
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void xmlCutShortIsReadQuicklyBySaxon() {
        final String text = truncatedXml(51_200);

        assertThat(saxon(DraftMapping.XML_TAIL).apply(text)).isEqualTo("0||");
        assertThat(saxon(DraftMapping.XML_TAIL).apply("Response body <a>" + "<<b".repeat(20_000) + "</a>"))
                .startsWith("1|<a>");
    }

    @Test
    void randomStringsAreReadAsBefore() {
        final Map<String, String> differences = new LinkedHashMap<>();
        compare(OLD_JSON_TAIL, DraftMapping.JSON_TAIL, RegexSamples.random(" a{}\n\"", 10, 30_000, 42),
                differences);
        compare(OLD_XML_TAIL, DraftMapping.XML_TAIL, RegexSamples.random(" a<>?=\n_", 10, 30_000, 43),
                differences);

        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    @Test
    void everySampleIsReadAsBefore() {
        final List<String> texts = new ArrayList<>(RegexSamples.lines());
        RegexSamples.samples().forEach(sample -> texts.add(sample.text()));
        final Map<String, String> differences = new LinkedHashMap<>();
        final int[] oldFailed = {0};
        oldFailed[0] += compare(OLD_JSON_TAIL, DraftMapping.JSON_TAIL, texts, differences);
        oldFailed[0] += compare(OLD_XML_TAIL, DraftMapping.XML_TAIL, texts, differences);

        System.out.println("JSON/XML tails: " + texts.size() + " texts (" + RegexSamples.characters(
                RegexSamples.samples()) + " characters of samples); old failed on " + oldFailed[0]
                           + " readings; differences " + differences.size());
        assertThat(differences).as(RegexSamples.report(differences)).isEmpty();
    }

    // Each text read by old and new, in Java (as the draft reads it) and Saxon (as the XSLT does). The count of
    // readings the old failed (too slow in Java, Saxon's limit), which the new must not.
    private static int compare(final String old,
                               final String now,
                               final List<String> texts,
                               final Map<String, String> differences) {
        final Pattern before = Pattern.compile(old, Pattern.DOTALL);
        final Pattern after = Pattern.compile(now, Pattern.DOTALL);
        final Function<String, String> saxonBefore = saxon(old);
        final Function<String, String> saxonAfter = saxon(now);
        int failed = 0;
        for (final String text : texts) {
            final String b = java(after, text);
            final String a = java(before, text);
            if (b.startsWith("too slow")) {
                differences.put(text, "new too slow in Java");
            } else if (a.startsWith("too slow")) {
                failed++;
            } else if (!a.equals(b)) {
                differences.put(text, "Java before " + a + " now " + b);
            }
            if (text.length() > LONGEST_SAXON_TEXT) {
                continue;
            }
            final String sb = saxonAfter.apply(text);
            final String sa = saxonBefore.apply(text);
            if (sb.startsWith("ERROR")) {
                differences.put(text, "new failed in Saxon: " + sb);
            } else if (sa.startsWith("ERROR")) {
                failed++;
            } else if (!sa.equals(sb)) {
                differences.put(text, "Saxon before " + sa + " now " + sb);
            }
        }
        return failed;
    }

    private static String java(final Pattern pattern, final String text) {
        try {
            final Matcher m = pattern.matcher(new BudgetText(text, BUDGET));
            if (!m.find()) {
                return "-";
            }
            final StringBuilder out = new StringBuilder();
            for (int g = 1; g <= m.groupCount(); g++) {
                out.append('[').append(m.group(g)).append(']');
            }
            return out.toString();
        } catch (final BudgetText.OverBudget | StackOverflowError e) {
            return "too slow";
        }
    }

    // The regex's matches and groups 1 and 2 as the generated XSLT reads them (analyze-string, flag s).
    private static Function<String, String> saxon(final String regex) {
        final String parts = "analyze-string($t, " + RegexSamples.literal(regex) + ", 's')/*:match";
        return RegexSamples.saxon("(count(" + parts + "), string-join(" + parts + "//*:group[@nr=1], '/'), "
                                  + "string-join(" + parts + "//*:group[@nr=2], '/'))");
    }

    private static String truncatedJson(final int length) {
        final StringBuilder out = new StringBuilder("Request failed for user alice {\"items\":[");
        int i = 0;
        while (out.length() < length) {
            out.append("{\"id\":").append(i++).append(",\"tags\":{\"a\":\"b\"}},");
        }
        return out.toString();
    }

    private static String truncatedXml(final int length) {
        final StringBuilder out = new StringBuilder("Response body <Envelope><Body>");
        int i = 0;
        while (out.length() < length) {
            out.append("<Item id=\"").append(i++).append("\"><Name>x</Name></Item>");
        }
        return out.append(" (truncated)").toString();
    }
}
