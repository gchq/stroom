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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/// Which catalogue of its feed's source notes a build works on ([GroupCatalogues]): its source type group's, as the
/// build's own registry's scope names it ([RecordSourceTypesTool] records the group with the scope), else the feed's
/// one catalogue (a build of no group). Every reader of a build's source notes reads them through here, so they agree
/// on the catalogue.
final class BuildCatalogueGroup {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(BuildCatalogueGroup.class);

    private BuildCatalogueGroup() {
        // Static only.
    }

    /// @param guard          Finds the build's documents.
    /// @param documentAccess Reads them, as the user.
    /// @param build          A build, or null.
    /// @return The source type group the build's own registry's scope names; empty for a build of no group (or none).
    static Optional<String> of(final WriteGuard guard, final DocumentAccess documentAccess, final String build) {
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        try {
            for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
                if (!DocumentationDoc.TYPE.equals(doc.type())
                    || !FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_TYPES)) {
                    continue;
                }
                final Optional<String> group = documentAccess.read(doc.docRef(), DocumentationDoc.class)
                        .map(read -> SourceTypeRegistry.read(BuildRecords.bodyText(read)))
                        .flatMap(state -> scopedGroup(build, state));
                if (group.isPresent()) {
                    return group;
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source type group read for build {}: {}", build,
                    e.getMessage()));
        }
        return Optional.empty();
    }

    /// A build's source notes as it reads them: its group's catalogue lifted to the top ([GroupCatalogues#view]).
    ///
    /// @param guard          Finds the build's documents.
    /// @param documentAccess Reads them.
    /// @param build          The build.
    /// @param stored         The notes as the doc holds them, or null.
    /// @return The view; null for null notes.
    static Map<String, Object> view(final WriteGuard guard,
                                    final DocumentAccess documentAccess,
                                    final String build,
                                    final Map<String, Object> stored) {
        return stored == null
                ? null
                : GroupCatalogues.view(stored, of(guard, documentAccess, build).orElse(null));
    }

    /// As [#of], from a build's documents as its listing gives them (`type`, `uuid`, `name`).
    ///
    /// @param documentAccess Reads them.
    /// @param docs           The build's documents.
    /// @param build          The build, or null to take the group its registry's scope names whatever build
    ///                       chose it.
    /// @return The group; empty for a build of no group.
    static Optional<String> ofDocs(final DocumentAccess documentAccess,
                                   final List<Map<String, Object>> docs,
                                   final String build) {
        try {
            for (final Map<String, Object> doc : NullSafe.list(docs)) {
                final String name = String.valueOf(doc.get("name"));
                if (!DocumentationDoc.TYPE.equals(doc.get("type"))
                    || !FeedDocNames.isNamed(name, FeedDocNames.SOURCE_TYPES)) {
                    continue;
                }
                final Optional<String> group = documentAccess.read(new DocRef(DocumentationDoc.TYPE,
                                String.valueOf(doc.get("uuid")), name), DocumentationDoc.class)
                        .map(read -> SourceTypeRegistry.read(BuildRecords.bodyText(read)))
                        .flatMap(state -> scopedGroup(build, state));
                if (group.isPresent()) {
                    return group;
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No source type group read for build {}: {}", build,
                    e.getMessage()));
        }
        return Optional.empty();
    }

    // The group a registry's scope names, where the scope is the build's (any build's for null).
    private static Optional<String> scopedGroup(final String build, final Map<String, Object> state) {
        if (state == null) {
            return Optional.empty();
        }
        final Map<String, Object> scope = JsonValues.mapOrEmpty(state.get("scope"));
        if (build != null && !build.equals(JsonValues.text(scope.get(SourceTypeScope.BUILD)))) {
            return Optional.empty();
        }
        final String group = JsonValues.text(scope.get(RecordSourceTypesTool.SCOPE_GROUP)).strip();
        return group.isEmpty()
                ? Optional.empty()
                : Optional.of(group);
    }
}
