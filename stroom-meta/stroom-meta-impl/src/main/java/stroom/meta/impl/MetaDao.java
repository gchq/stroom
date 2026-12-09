/*
 * Copyright 2019 Crown Copyright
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

package stroom.meta.impl;

import stroom.data.retention.api.DataRetentionRuleAction;
import stroom.data.retention.shared.DataRetentionDeleteSummary;
import stroom.data.retention.shared.DataRetentionRules;
import stroom.data.retention.shared.FindDataRetentionImpactCriteria;
import stroom.entity.shared.ExpressionCriteria;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.EffectiveMetaDataCriteria;
import stroom.meta.api.EffectiveMetaSet;
import stroom.meta.api.MetaProperties;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.SelectionSummary;
import stroom.meta.shared.SimpleMeta;
import stroom.meta.shared.Status;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ValuesConsumer;
import stroom.util.shared.ResultPage;
import stroom.util.time.TimePeriod;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public interface MetaDao {

    /**
     * Get the current maximum id of any data.
     *
     * @return The maximum id of any data item or an empty optional if there is no data.
     */
    Optional<Long> getMaxId();

    /**
     * Get the current maximum id of any data with an id greater than or equal to the supplied id and a create
     * time less than or equal to the supplied time.
     *
     * @param minId           The lowest id to consider. Bounding the search matters because the database finds
     *                        the maximum id by working back down from the highest id there is, so without a
     *                        lower bound it reads the whole table when nothing matches.
     * @param maxCreateTimeMs The latest create time to consider.
     * @return The maximum id of any matching data item or an empty optional if there is none.
     */
    Optional<Long> getMaxId(long minId, long maxCreateTimeMs);

    Meta create(MetaProperties metaProperties);

    Meta create(MetaProperties metaProperties, Status status);

    void search(ExpressionCriteria criteria, FieldIndex fieldIndex, ValuesConsumer consumer);

    /// Gets the stream attributes held for each of the supplied meta records.
    ///
    /// @param metaIds The ids of the meta records to get attributes for.
    /// @return The attributes, keyed by meta id, then by attribute name. Attributes with no value are left out,
    /// as are meta records with no attribute values.
    Map<Long, Map<String, String>> getAttributes(Collection<Long> metaIds);

    int count(FindMetaCriteria criteria);

    /**
     * Find meta data records that match the specified criteria.
     *
     * @param criteria The criteria to find matching meta data records with.
     * @return A list of matching meta data records.
     */
    ResultPage<Meta> find(FindMetaCriteria criteria);

    /**
     * Find meta data for reprocessing where child records match the specified criteria.
     *
     * @param criteria The criteria to find matching meta data child records with.
     * @return A list of meta data for reprocessing where child records match the specified criteria.
     */
    ResultPage<Meta> findReprocess(FindMetaCriteria criteria);

    /**
     * Get a summary of the items included by the current selection.
     *
     * @param criteria The selection criteria.
     * @return An object that provides a summary of the current selection.
     */
    SelectionSummary getSelectionSummary(FindMetaCriteria criteria);

    /**
     * Get a summary of the parent items of the current selection for reprocessing purposes.
     *
     * @param criteria The selection criteria.
     * @return An object that provides a summary of the parent items of the current selection for reprocessing purposes.
     */
    SelectionSummary getReprocessSelectionSummary(FindMetaCriteria criteria);

    /**
     * A bulk update of status that uses a temporary table to avoid locks.
     */
    int updateStatus(FindMetaCriteria criteria,
                     Status currentStatus,
                     Status newStatus,
                     long statusTime,
                     boolean usesUniqueIds);

    /// Changes the status of the meta records with the ids in the criteria and, in the same statement, sets their
    /// stream attribute columns from the supplied attributes.
    ///
    /// Only the numeric attributes in `MetaFields.getExtendedFields()` are stored, each in its own column. An
    /// attribute with any other name, or with a value that is not a whole number, is ignored. Columns with no
    /// matching attribute are left as they are. A record whose status does not change gets no attribute values.
    ///
    /// @param criteria      The criteria selecting the records by id.
    /// @param currentStatus The status the records must have, or null for any status.
    /// @param newStatus     The new status.
    /// @param statusTime    The time of the status change, in epoch milliseconds.
    /// @param attributes    The attributes to take the column values from. May be null or empty.
    /// @return The number of records updated.
    int updateStatus(FindMetaCriteria criteria,
                     Status currentStatus,
                     Status newStatus,
                     long statusTime,
                     AttributeMap attributes);

    /**
     * Physically delete the records from the database.
     */
    int delete(Collection<Long> metaIds);

    List<DataRetentionDeleteSummary> getRetentionDeletionSummary(DataRetentionRules rules,
                                                                 FindDataRetentionImpactCriteria criteria);

    /**
     * @param ruleActions Must be sorted with highest priority rule first
     * @param period
     */
    int logicalDelete(List<DataRetentionRuleAction> ruleActions,
                      TimePeriod period);

    int getLockCount();

    /**
     * Get a distinct list of processor UUIds for meta data matching the supplied criteria.
     *
     * @param criteria The criteria to find matching meta data processor UUIds for.
     * @return A distinct list of processor UUIds for meta data matching the supplied criteria.
     */
    List<String> getProcessorUuidList(FindMetaCriteria criteria);

    EffectiveMetaSet getEffectiveStreams(EffectiveMetaDataCriteria effectiveMetaDataCriteria);

    Set<Long> findLockedMeta(Collection<Long> metaIdCollection);

    /**
     * Get a batch of logically deleted {@link SimpleMeta} records that are older than {@code deleteThreshold}.
     * Gets a batch of the youngest ones matching that condition.
     */
    List<SimpleMeta> getLogicallyDeleted(Instant deleteThreshold,
                                         int batchSize,
                                         final Set<Long> metaIdExcludeSet);

    List<SimpleMeta> findBatch(final long minId,
                               final Long maxId,
                               final int batchSize);

    /**
     * Check if ids exist.
     *
     * @param ids A list of IDs to check the presence of
     * @return The sub-set of ids that exist in the database
     */
    Set<Long> exists(Set<Long> ids);
}
