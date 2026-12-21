/*
 * Copyright 2018 Crown Copyright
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

package stroom.meta.api;

import stroom.data.retention.api.DataRetentionRuleAction;
import stroom.data.retention.api.DataRetentionTracker;
import stroom.data.retention.shared.DataRetentionDeleteSummary;
import stroom.data.retention.shared.DataRetentionRules;
import stroom.data.retention.shared.FindDataRetentionImpactCriteria;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.SelectionSummary;
import stroom.meta.shared.SimpleMeta;
import stroom.meta.shared.Status;
import stroom.processor.shared.FeedDependency;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.ResultPage;
import stroom.util.time.TimePeriod;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface MetaService {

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

    /**
     * Create meta data with the supplied properties.
     *
     * @param properties The properties that the newly created meta data will have.
     * @return A new locked meta data ready to associate written data with.
     */
    Meta create(MetaProperties properties);

    /**
     * Create meta data with the supplied properties.
     *
     * @param properties The properties that the newly created meta data will have.
     * @param status     The status that the newly created meta data will have.
     * @return A new locked meta data ready to associate written data with.
     */
    Meta create(MetaProperties properties, Status status);

    /**
     * Get meta data from the meta service by id.
     *
     * @param id The id of the meta data to retrieve.
     * @return An unlocked meta data for the supplied id or null if no unlocked meta data can be found.
     */
    Meta getMeta(long id);

    /**
     * Get meta data from the meta service by id.
     *
     * @param id        The id of the meta data to retrieve.
     * @param anyStatus Whether to allow locked or deleted meta data records to be returned.
     * @return An unlocked meta data for the supplied id or null if no unlocked meta data records
     * can be found unless anyStatus is true.
     */
    Meta getMeta(long id, boolean anyStatus);

    /**
     * Change the status of the specified meta data if the current status is as specified.
     *
     * @param meta          The meta data to change the status for.
     * @param currentStatus The current status.
     * @param newStatus     The new status.
     * @return The updated meta data.
     */
    Meta updateStatus(Meta meta, Status currentStatus, Status newStatus);

    /// Changes the status of the specified meta data if the current status is as specified and, in the same
    /// update, stores its stream attributes.
    ///
    /// Only the numeric attributes in `MetaFields.getExtendedFields()` are stored. Attributes with any other name,
    /// or with a value that is not a whole number, are ignored. Nothing is stored if the status does not change.
    ///
    /// @param meta          The meta data to change the status for.
    /// @param currentStatus The current status.
    /// @param newStatus     The new status.
    /// @param attributes    The attributes to store. May be empty.
    /// @return The updated meta data.
    Meta updateStatus(Meta meta, Status currentStatus, Status newStatus, AttributeMap attributes);

    /**
     * Change the status of meta data records that match the supplied criteria.
     *
     * @param criteria      The criteria to match meta data records with.
     * @param currentStatus The current status.
     * @param status        The new status.
     * @return The number of meta data records that are updated.
     */
    int updateStatus(FindMetaCriteria criteria, Status currentStatus, Status status);

    /**
     * Get the meta stored on the database for the stream identified by meta.
     *
     * @param meta The stream to get attributes for.
     * @return An {@link AttributeMap} containing the attributes, or an empty {@link AttributeMap}
     */
    AttributeMap getAttributes(Meta meta);

    /**
     * Delete meta data by id. Note that this method will only delete unlocked meta data records.
     * Note that this method only changes the status of meta data to be deleted and does not actually delete
     * the meta data.
     *
     * @param id The id of the meta data to delete.
     * @return The number of meta data records deleted.
     */
    int delete(long id);

    int delete(List<DataRetentionRuleAction> ruleActions,
               TimePeriod deletionPeriod);

    /**
     * Delete meta data by id with an option to delete regardless of lock status.
     * Note that this method only changes the status of meta data to be deleted and does not actually delete
     * the meta data.
     *
     * @param id        The id of the meta data to delete.
     * @param lockCheck Choose if the service should only delete unlocked meta data records.
     * @return The number of items deleted.
     */
    int delete(long id, boolean lockCheck);

    /**
     * Find out how many meta data records are locked (used in tests).
     *
     * @return A count of the number of locked meta data records.
     */
    int getLockCount();

    /**
     * Get a set of all unique feed names used by meta data records.
     *
     * @return A list of all unique feed names used by meta data records.
     */
    Set<String> getFeeds();

    /**
     * Get a set of all type names used by meta data records.
     *
     * @return A list of all unique type names used by meta data records.
     */
    Set<String> getTypes();

    /**
     * Get a set of all raw type names used by meta data records. I.e. types used for
     * the receipt of raw data.
     *
     * @return A list of all raw type names used by meta data records.
     */
    Set<String> getRawTypes();

    /**
     * Get a set of all data format names used by meta data records.
     *
     * @return A list of all unique data format names used by meta data records.
     */
    Set<String> getDataFormats();

    /**
     * Return true if the passed meta type name is a 'raw' type, i.e. used for receipt of
     * raw data.
     */
    default boolean isRaw(final String typeName) {
        return typeName != null
               && getRawTypes().contains(typeName);
    }

    /**
     * Find meta data records that match the specified criteria.
     *
     * @param criteria The criteria to find matching meta data records with.
     * @return A list of matching meta data records.
     */
    ResultPage<Meta> find(FindMetaCriteria criteria);

    /**
     * Find meta data records and attributes that match the specified criteria.
     *
     * @param criteria The criteria to find matching meta data records with.
     * @return A list of matching meta data records that includes attributes.
     */
    ResultPage<MetaRow> findRows(FindMetaCriteria criteria);

    /**
     * Find meta data records and attributes that match the specified criteria and are decorated with data
     * retention information.
     *
     * @param criteria The criteria to find matching meta data records with.
     * @return A list of matching meta data records that includes attributes.
     */
    ResultPage<MetaRow> findDecoratedRows(FindMetaCriteria criteria);

    /**
     * Find meta data records and attributes that are related to the supplied record id.
     *
     * @param id The id of the meta data to find related data for.
     * @return A list of matching meta data records that includes attributes.
     */
    List<MetaRow> findRelatedData(long id, boolean anyStatus);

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
     * Get a summary of the items included by the current selection.
     *
     * @param criteria The selection criteria.
     * @return An object that provides a summary of the current selection.
     */
    SelectionSummary getSelectionSummary(FindMetaCriteria criteria, DocumentPermission permission);


    /**
     * Get a summary of the parent items of the current selection for reprocessing purposes.
     *
     * @param criteria The selection criteria.
     * @return An object that provides a summary of the parent items of the current selection for
     * reprocessing purposes.
     */
    SelectionSummary getReprocessSelectionSummary(FindMetaCriteria criteria);

    /**
     * Get a summary of the parent items of the current selection for reprocessing purposes.
     *
     * @param criteria The selection criteria.
     * @return An object that provides a summary of the parent items of the current selection for
     * reprocessing purposes.
     */
    SelectionSummary getReprocessSelectionSummary(FindMetaCriteria criteria, DocumentPermission permission);

    /**
     * Return back a aet of meta data records that are effective for a period in
     * question. This API is only really applicable for reference data searches.
     *
     * @param criteria the search criteria
     * @return the list of matches
     */
    EffectiveMetaSet findEffectiveData(EffectiveMetaDataCriteria criteria);

    /**
     * Get a distinct list of processor UUIds for meta data matching the supplied criteria.
     *
     * @param criteria The criteria to find matching meta data processor UUIds for.
     * @return A distinct list of processor UUIds for meta data matching the supplied criteria.
     */
    List<String> getProcessorUuidList(FindMetaCriteria criteria);


    List<DataRetentionTracker> getRetentionTrackers();

    void setTracker(DataRetentionTracker dataRetentionTracker);

    void deleteTrackers(String rulesVersion);

    List<DataRetentionDeleteSummary> getRetentionDeleteSummary(String queryId,
                                                               DataRetentionRules rules,
                                                               FindDataRetentionImpactCriteria criteria);

    boolean cancelRetentionDeleteSummary(String queryId);

    Set<Long> findLockedMeta(Collection<Long> metaIdCollection);

    List<SimpleMeta> getLogicallyDeleted(Instant deleteThreshold,
                                         int batchSize,
                                         Set<Long> metaIdExcludeSet);

    /**
     * Gets a batch of {@link SimpleMeta} in ID order. Does not do any permission checking.
     *
     * @param minId     Minimum meta ID, inclusive
     * @param maxId     Optional maximum meta ID, inclusive
     * @param batchSize Number of {@link SimpleMeta}s to return
     * @return
     */
    List<SimpleMeta> findBatch(long minId,
                               Long maxId,
                               int batchSize);

    /**
     * Check if ids exist.
     *
     * @param ids A list of IDs to check the presence of
     * @return The sub-set of ids that exist in the database
     */
    Set<Long> exists(Set<Long> ids);

    /**
     * Find the minimum effective time of streams across a list of feed dependencies.
     *
     * @param feedDependencies The feed dependencies to use.
     * @return An effective time in milliseconds since epoch or null if none is applicable.
     */
    Instant getFeedDependencyEffectiveTime(List<FeedDependency> feedDependencies);
}
