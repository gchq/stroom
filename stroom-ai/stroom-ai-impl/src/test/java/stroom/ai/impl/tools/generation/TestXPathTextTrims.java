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

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// The white space trims the generated XSLT runs ([XPathText#trimmedText(String)] and the XML-space forms written
/// for source types and lists), rewritten on 2026-12-08 (the regex audit): `replace(v, '^\s+|\s+$', '')` tried the
/// end's run from every place in a run of white space inside the value, quadratic (Saxon: 51 KB of spaces inside a
/// value took 22 s, for every value trimmed). The new form takes the value from its first character that isn't
/// white space to its last, once, run here by Saxon as the XSLT runs it.
class TestXPathTextTrims {

    private static final Processor SAXON = new Processor(false);
    private static final QName T = new QName("t");
    private static final String BOM_LEAD = "﻿" + XPathText.XML_SPACE;

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aLongRunOfSpaceInsideAValueIsTrimmedQuickly() throws SaxonApiException {
        final String value = "  a" + " ".repeat(51_200) + "b \n";
        final String expected = value.strip();

        assertThat(saxon(XPathText.trimmedText("$t"), value)).isEqualTo(expected);
        assertThat(saxon(XPathText.trimmedText("$t", XPathText.XML_SPACE, XPathText.XML_SPACE), value))
                .isEqualTo(expected);
        assertThat(saxon(XPathText.trimmedText("$t", BOM_LEAD, XPathText.XML_SPACE), value)).isEqualTo(expected);
        assertThat(saxon("string-join(" + XsltGenerator.pieces("$t", ",") + ", '|')",
                value + ", c" + " ".repeat(51_200) + "d ,"))
                .isEqualTo(expected + "|c" + " ".repeat(51_200) + "d|");
    }

    static Stream<Arguments> valuesAreTrimmedAsTheyShouldBe() {
        return Stream.of(
                Arguments.of("", ""),
                Arguments.of(" \t\n\r ", ""),
                Arguments.of("a", "a"),
                Arguments.of(" \t a b \n", "a b"),
                Arguments.of("\n\na\n\n", "a"),
                Arguments.of("a \n b", "a \n b"),
                // White space XPath doesn't take as such is kept: no-break, em and ideographic spaces, NEL.
                Arguments.of(" a ", " a "),
                Arguments.of("  a　 ", " a　"),
                Arguments.of("a\u0085 ", "a\u0085"),
                // Text a replace() would read specially, kept as it is.
                Arguments.of(" $1 ", "$1"),
                Arguments.of("'quoted' ", "'quoted'"),
                Arguments.of("日本 語 ", "日本 語"));
    }

    @ParameterizedTest
    @MethodSource
    void valuesAreTrimmedAsTheyShouldBe(final String value, final String expected) throws SaxonApiException {
        assertThat(saxon(XPathText.trimmedText("$t"), value)).isEqualTo(expected);
        assertThat(saxon(XPathText.trimmedText("$t", XPathText.XML_SPACE, XPathText.XML_SPACE), value))
                .isEqualTo(expected);
    }

    @Test
    void aByteOrderMarkIsTakenOffTheStartOnly() throws SaxonApiException {
        final String around = XPathText.trimmedText("$t", BOM_LEAD, XPathText.XML_SPACE);

        assertThat(saxon(around, "﻿")).isEmpty();
        assertThat(saxon(around, "﻿ ")).isEmpty();
        assertThat(saxon(around, " ﻿﻿ a ")).isEqualTo("a");
        assertThat(saxon(around, "﻿ a ﻿")).isEqualTo("a ﻿");
        // Without the mark among the characters taken off, it is kept.
        assertThat(saxon(XPathText.trimmedText("$t"), "﻿ a ")).isEqualTo("﻿ a");
    }

    @Test
    void aSplitsPiecesAreTrimmedAndKept() throws SaxonApiException {
        assertThat(saxon("string-join(" + XsltGenerator.pieces("$t", ",") + ", '|')", " a, b ,,  c "))
                .isEqualTo("a|b|| c");
    }

    private static String saxon(final String expression, final String value) throws SaxonApiException {
        final XPathCompiler compiler = SAXON.newXPathCompiler();
        compiler.setLanguageVersion("3.1");
        compiler.declareVariable(T);
        final XPathSelector selector = compiler.compile("string(" + expression + ")").load();
        selector.setVariable(T, new XdmAtomicValue(value));
        return selector.evaluateSingle().getStringValue();
    }
}
