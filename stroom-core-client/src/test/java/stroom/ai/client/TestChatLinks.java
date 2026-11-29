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

package stroom.ai.client;

import stroom.docref.DocRef;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestChatLinks {

    private static final String UUID = "3f2a9c1e-5b7d-4e8a-9c21-7d4e5f6a8b90";

    @Test
    void aBarsEventsLinkReadsBackAndNoOtherDoes() {
        // Chat 197 (2026-11-29): a bar's count of events lists them.
        final String link = ChatLinks.spanEventsLink("a1_2", 11);
        assertThat(link).isEqualTo("?action=span-events&id=a1_2&count=11");
        assertThat(ChatLinks.spanEventsTarget(link)).isEqualTo(new ChatLinks.SpanEventsTarget("a1_2", 11));
        assertThat(ChatLinks.spanEventsTarget(ChatLinks.spanEventsLink("73369:80498", 1)))
                .isEqualTo(new ChatLinks.SpanEventsTarget("73369:80498", 1));
        assertThat(ChatLinks.spanEventsLink("a b", 1)).isNull();
        assertThat(ChatLinks.spanEventsLink(null, 1)).isNull();
        assertThat(ChatLinks.spanEventsTarget("?action=span-events&id=a1")).isNull();
        assertThat(ChatLinks.spanEventsTarget("?action=span-events&id=<b>&count=1")).isNull();
        assertThat(ChatLinks.spanEventsTarget("?action=open-stream&id=1&recordNo=2")).isNull();
        assertThat(ChatLinks.spanEventsTarget(null)).isNull();
        assertThat(ChatLinks.isStroomLink(link)).isFalse();
    }

    @Test
    void openDocLinksAreRecognisedWhateverTheirHost() {
        final DocRef expected = new DocRef("Pipeline", UUID);

        assertThat(ChatLinks.openDocTarget(
                "https://stroom.example.com/stroom/ui?action=open-doc&docType=Pipeline&docUuid=" + UUID))
                .isEqualTo(expected);
        // FastMCP may know Stroom by an internal address.
        assertThat(ChatLinks.openDocTarget(
                "http://stroom-internal:8080/?docUuid=" + UUID.toUpperCase() + "&docType=Pipeline&action=open-doc"))
                .isEqualTo(expected);
        assertThat(ChatLinks.openDocTarget("?action=open-doc&docType=Pipeline&docUuid=" + UUID + "#top"))
                .isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // Not open-doc, or no action.
            "https://stroom/?action=delete-doc&docType=Pipeline&docUuid=" + UUID,
            "https://stroom/?docType=Pipeline&docUuid=" + UUID,
            // A missing or badly formed type or UUID.
            "https://stroom/?action=open-doc&docUuid=" + UUID,
            "https://stroom/?action=open-doc&docType=Pipeline",
            "https://stroom/?action=open-doc&docType=Pipe%20line&docUuid=" + UUID,
            "https://stroom/?action=open-doc&docType=Pipeline&docUuid=not-a-uuid",
            "https://stroom/?action=open-doc&docType=Pipeline&docUuid=" + UUID + "x",
            // A parameter given twice could be read two ways.
            "https://stroom/?action=open-doc&docType=Pipeline&docType=Feed&docUuid=" + UUID,
            "https://stroom/?action=open-doc&action=other&docType=Pipeline&docUuid=" + UUID,
            "https://stroom/path#action=open-doc&docType=Pipeline&docUuid=" + UUID,
            ""})
    void otherLinksAreNotOpenedInPlace(final String href) {
        assertThat(ChatLinks.openDocTarget(href)).isNull();
    }

    @Test
    void nullIsNotALink() {
        assertThat(ChatLinks.openDocTarget(null)).isNull();
        assertThat(ChatLinks.isExternal(null)).isFalse();
    }

    @Test
    void externalLinks() {
        assertThat(ChatLinks.isExternal("https://example.com")).isTrue();
        assertThat(ChatLinks.isExternal(" HTTP://example.com")).isTrue();
        assertThat(ChatLinks.isExternal("mailto:someone@example.com")).isTrue();
        assertThat(ChatLinks.isExternal("javascript:alert(1)")).isFalse();
        assertThat(ChatLinks.isExternal("#footnote-1")).isFalse();
    }

    @Test
    void streamLinksOpenTheStreamOrEvent() {
        assertThat(ChatLinks.openStreamTarget("?action=open-stream&id=1234"))
                .isEqualTo(new ChatLinks.StreamTarget(1234L, null));
        assertThat(ChatLinks.openStreamTarget("http://mcp.internal/?action=open-stream&id=12&recordNo=5"))
                .isEqualTo(new ChatLinks.StreamTarget(12L, 5L));
        assertThat(ChatLinks.isStroomLink("?action=open-stream&id=12")).isTrue();
        // Nothing else is acted on.
        assertThat(ChatLinks.openStreamTarget("?action=open-stream&id=0")).isNull();
        assertThat(ChatLinks.openStreamTarget("?action=open-stream&id=x")).isNull();
        assertThat(ChatLinks.openStreamTarget("?action=open-stream&id=12&recordNo=-1")).isNull();
        assertThat(ChatLinks.openStreamTarget("?action=open-stream&id=12&id=13")).isNull();
        assertThat(ChatLinks.openStreamTarget("?action=delete&id=12")).isNull();
        assertThat(ChatLinks.isStroomLink("https://example.com/?id=12")).isFalse();
    }


    @Test
    void aChartsLinkToAnEventIsTheOneTheModelWritesAndOpensTheEvent() {
        final String link = ChatLinks.openStreamLink(1234, 5);

        assertThat(link).isEqualTo("?action=open-stream&id=1234&recordNo=5");
        assertThat(ChatLinks.openStreamTarget(link)).isEqualTo(new ChatLinks.StreamTarget(1234, 5L));
    }
}
