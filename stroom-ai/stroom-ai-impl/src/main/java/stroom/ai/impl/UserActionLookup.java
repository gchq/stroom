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

package stroom.ai.impl;

import stroom.docref.DocRef;
import stroom.processor.shared.ProcessorFilter;

import java.util.Optional;
import java.util.Set;

/// What [UserActions] needs to know about Stroom's own state, as the current user sees it.
public interface UserActionLookup {

    /// @param id A processor filter's id.
    /// @return The filter, if it exists, is not deleted, and the user may see it.
    Optional<ProcessorFilter> filter(int id);

    /// @param docRef A document.
    /// @return The document with its name as Stroom has it, if it exists and the user may see it.
    Optional<DocRef> find(DocRef docRef);

    /// @param docRef A document.
    /// @return True if the user may edit it (Edit permission). False if they may not, or checking fails.
    boolean canEdit(DocRef docRef);

    /// @param docRef A document.
    /// @return Its documentation as saved: the `description` field its Documentation tab edits, or empty text if
    /// it has none set. Empty if the type has no such field, or the document can't be read or the user may not
    /// view it.
    Optional<String> savedDocumentation(DocRef docRef);

    /// @param folder A folder.
    /// @return The standing instructions doc (a Documentation doc named AGENTS) directly in it, if it has one the
    /// user may view.
    Optional<DocRef> instructionsIn(DocRef folder);

    /// Creates a folder's standing instructions doc (a Documentation doc named AGENTS) holding the text, and saves
    /// it, as the user. If it can't be filled it is deleted again, rather than left behind empty.
    ///
    /// @param folder The folder.
    /// @param text   Its text.
    /// @return The new document.
    /// @throws RuntimeException if the user may not create it there, or it can't be written.
    DocRef createInstructions(DocRef folder, String text);

    /// @param folder A folder.
    /// @return The skills doc (a Documentation doc named SKILLS) directly in it, if it has one the user may view.
    Optional<DocRef> skillsIn(DocRef folder);

    /// Creates a folder's skills doc (a Documentation doc named SKILLS) holding the text, and saves it, as the user.
    /// If it can't be filled it is deleted again, rather than left behind empty.
    ///
    /// @param folder The folder.
    /// @param text   Its text.
    /// @return The new document.
    /// @throws RuntimeException if the user may not create it there, or it can't be written.
    DocRef createSkills(DocRef folder, String text);

    /// @param docRef A document.
    /// @return The document's tags, empty if it has none or cannot be found.
    Set<String> tags(DocRef docRef);

    /// @param pipeline A pipeline.
    /// @return The names of the Elasticsearch indexes that the pipeline (or a pipeline it inherits from) writes
    /// to: the `indexName` of its Elastic indexing filters, as the pipeline that is lowest in the chain sets it, and
    /// those of the Elastic Index documents it names. A name may hold variables, e.g. `{year}`.
    Set<String> elasticIndexNames(DocRef pipeline);

    /// @param pipeline A pipeline.
    /// @return The Elasticsearch index names the pipeline wrote to before rename_index gave it another, as kept
    /// with it (`KeptMapping.readFormerIndexNames`): what they left on the cluster may be removed. None when it
    /// keeps none or the user may not view it.
    Set<String> formerElasticIndexNames(DocRef pipeline);

    /// @param pipeline A pipeline.
    /// @return The Elastic Clusters the pipeline (or a pipeline it inherits from) indexes into: the `cluster` of
    /// its Elastic indexing filters, as the pipeline that is lowest in the chain sets it, and those of the Elastic
    /// Index documents it names. None when it names none or the user may not view it.
    Set<DocRef> elasticClusters(DocRef pipeline);

    /// @param query A StroomQL query.
    /// @return The data source the query reads, if it names one that exists and the user may use (Use permission,
    /// as running the query needs). Empty otherwise, with no difference between the cases.
    Optional<DocRef> usableDataSource(String query);
}
