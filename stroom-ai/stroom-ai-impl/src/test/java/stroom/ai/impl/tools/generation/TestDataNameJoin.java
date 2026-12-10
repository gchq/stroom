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

/// The join of a JSON path's keys into a Data Name in the source's own key style (decided by the user 2026-12-07).
class TestDataNameJoin {

    @Test
    void theStyleOfMostOfTheKeysDecidesTheJoin() {
        // TitleCase: an audit record's keys.
        assertThat(DataNameJoin.ofKeys(List.of("CreationTime", "Workload", "UserId", "event.MailboxOwnerUPN",
                "event.Item.Attachments", "id"))).isEqualTo(DataNameJoin.CONCATENATE);
        // camelCase.
        assertThat(DataNameJoin.ofKeys(List.of("eventTime", "userName", "source.ipAddress", "host")))
                .isEqualTo(DataNameJoin.CONCATENATE);
        // snake_case.
        assertThat(DataNameJoin.ofKeys(List.of("event_time", "user.user_name", "logger_name", "Id")))
                .isEqualTo(DataNameJoin.UNDERSCORE);
        // Dotted keys (written in brackets: a key holding dots).
        assertThat(DataNameJoin.ofKeys(List.of("['log.level']", "['event.kind']", "['host.name']", "message")))
                .isEqualTo(DataNameJoin.DOT);
    }

    @Test
    void noClearMajorityOrNoStyledKeyJoinsWithUnderscores() {
        // Two styles, half each: no majority.
        assertThat(DataNameJoin.ofKeys(List.of("userName", "logger_name"))).isEqualTo(DataNameJoin.UNDERSCORE);
        // Lower-case and upper-case words, and keys of no one style, aren't counted.
        assertThat(DataNameJoin.ofKeys(List.of("host", "user.name", "UPN", "ID", "Item-Id", "Item_Id", "42")))
                .isEqualTo(DataNameJoin.UNDERSCORE);
        assertThat(DataNameJoin.ofKeys(List.of())).isEqualTo(DataNameJoin.UNDERSCORE);
        // Leading underscores and '@' left out before counting.
        assertThat(DataNameJoin.ofKeys(List.of("_sourceIp", "@timeStamp", "host"))).isEqualTo(DataNameJoin.CONCATENATE);
    }

    @Test
    void eachJoinKeepsEachKeysSpelling() {
        assertThat(DataNameJoin.CONCATENATE.join(List.of("Item", "Attachments"))).isEqualTo("ItemAttachments");
        assertThat(DataNameJoin.CONCATENATE.join(List.of("item", "attachments"))).isEqualTo("itemAttachments");
        assertThat(DataNameJoin.CONCATENATE.join(List.of("user", "name"))).isEqualTo("userName");
        assertThat(DataNameJoin.CONCATENATE.join(List.of("Item", "_type"))).isEqualTo("ItemType");
        assertThat(DataNameJoin.UNDERSCORE.join(List.of("Item", "Attachments"))).isEqualTo("Item_Attachments");
        assertThat(DataNameJoin.DOT.join(List.of("Item", "Attachments"))).isEqualTo("Item.Attachments");
        assertThat(DataNameJoin.DOT.join(List.of("Item", "_type"))).isEqualTo("Item.type");
    }

    @Test
    void aMappingValueReadsAsItsJoin() {
        assertThat(DataNameJoin.of("concatenate")).isEqualTo(DataNameJoin.CONCATENATE);
        assertThat(DataNameJoin.of("dot")).isEqualTo(DataNameJoin.DOT);
        assertThat(DataNameJoin.of(null)).isEqualTo(DataNameJoin.UNDERSCORE);
        assertThat(DataNameJoin.of("other")).isEqualTo(DataNameJoin.UNDERSCORE);
    }
}
