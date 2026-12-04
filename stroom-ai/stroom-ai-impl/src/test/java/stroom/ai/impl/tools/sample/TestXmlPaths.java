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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestXmlPaths {

    private static final XmlTree.Element RECORD = XmlTree.parse(
            "<Event xmlns=\"urn:e\" xmlns:x=\"urn:x\" id=\"r1\"><System><Computer>pc1</Computer></System>"
            + "<EventData><Data Name=\"TargetUserName\">alice</Data><Data Name=\"Operation\">op/1</Data>"
            + "<Data Name=\"a/b\">slash</Data></EventData><Op x:kind=\"k1\">run</Op>"
            + "<Target><User>t1</User></Target><User>u1</User></Event>");

    private static List<String> values(final String path) {
        final List<Object> nodes = XmlPaths.select(RECORD, path, element -> true);
        return nodes == null
                ? null
                : XmlPaths.values(nodes);
    }

    @Test
    void stepsPredicatesAndAttributesAreReadByLocalName() {
        assertThat(values("System/Computer")).containsExactly("pc1");
        assertThat(values("*:System/*:Computer")).containsExactly("pc1");
        assertThat(values("EventData/Data[@Name='Operation']")).containsExactly("op/1");
        assertThat(values("EventData/Data[@Name=\"a/b\"]")).containsExactly("slash");
        assertThat(values("EventData/Data[@*:Name='TargetUserName']")).containsExactly("alice");
        assertThat(values("EventData/Data[2]")).containsExactly("op/1");
        assertThat(values("EventData/Data")).containsExactly("alice", "op/1", "slash");
        assertThat(values("EventData/Data/@Name")).containsExactly("TargetUserName", "Operation", "a/b");
        // In a record as XPath reads it: an unprefixed attribute step is one in no namespace.
        assertThat(values("Op/@kind")).isEmpty();
        assertThat(values("Op/@*:kind")).containsExactly("k1");
        assertThat(XmlPaths.values(XmlPaths.selectInDocument(List.of(RECORD), "Event/Op/@kind")))
                .containsExactly("k1");
        assertThat(values("@id")).containsExactly("r1");
    }

    @Test
    void anywhereSelectsEveryDepth() {
        assertThat(values("//User")).containsExactly("t1", "u1");
        assertThat(values("Target//User")).containsExactly("t1");
        assertThat(values("//@Name")).containsExactly("TargetUserName", "Operation", "a/b");
    }

    @Test
    void aHeldDocumentsFirstStepIsItsRoot() {
        final List<XmlTree.Element> tops = List.of(RECORD);

        assertThat(XmlPaths.values(XmlPaths.selectInDocument(tops, "Event/System/Computer"))).containsExactly("pc1");
        assertThat(XmlPaths.values(XmlPaths.selectInDocument(tops, "/Event/EventData/Data[@Name='Operation']")))
                .containsExactly("op/1");
        assertThat(XmlPaths.values(XmlPaths.selectInDocument(tops, "//Computer"))).containsExactly("pc1");
        assertThat(XmlPaths.selectInDocument(tops, "System/Computer")).isEmpty();
    }

    @Test
    void anUnprefixedStepReadsTheNamespaceInScope() {
        assertThat(XmlPaths.select(RECORD, "System/Computer", element -> "urn:other".equals(element.namespace())))
                .isEmpty();
        assertThat(XmlPaths.select(RECORD, "*:System/*:Computer",
                element -> "urn:other".equals(element.namespace()))).hasSize(1);
    }

    @Test
    void whatIsNoPathHereIsNull() {
        assertThat(values("string(System)")).isNull();
        assertThat(values("System | EventData")).isNull();
        assertThat(values("Data[text()='x']")).isNull();
        assertThat(values("@id/Computer")).isNull();
    }
}
