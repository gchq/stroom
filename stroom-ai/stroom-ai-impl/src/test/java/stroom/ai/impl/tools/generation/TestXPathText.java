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
import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.validation.XmlTrees;

import net.sf.saxon.expr.XPathContext;
import net.sf.saxon.lib.ExtensionFunctionCall;
import net.sf.saxon.lib.ExtensionFunctionDefinition;
import net.sf.saxon.om.Sequence;
import net.sf.saxon.om.StructuredQName;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmAtomicValue;
import net.sf.saxon.s9api.XdmItem;
import net.sf.saxon.trans.XPathException;
import net.sf.saxon.value.EmptySequence;
import net.sf.saxon.value.SequenceType;
import net.sf.saxon.value.StringValue;
import org.junit.jupiter.api.Test;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
        assertThat(XPathText.fieldText(mapping, "other")).isEqualTo("data[normalize-space(@name)='other']/@value");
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

    @Test
    void urlDecodeReadsAsPairsUrlDecodedReadsInJava() throws SaxonApiException {
        // Decided by the user 2026-12-03: pairs joined by '&' read decoded, as Stroom's decode-url decodes (Java's
        // URLDecoder: %XX as its byte, + as a space). The tools' reading (Pairs.urlDecoded) gives the same.
        final String expression = XPathText.transformExpression(Pairs.URL_DECODE, "$v");
        assertThat(expression).contains("stroom:decode-url(");
        for (final String value : List.of("Alice+Smith", "alice%40example.org", "see+a%3Db+%26+c", "caf%C3%A9",
                "plain", "100%", "100%+off", "a%4", "a%zz")) {
            assertThat(evaluateDecoding(expression, value)).as(value).isEqualTo(Pairs.urlDecoded(value));
        }
        assertThat(evaluateDecoding(expression, "alice%40example.org")).isEqualTo("alice@example.org");
        assertThat(evaluateDecoding(expression, "100%")).isEqualTo("100%");
        // An empty sequence gives none, not an error.
        assertThat(evaluateDecoding(XPathText.transformExpression(Pairs.URL_DECODE, "()"), "x")).isNull();
        // none is no transform at all.
        assertThat(XPathText.transformExpression(FieldMapping.NO_TRANSFORM, "$v")).isEqualTo("$v");
        assertThat(FieldMapping.TRANSFORMS).contains(Pairs.URL_DECODE, FieldMapping.NO_TRANSFORM);
    }

    @Test
    void leaveOutWritesWhatBinaryTextLeftOutGives() throws SaxonApiException {
        // Decided by the user 2026-12-03: a long value of binary data written as its media type and length, the
        // XSLT and the tools' checks alike.
        final String expression = XPathText.transformExpression(FieldMapping.LEAVE_OUT, "$v");
        final String png = "iVBORw0KGgo" + "AbCd".repeat(3000);
        for (final String value : List.of("data:image/png;base64," + png, "data:,hello", "data:text/plain;charset="
                                                                                         + "utf-8,hi", png,
                "x".repeat(10_001), "x".repeat(10_000), "https://example.org/a.png", "")) {
            assertThat(evaluateDecoding(expression, value)).as(value.substring(0, Math.min(40, value.length())))
                    .isEqualTo(BinaryText.leftOut(value));
        }
        assertThat(BinaryText.leftOut("data:image/png;base64," + png)).isEqualTo("[left out: image/png, "
                                                                                  + (22 + png.length())
                                                                                  + " characters]");
        assertThat(BinaryText.leftOut(png)).isEqualTo("[left out: image/png, " + png.length() + " characters]");
        assertThat(BinaryText.leftOut("data:,hello")).isEqualTo("[left out: text/plain, 11 characters]");
        assertThat(BinaryText.leftOut("short")).isEqualTo("short");
        assertThat(FieldMapping.TRANSFORMS).contains(FieldMapping.LEAVE_OUT);
    }

    // The expression's value for $v, with stroom:decode-url as Stroom's DecodeUrl gives it; null for none.
    private static String evaluateDecoding(final String expression, final String value) throws SaxonApiException {
        final Processor processor = new Processor(false);
        processor.registerExtensionFunction(new DecodeUrlStub());
        final XPathCompiler compiler = processor.newXPathCompiler();
        compiler.declareNamespace("stroom", "stroom");
        compiler.declareVariable(new QName("v"));
        final XPathSelector selector = compiler.compile(expression).load();
        selector.setVariable(new QName("v"), new XdmAtomicValue(value));
        final XdmItem item = selector.evaluateSingle();
        return item == null
                ? null
                : item.getStringValue();
    }

    private static String evaluate(final String expression, final String value) throws SaxonApiException {
        final Processor processor = new Processor(false);
        final XPathCompiler compiler = processor.newXPathCompiler();
        compiler.declareVariable(new QName("v"));
        final XPathSelector selector = compiler.compile(expression).load();
        selector.setVariable(new QName("v"), new XdmAtomicValue(value));
        return selector.evaluateSingle().getStringValue();
    }


    // Stroom's decode-url (DecodeUrl), as the pipeline registers it: one string, decoded by Java's URLDecoder; none
    // where it can't be.
    private static final class DecodeUrlStub extends ExtensionFunctionDefinition {

        @Override
        public StructuredQName getFunctionQName() {
            return new StructuredQName("stroom", "stroom", "decode-url");
        }

        @Override
        public SequenceType[] getArgumentTypes() {
            return new SequenceType[]{SequenceType.SINGLE_STRING};
        }

        @Override
        public SequenceType getResultType(final SequenceType[] suppliedArgumentTypes) {
            return SequenceType.OPTIONAL_STRING;
        }

        @Override
        public ExtensionFunctionCall makeCallExpression() {
            return new ExtensionFunctionCall() {
                @Override
                public Sequence call(final XPathContext context, final Sequence[] arguments) throws XPathException {
                    try {
                        return new StringValue(URLDecoder.decode(arguments[0].head().getStringValue(),
                                StandardCharsets.UTF_8));
                    } catch (final IllegalArgumentException e) {
                        return EmptySequence.getInstance();
                    }
                }
            };
        }
    }
}
