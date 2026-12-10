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

package stroom.ai.impl.tools.sample;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// XML fragments read inside a root declaring the prefixes they use but never declare (log4j's XMLLayout's
/// `log4j:`), each in a placeholder namespace; a wrapper's own declarations, and declarations added to one.
class TestXmlFragmentWrap {

    private static final String LOG4J = XmlFragmentWrap.UNDECLARED_NAMESPACE + "log4j";

    @Test
    void thePrefixesElementsAndAttributesUseUndeclaredAreFoundOnceEach() {
        final String body = "<log4j:event a:x=\"1\"><log4j:message>m</log4j:message></log4j:event>"
                            + "<log4j:event a:x='2'/>";

        assertThat(XmlFragmentWrap.undeclaredPrefixes(body)).containsExactly(Map.entry("log4j", LOG4J),
                Map.entry("a", XmlFragmentWrap.UNDECLARED_NAMESPACE + "a"));
    }

    @Test
    void declaredReservedAndQuotedPrefixesAreNotUndeclared() {
        // Declared by a fragment; xml: is always bound; names inside CDATA, comments and values are text.
        final String body = "<w:e xmlns:w=\"urn:w\" xml:lang=\"en\"><![CDATA[<x:y>]]><!-- <c:d/> -->"
                            + "<m>see http://host/p q:r</m></w:e><w:e/>";

        assertThat(XmlFragmentWrap.undeclaredPrefixes(body)).isEmpty();
        assertThat(XmlFragmentWrap.undeclaredPrefixes("")).isEmpty();
        assertThat(XmlFragmentWrap.undeclaredPrefixes("not xml at all: a=b")).isEmpty();
    }

    @Test
    void fragmentsWrappedSoParse() {
        final String body = "<log4j:event level=\"INFO\"/><log4j:event level=\"ERROR\"/>";

        final String wrapped = XmlFragmentWrap.wrapped(body);

        assertThat(wrapped).isEqualTo("<fragments xmlns:log4j=\"" + LOG4J + "\">" + body + "</fragments>");
        final XmlTree.Element root = XmlTree.parse(wrapped);
        assertThat(root.elements()).hasSize(2).allSatisfy(element -> {
            assertThat(element.localName()).isEqualTo("event");
            assertThat(element.namespace).isEqualTo(LOG4J);
        });
        assertThat(XmlFragmentWrap.wrapped("<a/><b/>")).isEqualTo("<fragments><a/><b/></fragments>");
    }

    @Test
    void aWrapperDeclaresOnlyThePrefixesItLacks() {
        final String wrapper = """
                <?xml version="1.1" encoding="UTF-8"?>
                <!-- <ignored xmlns:z="urn:z"> -->
                <!DOCTYPE records [
                <!ENTITY fragment SYSTEM "fragment">
                ]>
                <records xmlns="records:2" xmlns:a='urn:a' version="2.0">
                &fragment;
                </records>
                """;

        assertThat(XmlFragmentWrap.declaredBy(wrapper)).containsExactly(Map.entry("a", "urn:a"));
        final String declaring = XmlFragmentWrap.declaring(wrapper, Map.of("log4j", LOG4J, "a", "urn:other"));
        assertThat(declaring).contains("<records xmlns:log4j=\"" + LOG4J + "\" xmlns=\"records:2\" xmlns:a='urn:a'")
                .doesNotContain("urn:other");
        assertThat(XmlFragmentWrap.declaring(wrapper, Map.of("a", "urn:a"))).isEqualTo(wrapper);
        assertThat(XmlFragmentWrap.declaring(wrapper, Map.of())).isEqualTo(wrapper);
        // No root round the fragment: left as it is.
        assertThat(XmlFragmentWrap.declaring("&fragment;", Map.of("log4j", LOG4J))).isEqualTo("&fragment;");
        assertThat(XmlFragmentWrap.declaredBy("")).isEmpty();
    }

    @Test
    void aPlaceholderNamespaceNamesItsPrefix() {
        assertThat(XmlFragmentWrap.placeholderPrefix(LOG4J)).isEqualTo("log4j");
        assertThat(XmlFragmentWrap.placeholderPrefix("records:2")).isNull();
        assertThat(XmlFragmentWrap.placeholderPrefix(null)).isNull();
    }
}
