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

import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.dashboard.shared.DashboardDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentActionHandler;
import stroom.docstore.shared.AbstractDoc;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// A new version of a Lucene indexing pipeline writes to a new Index doc of its own, beside the old one, as a new
/// version of an Elasticsearch indexing pipeline writes to a new index: a Lucene Index doc owns its shards, so the
/// dashboards searching it are moved to the new doc by the user once it holds everything, rather than the doc being
/// pointed elsewhere. copy_pipeline proposes the new doc's name with the version's other names, checks it free in
/// Stroom and makes it in the build with the old doc's settings and fields and the plan's; the build's test index
/// stands in for it while the build is open ([BuildTestIndexes]), so it is empty when promoted. Promotion moves it to
/// production beside the old doc, which it never changes, and says the cut-over as the user's steps, naming the
/// dashboards that use the old doc.
class LuceneIndexVersions {

    /// The build record's key, on a new Index doc's entry, for the UUID of the Index doc it is a new version of.
    static final String VERSION_OF = "version_of";

    private static final String LUCENE_FILTER = "IndexingFilter";
    private static final String INDEX = "index";
    // The most names tried for a free one.
    private static final int MOST_NAMES_TRIED = 20;

    private final WriteGuard guard;
    private final BuildRecords records;
    private final DocumentAccess documentAccess;
    private final IndexFields indexFields;
    private final PipelineIndex pipelineIndex;

    /// @param guard          Says which build a document is in, and makes the new Index doc there.
    /// @param records        Records which Index doc a new one is a version of.
    /// @param documentAccess Reads and writes the Index docs, as the user.
    /// @param indexFields    Copies the old doc's fields, and adds a plan's.
    /// @param pipelineIndex  Finds Index docs by name, and the documents that use one.
    @Inject
    LuceneIndexVersions(final WriteGuard guard,
                        final BuildRecords records,
                        final DocumentAccess documentAccess,
                        final IndexFields indexFields,
                        final PipelineIndex pipelineIndex) {
        this.guard = guard;
        this.records = records;
        this.documentAccess = documentAccess;
        this.indexFields = indexFields;
        this.pipelineIndex = pipelineIndex;
    }

    /// The Lucene Index docs outside any build a pipeline's IndexingFilters write to: a new version of the pipeline
    /// writes to a new Index doc in each one's place.
    ///
    /// @param merged The pipeline, merged.
    /// @return Each IndexingFilter's id with the Index doc it names, where that is outside any build.
    Map<String, DocRef> productionIndexes(final MergedPipeline merged) {
        final Map<String, DocRef> out = new LinkedHashMap<>();
        for (final Map.Entry<String, String> element : merged.elements().entrySet()) {
            if (!LUCENE_FILTER.equals(element.getValue())) {
                continue;
            }
            if (merged.properties().get(new ElementProperty(element.getKey(), INDEX)) instanceof final Map<?, ?> doc
                && doc.get("uuid") != null) {
                final DocRef ref = new DocRef(LuceneIndexDoc.TYPE, String.valueOf(doc.get("uuid")));
                if (guard.buildOf(ref).isEmpty()) {
                    out.put(element.getKey(), new DocRef(LuceneIndexDoc.TYPE, ref.getUuid(), nameOf(ref,
                            doc.get("name"))));
                }
            }
        }
        return out;
    }

    /// The name proposed for a new version's Index doc: the old doc's name as the pipeline's version changes
    /// ([VersionNames#following]), or the next version after it where an Index doc has that name already.
    ///
    /// @param oldName The old Index doc's name, e.g. `Azure Audit V1.0`.
    /// @param from    The pipeline's version token, or null.
    /// @param to      The new version's token, or null.
    /// @param held    The names it may hold whose version tokens are theirs.
    /// @return The name proposed, e.g. `Azure Audit V1.1`.
    String proposed(final String oldName, final String from, final String to, final Collection<String> held) {
        String name = VersionNames.following(oldName, from, to, held);
        for (int tried = 1; tried < MOST_NAMES_TRIED && taken(name).isPresent(); tried++) {
            name = VersionNames.next(name, held);
        }
        return name;
    }

    /// @param name A name for a new Index doc.
    /// @return The Lucene Index doc (one the user can view) already of that name, any case; empty when it is free.
    Optional<DocRef> taken(final String name) {
        if (NullSafe.isBlankString(name)) {
            return Optional.empty();
        }
        return pipelineIndex.named(LuceneIndexDoc.TYPE, name, MOST_NAMES_TRIED).stream()
                .filter(doc -> name.equalsIgnoreCase(doc.getName()))
                .findFirst();
    }

    /// Makes a new version's Index doc in the build: the old doc's settings and fields, the plan's fields it lacks,
    /// and a record of the doc it is a new version of.
    ///
    /// @param build    The build.
    /// @param original The old Index doc, outside any build.
    /// @param name     The new doc's name, as the user confirmed it.
    /// @param plan     The index plan the new version's indexing XSLT keeps, or null for none.
    /// @return The new Index doc.
    /// @throws ToolRefusal where the old doc can't be read.
    DocRef make(final String build, final DocRef original, final String name, final FieldPlan plan) {
        final LuceneIndexDoc old = documentAccess.read(original, LuceneIndexDoc.class)
                .orElseThrow(() -> new ToolRefusal("Index " + original.getUuid() + " can't be read: it doesn't "
                                                   + "exist, or you don't have permission to view it"));
        final DocRef created = guard.create(LuceneIndexDoc.TYPE, name, build, null, false, IndexExamples.ROLE);
        records.update(build, created, entry -> entry.put(VERSION_OF, original.getUuid()));
        final LuceneIndexDoc doc = documentAccess.read(created, LuceneIndexDoc.class)
                .orElseThrow(() -> new ToolRefusal("The new Index doc '" + name + "' was made but can't be read"));
        write(doc.copy()
                .description(old.getDescription())
                .volumeGroupName(old.getVolumeGroupName())
                .timeField(old.getTimeField())
                .partitionBy(old.getPartitionBy())
                .partitionSize(old.getPartitionSize())
                .shardsPerPartition(old.getShardsPerPartition())
                .maxDocsPerShard(old.getMaxDocsPerShard())
                .retentionDayAge(old.getRetentionDayAge())
                .defaultExtractionPipeline(old.getDefaultExtractionPipeline())
                .build());
        indexFields.copyLuceneFields(new DocRef(LuceneIndexDoc.TYPE, old.getUuid(), old.getName()), created);
        if (plan != null && FieldPlan.LUCENE.equals(plan.backend())) {
            indexFields.addPromotedLuceneFields(created, plan);
        }
        return new DocRef(LuceneIndexDoc.TYPE, created.getUuid(), name);
    }

    /// The new Index docs a promotion moves out of the build, each with the old doc it is a new version of.
    ///
    /// @param plan The promotion's steps.
    /// @return Each new Index doc's UUID with the old doc's UUID, in the plan's order.
    static Map<String, String> newVersions(final List<PromotionLayout.Step> plan) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final PromotionLayout.Step step : plan) {
            if (PromotionLayout.MOVE.equals(step.action()) && LuceneIndexDoc.TYPE.equals(step.doc().get("type"))
                && step.doc().get(VERSION_OF) != null) {
                out.put(String.valueOf(step.doc().get("uuid")), String.valueOf(step.doc().get(VERSION_OF)));
            }
        }
        return out;
    }

    /// Each new version's Index doc the promotion moves, said briefly for the review before approval: made beside the
    /// old one, which is unchanged, the dashboards the user's to update once its indexing has processed everything
    /// (the promotion's next steps name them).
    ///
    /// @param plan The promotion's steps.
    /// @return A line for each new Index doc; none where the promotion moves none.
    List<String> reviewSaid(final List<PromotionLayout.Step> plan) {
        final List<String> out = new ArrayList<>();
        newVersions(plan).forEach((fresh, oldUuid) -> {
            final String freshName = nameOf(new DocRef(LuceneIndexDoc.TYPE, fresh), null);
            final String oldName = nameOf(new DocRef(LuceneIndexDoc.TYPE, oldUuid), null);
            out.add("A new Index doc '" + freshName + "' goes to production beside '" + oldName + "', which is "
                    + "unchanged: once its indexing has processed every stream, you update the dashboards that use '"
                    + oldName + "' to use it (named in the next steps once promoted).");
        });
        return out;
    }

    /// The cut-over from each old Index doc to its new version's, as the user's steps once the new version's filters
    /// are enabled: let the indexing finish, update each dashboard that uses the old doc to use the new one (each
    /// linked, from Stroom's dependencies), then disable the old indexing and delete the old doc and its shards. Said
    /// as facts: the tools change none of it.
    ///
    /// @param links How the caller links to Stroom.
    /// @param plan  The promotion's steps.
    /// @return The steps' sentences, two for each new Index doc; none where the promotion moved none.
    List<String> cutOver(final StroomLinks links, final List<PromotionLayout.Step> plan) {
        final List<String> out = new ArrayList<>();
        for (final PromotionLayout.Step step : plan) {
            final String oldUuid = newVersions(List.of(step)).get(String.valueOf(step.doc().get("uuid")));
            if (oldUuid == null) {
                continue;
            }
            final DocRef fresh = new DocRef(LuceneIndexDoc.TYPE, String.valueOf(step.doc().get("uuid")),
                    String.valueOf(step.doc().get("name")));
            final DocRef old = new DocRef(LuceneIndexDoc.TYPE, oldUuid, nameOf(new DocRef(LuceneIndexDoc.TYPE,
                    oldUuid), null));
            final List<DocRef> dashboards = pipelineIndex.dependants(DashboardDoc.TYPE, old);
            final List<DocRef> indexing = pipelineIndex.dependants(PipelineDoc.TYPE, old);
            final String oldLink = PromotionLinks.link(links, old, "Lucene index");
            out.add("Once the indexing filter has processed every stream into the "
                    + PromotionLinks.link(links, fresh, "Lucene index") + " (the new version's, beside the "
                    + oldLink + ", which is unchanged), " + (dashboards.isEmpty()
                    ? "no dashboard needs updating: none uses '" + old.getName() + "'."
                    : "update each dashboard that uses '" + old.getName() + "' to use '" + fresh.getName()
                      + "' instead: " + String.join(", ", dashboards.stream()
                            .map(dashboard -> PromotionLinks.link(links, dashboard, "dashboard"))
                            .toList()) + "."));
            out.add("When you are satisfied with '" + fresh.getName() + "', disable the processor filters indexing "
                    + "into '" + old.getName() + "'" + (indexing.isEmpty()
                    ? ""
                    : " (on the Processors tab of the " + String.join(", ", indexing.stream()
                            .map(pipeline -> PromotionLinks.link(links, pipeline, "pipeline"))
                            .toList()) + ")") + ", then delete '" + old.getName() + "' and its shards.");
        }
        return out;
    }

    // A document's name: the one given, else as Stroom has it, else its UUID.
    private String nameOf(final DocRef ref, final Object given) {
        if (given != null && NullSafe.isNonBlankString(String.valueOf(given))) {
            return String.valueOf(given);
        }
        return documentAccess.findDocRef(ref.getUuid())
                .map(DocRef::getName)
                .filter(NullSafe::isNonBlankString)
                .orElse(ref.getUuid());
    }

    @SuppressWarnings("unchecked")
    private void write(final LuceneIndexDoc doc) {
        final DocumentActionHandler<AbstractDoc> handler = documentAccess.handler(LuceneIndexDoc.TYPE)
                .orElseThrow(() -> new ToolRefusal("Stroom has no " + LuceneIndexDoc.TYPE + " store"));
        handler.writeDocument(doc);
    }
}
