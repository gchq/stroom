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

package stroom.mcp.impl.e2e;

import stroom.docref.DocRef;
import stroom.documentation.impl.DocumentationStore;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerNode;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What the tools' retry of a stale save rests on: Stroom refuses a Documentation doc saved from a read that another
/// save has since overtaken (as a second node's would be), and saves one read again.
class TestE2eStaleDocumentationSave extends AbstractE2eTest {

    @Inject
    private DocumentationStore documentationStore;

    @Test
    void aDocumentationDocSavedFromAStaleReadIsRefused() {
        final ExplorerNode folder = folder("System/Stale save");
        final DocRef ref = new DocRef(DocumentationDoc.TYPE, documentationDoc(folder, "Notes", "first"));

        final DocumentationDoc first = asUser(admin, () -> documentationStore.readDocument(ref));
        final DocumentationDoc second = asUser(admin, () -> documentationStore.readDocument(ref));
        asUser(admin, () -> documentationStore.writeDocument(first.copy().data("from the first read").build()));

        assertThatThrownBy(() -> asUser(admin, () -> documentationStore.writeDocument(second.copy()
                .data("from the second read")
                .build())))
                .hasMessageContaining("modified by another user");
        final DocumentationDoc again = asUser(admin, () -> documentationStore.readDocument(ref));
        asUser(admin, () -> documentationStore.writeDocument(again.copy().data("read again").build()));
        assertThat(asUser(admin, () -> documentationStore.readDocument(ref)).getData()).isEqualTo("read again");
    }
}
