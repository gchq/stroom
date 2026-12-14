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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestSignificantCode {

    @Test
    void commentsTheDeclarationAndWhitespaceBetweenTagsAreLeftOut() {
        assertThat(SignificantCode.of("<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n<!-- top -->\n"
                                      + "<xsl:stylesheet>\n  <!-- a\n comment -->\n  <xsl:template match=\"/\">\n"
                                      + "    <Events/>\n  </xsl:template>\n</xsl:stylesheet>\n"))
                .isEqualTo("<xsl:stylesheet><xsl:template match=\"/\"><Events/></xsl:template></xsl:stylesheet>");
    }

    @Test
    void theVersionHistoryCommentIsLeftOut() {
        assertThat(SignificantCode.of("<!-- stroom-mcp version history\n| v2 |\nend of version history -->\n<a/>"))
                .isEqualTo("<a/>");
    }

    @Test
    void textWithMoreThanWhitespaceIsKeptWithItsWhitespace() {
        assertThat(SignificantCode.of("<a> x <!-- c --> y </a>")).isEqualTo("<a> x  y </a>");
        // A `>` in text is text, not the end of a tag.
        assertThat(SignificantCode.of("<a>x > <b/></a>")).isEqualTo("<a>x > <b/></a>");
    }

    @Test
    void whitespaceInsideATextElementIsKept() {
        assertThat(SignificantCode.of("<xsl:text> </xsl:text><x:text>\n</x:text><text> </text>"))
                .isEqualTo("<xsl:text> </xsl:text><x:text>\n</x:text><text> </text>");
        assertThat(SignificantCode.of("<xsl:text/> <b/>")).isEqualTo("<xsl:text/><b/>");
    }

    @Test
    void aDocumentThatPreservesWhitespaceKeepsItsWhitespace() {
        assertThat(SignificantCode.of("<a xml:space=\"preserve\"> <b/> <!-- c --> </a>"))
                .isEqualTo("<a xml:space=\"preserve\"> <b/>  </a>");
    }

    @Test
    void cdataProcessingInstructionsAndADoctypeAreKeptAsWritten() {
        assertThat(SignificantCode.of("<a><![CDATA[ <!-- not a comment --> ]]></a>"))
                .isEqualTo("<a><![CDATA[ <!-- not a comment --> ]]></a>");
        assertThat(SignificantCode.of("<a> <?pi  x ?> </a>")).isEqualTo("<a><?pi  x ?></a>");
        assertThat(SignificantCode.of("<!DOCTYPE r [<!ENTITY e SYSTEM \"e\">]>\n<r>&e;</r>"))
                .isEqualTo("<!DOCTYPE r [<!ENTITY e SYSTEM \"e\">]><r>&e;</r>");
    }

    @Test
    void attributesAreKeptAsWrittenWithAnyGreaterThanSignInThem() {
        assertThat(SignificantCode.of("<regex pattern=\"^a > (b)  c$\">\n  <data name=\"x\" value=\"$1\"/>\n</regex>"))
                .isEqualTo("<regex pattern=\"^a > (b)  c$\"><data name=\"x\" value=\"$1\"/></regex>");
        assertThat(SignificantCode.of("<a b='x > y'/>")).isEqualTo("<a b='x > y'/>");
    }

    @Test
    void codeThatIsNotWellFormedIsKeptFromWhereItStopsBeingSo() {
        assertThat(SignificantCode.of("<a> <!-- never closed </a>")).isEqualTo("<a> <!-- never closed </a>");
        assertThat(SignificantCode.of(null)).isEmpty();
        assertThat(SignificantCode.of("")).isEmpty();
    }
}
