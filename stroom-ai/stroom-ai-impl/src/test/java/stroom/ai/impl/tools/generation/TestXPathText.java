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

import stroom.ai.impl.tools.AwkwardValues;
import stroom.ai.impl.tools.validation.XmlTrees;

import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmAtomicValue;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestXPathText {

    @Test
    void aColumnNamedByPositionIsReadAtItsPlaceAndAnyOtherFieldByName() {
        final TranslationMapping mapping = positional(List.of("time", "", "user"));

        assertThat(XPathText.fieldText(mapping, "user")).isEqualTo("data[3]/@value");
        assertThat(XPathText.fieldText(mapping, "time")).isEqualTo("data[1]/@value");
        assertThat(XPathText.fieldText(mapping, "other")).isEqualTo("data[@name='other']/@value");
        assertThat(mapping.toJson(DumpMode.COMPACT)).containsEntry("columns", List.of("time", "", "user"));
    }

    @Test
    void columnsAreForADataSplittersInputWithEachNameOnceAndNoPathOrPosition() {
        assertThatThrownBy(() -> positional(List.of("a", "a"))).isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("columns: 'a' names two positions");
        assertThatThrownBy(() -> positional(List.of("#2"))).isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("'#2' can't name a column");
        assertThatThrownBy(() -> positional(List.of("a/b"))).isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("'a/b' can't name a column");
        final Map<String, Object> json = new LinkedHashMap<>(positionalJson(List.of("a")));
        json.put("input", "json");
        assertThatThrownBy(() -> TranslationMapping.fromJson(json)).isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("columns name a Data Splitter's unnamed data by position: for data_splitter "
                                      + "input, not json");
        // "" for a position not read may come more than once.
        assertThat(positional(List.of("", "", "a")).columns()).containsExactly("", "", "a");
    }

    private static TranslationMapping positional(final List<String> columns) {
        return TranslationMapping.fromJson(positionalJson(columns));
    }

    private static Map<String, Object> positionalJson(final List<String> columns) {
        return Map.of("input", "data_splitter", "columns", columns, "events", List.of(Map.of("name", "all",
                "fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "T")))));
    }

    @Test
    void aLiteralDoublesItsQuotes() {
        assertThat(XPathText.literal("o'neil")).isEqualTo("'o''neil'");
    }

    @Test
    void aLiteralHoldsNoCharacterAnXsltCantHold() {
        // Found testing awkward values (2026-11-18): a source type's value holding a form feed was written into its
        // group's XSLT as it was, and the XSLT was not well-formed XML.
        for (final AwkwardValues.Value value : AwkwardValues.ALL) {
            final String literal = XPathText.literal(value.text());
            final String sheet = "<xsl:stylesheet xmlns:xsl=\"" + XmlTrees.XSL + "\" version=\"3.0\"><xsl:variable "
                                 + "name=\"v\" select=\"" + AwkwardValues.xml11Text(literal)
                                 + "\"/></xsl:stylesheet>";
            assertThat(XmlTrees.tryParse(sheet)).as(value.why()).isPresent();
        }
        assertThat(XPathText.literal("page one\fpage two \u001b[31m")).isEqualTo("'page onepage two [31m'");
        assertThat(XPathText.literal("a\tb\nc\rd\u0085")).isEqualTo("'a\tb\nc\rd\u0085'");
    }

    @Test
    void unescapeBackslashesTakesOutTheEscapeOfAQuoteOrABackslashOnly() throws SaxonApiException {
        // Found testing awkward values (2026-11-18): key=value values quoted with backslash escapes kept them.
        final String expression = XPathText.transformExpression("unescape_backslashes", "$v");
        assertThat(evaluate(expression, "say \\\"hi\\\" from C:\\\\temp")).isEqualTo("say \"hi\" from C:\\temp");
        // A backslash before anything else is the source's own: kept.
        assertThat(evaluate(expression, "C:\\temp\\new")).isEqualTo("C:\\temp\\new");
        assertThat(FieldMapping.TRANSFORMS).contains("unescape_backslashes");
    }

    private static String evaluate(final String expression, final String value) throws SaxonApiException {
        final Processor processor = new Processor(false);
        final XPathCompiler compiler = processor.newXPathCompiler();
        compiler.declareVariable(new QName("v"));
        final XPathSelector selector = compiler.compile(expression).load();
        selector.setVariable(new QName("v"), new XdmAtomicValue(value));
        return selector.evaluateSingle().getStringValue();
    }
}
