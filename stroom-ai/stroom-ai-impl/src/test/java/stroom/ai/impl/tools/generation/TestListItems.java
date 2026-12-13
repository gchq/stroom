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

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Where a list field's items are, and how an item's keys are read ([ListItems]).
class TestListItems {

    @Test
    void anItemsKeyIsReadAsItsListHoldsIt() {
        final ListItems json = new ListItems("x", false, true);
        final ListItems xml = new ListItems("x", true, false);
        final ListItems heldXml = new ListItems("x", true, true);

        assertThat(json.key("Name")).isEqualTo("*[normalize-space(@key)='Name']");
        assertThat(xml.key("@Name")).isEqualTo("@Name");
        assertThat(xml.key(".")).isEqualTo(".");
        assertThat(xml.key("Value")).isEqualTo("Value");
        assertThat(heldXml.key("@Name")).isEqualTo("@*:Name");
        assertThat(heldXml.key("Value")).isEqualTo("*:Value");
    }

    @Test
    void aListsItemsAreWhereItsFieldIs() {
        assertThat(ListItems.of("json", List.of(), List.of(), "event.Parameters")).isNull();
        assertThat(ListItems.of("json", List.of("payload"), List.of(), "payload").items())
                .isEqualTo("json-to-xml((*[normalize-space(@key)='payload'])[1])/*/*");
        assertThat(ListItems.of("json", List.of("payload"), List.of(), "payload.Parameters").items())
                .isEqualTo("json-to-xml((*[normalize-space(@key)='payload'])[1])/*/*[normalize-space(@key)='Parame"
                        + "ters']/*");
        assertThat(ListItems.of("json", List.of(), List.of("payload"), "payload/Items/Item").items())
                .isEqualTo("mcp:parse-xml((*[normalize-space(@key)='payload'])[1])/*:Items/*:Item");
        assertThat(ListItems.of("xml", List.of(), List.of(), "EventData/Data").items()).isEqualTo("EventData/Data");
        assertThat(ListItems.of("data_splitter", List.of(), List.of(), "a")).isNull();
        assertThat(ListItems.readable("data_splitter", null)).isFalse();
    }
}
