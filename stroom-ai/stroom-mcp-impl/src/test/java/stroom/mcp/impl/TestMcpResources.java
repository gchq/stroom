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

package stroom.mcp.impl;

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.downloads.AiDownloads;
import stroom.ai.impl.downloads.DownloadFile;
import stroom.ai.impl.downloads.DownloadKind;
import stroom.ai.impl.downloads.DownloadOffer;
import stroom.mcp.impl.McpResources.DownloadRef;
import stroom.util.shared.UserRef;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.ReadResourceResult;
import io.modelcontextprotocol.spec.McpSchema.TextResourceContents;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestMcpResources {

    private static final UserRef USER = UserRef.builder().uuid("u1").subjectId("u1").build();
    private static final String OFFER_ID = "0123456789ab";
    private static final DownloadFile TABLE = new DownloadFile("/outputs/q.md", "Event counts (east).csv",
            DownloadKind.TABLE, 18, 1L, null, "h1", null);
    private static final DownloadOffer OFFER = new DownloadOffer(OFFER_ID, 42, null, List.of(TABLE));

    private final AiDownloads downloads = Mockito.mock(AiDownloads.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final McpResources resources = new McpResources(new BundledKnowledge(), () -> downloads,
            () -> auditLog);

    @Test
    void anOfferedFilesUriIsItsOfferAndItsNameAndReadsBack() {
        final String uri = McpResources.downloadUri(OFFER, TABLE);

        assertThat(uri).isEqualTo("stroom://downloads/0123456789ab/Event%20counts%20%28east%29.csv");
        assertThat(McpResources.parseDownloadUri(uri))
                .contains(new DownloadRef(OFFER_ID, "Event counts (east).csv"));
        // A name with a plus, a percent sign or an ampersand reads back as it was.
        final DownloadFile odd = new DownloadFile("/outputs/a.md", "a+b 100% & c.md", DownloadKind.DOCUMENT, 1,
                null, 0, "h", null);
        assertThat(McpResources.parseDownloadUri(McpResources.downloadUri(OFFER, odd)))
                .map(DownloadRef::name)
                .contains("a+b 100% & c.md");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "stroom://downloads/0123456789ab/..",
            "stroom://downloads/0123456789ab/.",
            "stroom://downloads/0123456789ab/%2e%2e",
            "stroom://downloads/0123456789ab/..%2Fsecret.csv",
            "stroom://downloads/0123456789ab/a%5Cb.csv",
            "stroom://downloads/0123456789ab/../x.csv",
            "stroom://downloads/0123456789ab/outputs/x.csv",
            "stroom://downloads/0123456789ab/",
            "stroom://downloads/0123456789ab/%20",
            "stroom://downloads/0123456789ab/%zz.csv",
            "stroom://downloads/0123456789ab",
            "stroom://downloads/0123456789AB/a.csv",
            "stroom://downloads/0123456789a/a.csv",
            "stroom://downloads/../outputs/a.csv",
            "stroom://downloads//a.csv",
            "stroom://workspace/outputs/a.csv",
            "stroom://guide/xslt",
            "file:///etc/passwd"})
    void anyOtherUriIsNotAnOfferedFile(final String uri) {
        assertThat(McpResources.parseDownloadUri(uri)).isEmpty();
    }

    @Test
    void nullIsNotAnOfferedFile() {
        assertThat(McpResources.parseDownloadUri(null)).isEmpty();
    }

    @Test
    void aFileOfferedInTheSessionIsReadAsItDownloads() {
        final McpSession session = session("s1");
        session.keepOffer(OFFER);
        Mockito.when(downloads.read(OFFER, 0)).thenReturn(new AiDownloads.Read(TABLE, "host\r\nfw1\r\n", null));
        final String uri = McpResources.downloadUri(OFFER, TABLE);

        final ReadResourceResult result = resources.read(session, uri);

        assertThat(result.contents()).singleElement()
                .isInstanceOfSatisfying(TextResourceContents.class, text -> {
                    assertThat(text.uri()).isEqualTo(uri);
                    assertThat(text.mimeType()).isEqualTo("text/csv");
                    assertThat(text.text()).isEqualTo("host\r\nfw1\r\n");
                });
        Mockito.verify(auditLog).downloadRead(session.toolSession(), 42, OFFER_ID, TABLE, null);
    }

    @Test
    void anotherSessionsFileIsNotFoundAsOneNeverOfferedIsNot() {
        final McpSession owner = session("s1");
        owner.keepOffer(OFFER);
        final McpSession other = session("s2");
        final String uri = McpResources.downloadUri(OFFER, TABLE);
        final String never = "stroom://downloads/ffffffffffff/Event%20counts%20%28east%29.csv";

        final String otherSession = message(() -> resources.read(other, uri));
        final String neverOffered = message(() -> resources.read(other, never));

        assertThat(otherSession).isEqualTo("Unknown resource: " + uri);
        assertThat(neverOffered).isEqualTo("Unknown resource: " + never);
        // Nor a name the offer doesn't have, or a path.
        assertThat(message(() -> resources.read(owner, "stroom://downloads/0123456789ab/q.md")))
                .startsWith("Unknown resource: ");
        assertThat(message(() -> resources.read(owner, "stroom://downloads/0123456789ab/..")))
                .startsWith("Unknown resource: ");
        Mockito.verifyNoInteractions(downloads, auditLog);
    }

    @Test
    void aFileThatCantBeReadNowSaysWhy() {
        final McpSession session = session("s1");
        session.keepOffer(OFFER);
        Mockito.when(downloads.read(OFFER, 0)).thenReturn(new AiDownloads.Read(TABLE, null,
                "Event counts (east).csv: you no longer have access to 'ACME', which it came from."));

        assertThat(message(() -> resources.read(session, McpResources.downloadUri(OFFER, TABLE))))
                .isEqualTo("Event counts (east).csv: you no longer have access to 'ACME', which it came from.");
    }

    @Test
    void aSessionKeepsItsLatestOffersOnly() {
        final McpSession session = session("s1");
        for (int i = 0; i <= McpSession.MAX_OFFERS; i++) {
            session.keepOffer(new DownloadOffer(String.format("%012x", i), 42, null, List.of(TABLE)));
        }

        assertThat(session.offer(String.format("%012x", 0))).isEmpty();
        assertThat(session.offer(String.format("%012x", 1))).isPresent();
        assertThat(session.offer(String.format("%012x", McpSession.MAX_OFFERS))).isPresent();
        assertThat(session.offer("nonesuch")).isEqualTo(Optional.empty());
    }

    @Test
    void theGuidesAreReadAsBefore() {
        final ReadResourceResult result = resources.read(session("s1"), McpResources.GUIDE_PREFIX + "xslt");
        assertThat(((TextResourceContents) result.contents().getFirst()).text()).startsWith("#");
    }

    private static McpSession session(final String id) {
        return new McpSession(id, USER, new Implementation("client", "1"), null, McpSession.TransportKeeper.NONE);
    }

    private static String message(final Runnable read) {
        try {
            read.run();
        } catch (final McpError e) {
            return e.getMessage();
        }
        throw new AssertionError("Not refused");
    }
}
