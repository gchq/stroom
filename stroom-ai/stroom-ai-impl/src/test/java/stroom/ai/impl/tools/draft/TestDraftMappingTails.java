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

import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmAtomicValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// The regexes reading the JSON or XML a text ends with after words of its own ([DraftMapping#JSON_TAIL],
/// [DraftMapping#XML_TAIL]), written into the mapping's extract entries and so run by the generated XSLT (Saxon),
/// rewritten on 2026-12-08 (the regex audit): a lazy prefix tried at every place, each trying the rest of the text,
/// was quadratic, and on JSON or XML cut short reached Saxon's backtracking limit (an error, the stream failed) at
/// 51 KB.
class TestDraftMappingTails {

    private static final Processor SAXON = new Processor(false);
    private static final QName T = new QName("t");

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void jsonCutShortIsReadQuicklyBySaxon() throws SaxonApiException {
        final String text = truncatedJson(51_200);

        // Before: 7.5 s, then Saxon's backtracking limit (an error).
        assertThat(saxon(DraftMapping.JSON_TAIL, text)).isEqualTo("0||");
        assertThat(saxon(DraftMapping.JSON_TAIL, text + "}]}")).startsWith("1|Request failed for user alice|{");
    }

    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void xmlCutShortIsReadQuicklyBySaxon() throws SaxonApiException {
        final String text = truncatedXml(51_200);

        // Before: 5.0 s, then Saxon's backtracking limit.
        assertThat(saxon(DraftMapping.XML_TAIL, text)).isEqualTo("0||");
        assertThat(saxon(DraftMapping.XML_TAIL, "Response body <a>" + "<<b".repeat(20_000) + "</a>"))
                .startsWith("1|<a>");
    }

    static Stream<Arguments> jsonTailsAreReadAsTheyShouldBe() {
        return Stream.of(
                Arguments.of("Request failed {\"a\":1}", "1|Request failed|{\"a\":1}"),
                Arguments.of("{\"a\":1}", "1||{\"a\":1}"),
                Arguments.of("  words  {\"a\":{\"b\":2}}  \n", "1|  words|{\"a\":{\"b\":2}}"),
                Arguments.of("multi\nline {\n\"a\": 1\n}", "1|multi\nline|{\n\"a\": 1\n}"),
                // From the first brace.
                Arguments.of("x {a} {b}", "1|x|{a} {b}"),
                // Words after the object, or no object.
                Arguments.of("a { b } c", "0||"),
                Arguments.of("no json here", "0||"));
    }

    @ParameterizedTest
    @MethodSource
    void jsonTailsAreReadAsTheyShouldBe(final String text, final String expected) throws SaxonApiException {
        assertThat(saxon(DraftMapping.JSON_TAIL, text)).isEqualTo(expected);
        assertThat(java(DraftMapping.JSON_TAIL, text)).isEqualTo(expected);
    }

    static Stream<Arguments> xmlTailsAreReadAsTheyShouldBe() {
        return Stream.of(
                Arguments.of("Response <a><b>x</b></a>", "1|<a><b>x</b></a>|"),
                // A < opening no element passed over.
                Arguments.of("1 < 2 then <root/>", "1|<root/>|"),
                Arguments.of("a <<b>c</b>", "1|<b>c</b>|"),
                Arguments.of("<?xml version=\"1.0\"?><r/>  \n", "1|<?xml version=\"1.0\"?><r/>|"),
                Arguments.of("multi\nline <a>\n</a>", "1|<a>\n</a>|"),
                Arguments.of("x <1>", "0||"),
                Arguments.of("no xml", "0||"));
    }

    @ParameterizedTest
    @MethodSource
    void xmlTailsAreReadAsTheyShouldBe(final String text, final String expected) throws SaxonApiException {
        assertThat(saxon(DraftMapping.XML_TAIL, text)).isEqualTo(expected);
        assertThat(java(DraftMapping.XML_TAIL, text)).isEqualTo(expected);
    }

    // The regex's matches and groups 1 and 2 as the generated XSLT reads them (analyze-string, flag s).
    private static String saxon(final String regex, final String text) throws SaxonApiException {
        final String parts = "analyze-string($t, '" + regex.replace("'", "''") + "', 's')/*:match";
        final XPathCompiler compiler = SAXON.newXPathCompiler();
        compiler.setLanguageVersion("3.1");
        compiler.declareVariable(T);
        final XPathSelector selector = compiler.compile("string-join((string(count(" + parts + ")), string-join("
                                                        + parts + "//*:group[@nr=1], '/'), string-join(" + parts
                                                        + "//*:group[@nr=2], '/')), '|')").load();
        selector.setVariable(T, new XdmAtomicValue(text));
        return selector.evaluateSingle().getStringValue();
    }

    // The same as the draft reads it (Java, DOTALL).
    private static String java(final String regex, final String text) {
        final Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(text);
        if (!m.find()) {
            return "0||";
        }
        return "1|" + m.group(1) + "|" + (m.groupCount() > 1
                ? m.group(2)
                : "");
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
