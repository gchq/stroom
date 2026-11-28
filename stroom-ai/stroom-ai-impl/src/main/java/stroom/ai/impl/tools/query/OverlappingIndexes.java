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

package stroom.ai.impl.tools.query;

import stroom.ai.api.ElasticIndexResolver;
import stroom.ai.api.ElasticIndexResolver.Resolved;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Elastic Index docs over the same indices, read once: each doc's index name (an index, a data stream, an alias or
/// a pattern) resolved to its concrete indices on its cluster, a doc whose indices are all within another's on the
/// same cluster is left out for the wider one, and of docs with the same indices the first is read. Docs that only
/// partly overlap are both read (their events are counted once when merged), docs on different clusters never
/// overlap, and a doc that can't be resolved (or resolves to nothing) is read as it is.
public final class OverlappingIndexes {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(OverlappingIndexes.class);

    private OverlappingIndexes() {
    }

    /// Leaves out the docs another one's indices cover.
    ///
    /// @param resolverProvider Resolves each Elastic Index doc's index name, as the user; null, or one that can't
    ///                         give a resolver, for none (every doc read).
    /// @param docs             The docs to read, in order; any that isn't an Elastic Index is read as it is.
    /// @return The docs to read, in order, and those left out, each with the doc read instead.
    public static Reduced reduce(final Provider<ElasticIndexResolver> resolverProvider, final List<DocRef> docs) {
        final List<DocRef> all = NullSafe.list(docs);
        final List<DocRef> elastic = all.stream()
                .filter(doc -> doc != null && ElasticIndexDoc.TYPE.equals(doc.getType()))
                .distinct()
                .toList();
        final ElasticIndexResolver resolver = elastic.size() < 2
                ? null
                : resolver(resolverProvider);
        if (resolver == null) {
            return new Reduced(all, List.of());
        }
        final Map<DocRef, Resolved> resolved = new LinkedHashMap<>();
        for (final DocRef doc : elastic) {
            final Resolved one = resolve(resolver, doc);
            if (one.resolved() && one.cluster() != null && !one.indices().isEmpty()) {
                resolved.put(doc, one);
            }
        }
        final Map<DocRef, Skipped> skipped = new LinkedHashMap<>();
        final List<DocRef> order = List.copyOf(resolved.keySet());
        for (int i = 0; i < order.size(); i++) {
            final DocRef doc = order.get(i);
            final Resolved own = resolved.get(doc);
            DocRef widest = null;
            for (int j = 0; j < order.size(); j++) {
                final Resolved other = resolved.get(order.get(j));
                if (j == i || !own.cluster().equals(other.cluster())
                    || !Set.copyOf(other.indices()).containsAll(own.indices())) {
                    continue;
                }
                // Covered: by a wider doc, or by an earlier one over the same indices.
                final boolean wider = other.indices().size() > own.indices().size();
                if ((wider || j < i) && (widest == null
                                         || other.indices().size() > resolved.get(widest).indices().size())) {
                    widest = order.get(j);
                }
            }
            if (widest != null) {
                skipped.put(doc, new Skipped(doc, widest,
                        resolved.get(widest).indices().size() == own.indices().size()));
            }
        }
        final Set<DocRef> left = new LinkedHashSet<>(skipped.keySet());
        final List<DocRef> read = new ArrayList<>();
        for (final DocRef doc : all) {
            if (!left.contains(doc)) {
                read.add(doc);
            }
        }
        return new Reduced(read, List.copyOf(skipped.values()));
    }

    private static ElasticIndexResolver resolver(final Provider<ElasticIndexResolver> resolverProvider) {
        if (resolverProvider == null) {
            return null;
        }
        try {
            return resolverProvider.get();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No Elastic Index resolver: {}", e.getMessage()), e);
            return null;
        }
    }

    private static Resolved resolve(final ElasticIndexResolver resolver, final DocRef doc) {
        try {
            final Resolved one = resolver.resolve(doc);
            return one == null
                    ? Resolved.failed("no answer")
                    : one;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("{} wasn't resolved: {}", doc, e.getMessage()), e);
            return Resolved.failed(e.getMessage());
        }
    }


    // --------------------------------------------------------------------------------


    /// A doc left out, its indices read through another.
    ///
    /// @param doc    The doc left out.
    /// @param readIn The doc read instead, whose indices include all of its.
    /// @param same   True where the two name the same indices; false where the other's are wider.
    public record Skipped(DocRef doc, DocRef readIn, boolean same) {

        /// @return Why it was left out, in a few words, e.g. `its indices are all among those of Mail, read once
        /// there`.
        public String why() {
            final String other = NullSafe.nonBlankStringElse(readIn.getName(), readIn.getUuid());
            return same
                    ? "the same indices as " + other + ", read once there"
                    : "its indices are all among those of " + other + ", read once there";
        }
    }


    // --------------------------------------------------------------------------------


    /// The docs to read.
    ///
    /// @param read    Those to read, in order.
    /// @param skipped Those left out, each with the doc read instead.
    public record Reduced(List<DocRef> read, List<Skipped> skipped) {

        /// Copies the lists.
        public Reduced {
            read = List.copyOf(read);
            skipped = List.copyOf(skipped);
        }
    }
}
