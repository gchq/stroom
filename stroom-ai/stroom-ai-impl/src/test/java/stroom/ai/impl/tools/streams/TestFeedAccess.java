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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.feed.shared.FeedDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestFeedAccess {

    private final DocFinder docFinder = Mockito.mock(DocFinder.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final FeedAccess feedAccess = new FeedAccess(() -> docFinder, documentAccess);

    @Test
    void aFeedNoLongerFoundIsMissing() {
        Mockito.when(docFinder.findByName(FeedDoc.TYPE, "GONE")).thenReturn(List.of());

        assertThat(feedAccess.isMissing("GONE")).isTrue();
        assertThat(feedAccess.canView("GONE")).isFalse();
    }

    @Test
    void aFeedTheUserCantViewIsNotMissing() {
        final DocRef secret = new DocRef(FeedDoc.TYPE, "s", "SECRET");
        Mockito.when(docFinder.findByName(FeedDoc.TYPE, "SECRET")).thenReturn(List.of(secret));
        Mockito.when(documentAccess.canView(secret)).thenReturn(false);

        assertThat(feedAccess.isMissing("SECRET")).isFalse();
        assertThat(feedAccess.canView("SECRET")).isFalse();
    }

    @Test
    void aBlankNameOrAFailedSearchIsNotMissing() {
        Mockito.when(docFinder.findByName(FeedDoc.TYPE, "BROKEN")).thenThrow(new IllegalStateException("down"));

        assertThat(feedAccess.isMissing(null)).isFalse();
        assertThat(feedAccess.isMissing(" ")).isFalse();
        assertThat(feedAccess.isMissing("BROKEN")).isFalse();
    }
}
