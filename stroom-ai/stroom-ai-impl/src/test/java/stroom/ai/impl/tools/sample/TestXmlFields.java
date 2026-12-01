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
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestXmlFields {

    private static final String WINDOWS = "<Event><System><EventID>%s</EventID></System><EventData>"
                                          + "<Data Name=\"SubjectUserSid\">S-1-5-18</Data>"
                                          + "<Data Name=\"TargetUserName\">u%d</Data>"
                                          + "<Data Name=\"LogonType\">3</Data></EventData></Event>";

    private static List<XmlTree.Element> records(final String format, final int count) {
        return IntStream.range(0, count)
                .mapToObj(n -> XmlTree.parse(String.format(format, "4624", n)))
                .toList();
    }

    @Test
    void siblingsAreKeyedByTheAttributeThatTellsThemApart() {
        final List<Map<String, Object>> flats = XmlFields.flats(records(WINDOWS, 3));

        assertThat(flats.getFirst()).containsEntry("System/EventID", "4624")
                .containsEntry("EventData/Data[@Name='SubjectUserSid']", "S-1-5-18")
                .containsEntry("EventData/Data[@Name='TargetUserName']", "u0")
                .containsEntry("EventData/Data[@Name='LogonType']", "3")
                // The key is no field of its own.
                .doesNotContainKey("EventData/Data/@Name")
                .doesNotContainKey("EventData/Data[@Name='TargetUserName']/@Name");
    }

    @Test
    void theKeyIsFoundByShapeNotByTheAttributesName() {
        final String format = "<R><P key=\"UserId\" value=\"user%2$d\"/><P key=\"Operation\" value=\"op%2$d\"/>"
                              + "<x>%1$s</x></R>";

        final Map<String, Object> flat = XmlFields.flats(records(format, 3)).get(1);

        // key recurs over the records, value does not: key tells the siblings apart.
        assertThat(flat).containsEntry("P[@key='UserId']/@value", "user1")
                .containsEntry("P[@key='Operation']/@value", "op1");
    }

    @Test
    void siblingsNoAttributeTellsApartKeepEveryValue() {
        final String format = "<R><Group><Name>g%2$d</Name><Member>a%2$d</Member><Member>b%2$d</Member>"
                              + "<Member>c%2$d</Member></Group><x>%1$s</x></R>";

        final Map<String, Object> flat = XmlFields.flats(records(format, 2)).getFirst();

        assertThat(flat).containsEntry("Group/Name", "g0")
                .containsEntry("Group/Member", new ToolJson.Repeated(List.of("a0", "b0", "c0")));
    }

    @Test
    void numbersAndValuesThatNeverRecurDoNotKey() {
        final String rows = "<R><Row n=\"1\">a%2$d</Row><Row n=\"2\">b%2$d</Row><x>%1$s</x></R>";
        final String ids = "<R><Item id=\"id-%2$d-a\">a</Item><Item id=\"id-%2$d-b\">b</Item><x>%1$s</x></R>";
        final String bare = "<R><Tag v=\"alpha\"/><Tag v=\"beta\"/><x>%1$s</x></R>";

        assertThat(XmlFields.flats(records(rows, 3)).getFirst())
                .containsEntry("Row", new ToolJson.Repeated(List.of("a0", "b0")))
                .containsEntry("Row/@n", new ToolJson.Repeated(List.of("1", "2")));
        assertThat(XmlFields.flats(records(ids, 3)).getFirst())
                .containsEntry("Item", new ToolJson.Repeated(List.of("a", "b")));
        // An attribute that is all its siblings hold: keyed by it, they would hold nothing.
        assertThat(XmlFields.flats(records(bare, 3)).getFirst())
                .containsEntry("Tag/@v", new ToolJson.Repeated(List.of("alpha", "beta")));
    }

    @Test
    void attributesAreNamedByLocalNameAndMixedContentValuedByItsWholeText() {
        final String format = "<a:R xmlns:a=\"urn:x\"><a:Op a:kind=\"k%2$d\">op</a:Op><Msg>text <b>bold</b> tail"
                              + "</Msg><Empty/><x>%1$s</x></a:R>";

        final Map<String, Object> flat = XmlFields.flats(records(format, 1)).getFirst();

        assertThat(flat).containsEntry("Op/@*:kind", "k0").containsEntry("Op", "op")
                // Elements outside the record's namespace stepped to by any namespace, as the XSLT must read them.
                .containsEntry("*:Msg", "text bold tail").containsEntry("*:Msg/*:b", "bold")
                .containsEntry("*:Empty", "");
    }

    @Test
    void heldXmlHasTheSamePathsAfterItsFieldAndRoot() {
        final List<String> texts = IntStream.range(0, 3)
                .mapToObj(n -> "<EventData><Data Name=\"TargetUserName\">u" + n + "</Data>"
                               + "<Data Name=\"LogonType\">3</Data></EventData>")
                .toList();
        final XmlFields.Layout layout = XmlFields.heldLayout(texts);

        final Map<String, Object> flat = XmlFields.heldFlat("EventData", XmlFields.held(texts.get(2)).orElseThrow(),
                layout);

        assertThat(flat).containsOnlyKeys("EventData/EventData/Data[@Name='TargetUserName']",
                "EventData/EventData/Data[@Name='LogonType']");
        assertThat(flat).containsEntry("EventData/EventData/Data[@Name='TargetUserName']", "u2");
    }

    @Test
    void heldFragmentsWithNoSingleRootAreReadEachAtTheTop() {
        final XmlFields.Held held = XmlFields.held("<UserId>user0</UserId><ClientIP>10.0.0.1</ClientIP>").orElseThrow();

        assertThat(held.fragments()).isTrue();
        assertThat(XmlFields.heldFlat("payload", held, XmlFields.Layout.NONE))
                .containsEntry("payload/UserId", "user0").containsEntry("payload/ClientIP", "10.0.0.1");
        assertThat(XmlFields.held("not <xml>")).isEmpty();
        assertThat(XmlFields.held("<broken>")).isEmpty();
        assertThat(XmlFields.held(42)).isEmpty();
    }
}
