/*
 * Copyright 2020 Crown Copyright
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

package stroom.index.impl;

import stroom.docref.DocRef;
import stroom.event.logging.api.StroomEventLoggingService;
import stroom.event.logging.api.StroomEventLoggingUtil;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.index.impl.IndexShardManager.IndexShardAction;
import stroom.index.shared.AddField;
import stroom.index.shared.DeleteField;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.IndexResource;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.UpdateField;
import stroom.node.api.NodeCallUtil;
import stroom.node.api.NodeInfo;
import stroom.node.api.NodeService;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.IndexField;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.jersey.UriBuilderUtil;
import stroom.util.jersey.WebTargetFactory;
import stroom.util.rest.RestUtil;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResourcePaths;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Selection;

import event.logging.ComplexLoggedOutcome;
import event.logging.CreateEventAction;
import event.logging.DeleteEventAction;
import event.logging.EventAction;
import event.logging.UpdateEventAction;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;

import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@AutoLogged
class IndexResourceImpl implements IndexResource {

    private static final String NO_EDIT_MESSAGE = "No index given, or no permission to edit it";

    private final Provider<IndexStore> indexStoreProvider;
    private final Provider<IndexShardService> indexShardServiceProvider;
    private final Provider<IndexShardManager> indexShardManagerProvider;
    private final Provider<IndexFieldService> indexFieldServiceProvider;
    private final Provider<NodeService> nodeServiceProvider;
    private final Provider<NodeInfo> nodeInfoProvider;
    private final Provider<WebTargetFactory> webTargetFactoryProvider;
    private final Provider<SecurityContext> securityContextProvider;
    private final Provider<StroomEventLoggingService> stroomEventLoggingServiceProvider;

    @Inject
    IndexResourceImpl(final Provider<IndexStore> indexStoreProvider,
                      final Provider<IndexShardService> indexShardServiceProvider,
                      final Provider<IndexShardManager> indexShardManagerProvider,
                      final Provider<IndexFieldService> indexFieldServiceProvider,
                      final Provider<NodeService> nodeServiceProvider,
                      final Provider<NodeInfo> nodeInfoProvider,
                      final Provider<WebTargetFactory> webTargetFactoryProvider,
                      final Provider<SecurityContext> securityContextProvider,
                      final Provider<StroomEventLoggingService> stroomEventLoggingServiceProvider) {
        this.indexStoreProvider = indexStoreProvider;
        this.indexShardServiceProvider = indexShardServiceProvider;
        this.indexShardManagerProvider = indexShardManagerProvider;
        this.indexFieldServiceProvider = indexFieldServiceProvider;
        this.nodeServiceProvider = nodeServiceProvider;
        this.nodeInfoProvider = nodeInfoProvider;
        this.webTargetFactoryProvider = webTargetFactoryProvider;
        this.securityContextProvider = securityContextProvider;
        this.stroomEventLoggingServiceProvider = stroomEventLoggingServiceProvider;
    }

    @Override
    public LuceneIndexDoc fetch(final String uuid) {
        return indexStoreProvider.get().readDocument(getDocRef(uuid));
    }

    @Override
    public LuceneIndexDoc update(final String uuid, final LuceneIndexDoc doc) {
        if (doc.getUuid() == null || !doc.getUuid().equals(uuid)) {
            throw new EntityServiceException("The document UUID must match the update UUID");
        }
        return indexStoreProvider.get().writeDocument(doc);
    }

    private DocRef getDocRef(final String uuid) {
        return DocRef.builder()
                .uuid(uuid)
                .type(LuceneIndexDoc.TYPE)
                .build();
    }

    @Override
    public ResultPage<IndexShard> find(final FindIndexShardCriteria criteria) {
        return indexShardServiceProvider.get().find(criteria);
    }

    @Override
    public Long deleteIndexShards(final String nodeName, final FindIndexShardCriteria criteria) {
        return performShardAction(nodeName, criteria, IndexResource.SHARD_DELETE_SUB_PATH, IndexShardAction.DELETE);
    }

    @Override
    @AutoLogged(value = OperationType.PROCESS, verb = "Flushing index shards to disk")
    public Long flushIndexShards(final String nodeName, final FindIndexShardCriteria criteria) {
        return performShardAction(nodeName, criteria, IndexResource.SHARD_FLUSH_SUB_PATH, IndexShardAction.FLUSH);
    }

    private Long performShardAction(final String nodeName,
                                    final FindIndexShardCriteria criteria,
                                    final String subPath,
                                    final IndexShardAction action) {
        RestUtil.requireNonNull(nodeName, "nodeName not supplied");

        // If this is the node that was contacted then just resolve it locally
        if (NodeCallUtil.shouldExecuteLocally(nodeInfoProvider.get(), nodeName)) {
            return indexShardManagerProvider.get().performAction(criteria, action);
        } else {
            final String url = NodeCallUtil
                                       .getBaseEndpointUrl(nodeInfoProvider.get(), nodeServiceProvider.get(), nodeName)
                               + ResourcePaths.buildAuthenticatedApiPath(IndexResource.BASE_PATH, subPath);
            try {
                // A different node to make a rest call to the required node
                WebTarget webTarget = webTargetFactoryProvider.get().create(url);
                webTarget = UriBuilderUtil.addParam(webTarget, "nodeName", nodeName);
                // Deleting or flushing many shards can take minutes
                final Response response = nodeServiceProvider.get()
                        .withLongReadTimeout(webTarget.request(MediaType.APPLICATION_JSON))
                        .post(Entity.json(criteria));
                if (response.getStatus() == Status.NOT_FOUND.getStatusCode()) {
                    throw new NotFoundException(response);
                } else if (response.getStatus() != Status.OK.getStatusCode()) {
                    throw new WebApplicationException(response);
                }

                return response.readEntity(Long.class);
            } catch (final Throwable e) {
                throw NodeCallUtil.handleExceptionsOnNodeCall(nodeName, url, e);
            }
        }
    }

    @AutoLogged(OperationType.UNLOGGED)
    @Override
    public ResultPage<IndexFieldImpl> findFields(final FindFieldCriteria criteria) {
        final ResultPage<IndexField> resultPage = indexFieldServiceProvider.get().findFields(criteria);
        return new ResultPage<>(resultPage
                .getValues()
                .stream()
                .map(indexField -> new IndexFieldImpl.Builder(indexField).build())
                .toList(),
                resultPage.getPageResponse());
    }

    @AutoLogged(OperationType.MANUALLY_LOGGED)
    @Override
    public Boolean addField(final AddField addField) {
        final StroomEventLoggingService eventLoggingService = stroomEventLoggingServiceProvider.get();
        return logFieldChange(
                "addField",
                "Adding field " + NullSafe.get(addField.getIndexField(), IndexFieldImpl::getFldName)
                + " to index " + addField.getIndexDocRef(),
                CreateEventAction.builder()
                        .withObjects(eventLoggingService.convert(addField))
                        .build(),
                () -> indexFieldServiceProvider.get().addField(addField));
    }

    @AutoLogged(OperationType.MANUALLY_LOGGED)
    @Override
    public Boolean updateField(final UpdateField updateField) {
        final StroomEventLoggingService eventLoggingService = stroomEventLoggingServiceProvider.get();
        final IndexFieldService indexFieldService = indexFieldServiceProvider.get();
        // The field as it was, so the change to its settings, such as a similarity threshold, is recorded.
        final IndexField before = indexFieldService.getIndexField(
                updateField.getIndexDocRef(), updateField.getFieldName());
        final UpdateField beforeUpdate = new UpdateField(
                updateField.getIndexDocRef(),
                updateField.getFieldName(),
                before == null
                        ? null
                        : new IndexFieldImpl.Builder(before).build());
        return logFieldChange(
                "updateField",
                "Updating field " + updateField.getFieldName() + " in index " + updateField.getIndexDocRef(),
                eventLoggingService.buildUpdateEventAction(beforeUpdate, updateField),
                () -> indexFieldService.updateField(updateField));
    }

    @AutoLogged(OperationType.MANUALLY_LOGGED)
    @Override
    public Boolean deleteField(final DeleteField deleteField) {
        final StroomEventLoggingService eventLoggingService = stroomEventLoggingServiceProvider.get();
        return logFieldChange(
                "deleteField",
                "Deleting field " + deleteField.getFieldName() + " from index " + deleteField.getIndexDocRef(),
                DeleteEventAction.builder()
                        .withObjects(eventLoggingService.convert(deleteField))
                        .build(),
                () -> indexFieldServiceProvider.get().deleteField(deleteField));
    }

    /// Makes a change to an index's fields and logs it, as a failure if the user may not edit the index.
    private <T extends EventAction> Boolean logFieldChange(final String method,
                                                           final String description,
                                                           final T eventAction,
                                                           final Supplier<Boolean> change) {
        return stroomEventLoggingServiceProvider.get().loggedWorkBuilder()
                .withTypeId(StroomEventLoggingUtil.buildTypeId(this, method))
                .withDescription(description)
                .withDefaultEventAction(eventAction)
                .withComplexLoggedResult(action -> {
                    final Boolean changed = change.get();
                    return Boolean.TRUE.equals(changed)
                            ? ComplexLoggedOutcome.success(changed, action)
                            : ComplexLoggedOutcome.failure(changed, action, NO_EDIT_MESSAGE);
                })
                .getResultAndLog();
    }

    /// Deletes every shard of the index, on every node that holds one.
    ///
    /// Requires DELETE on the index document, since it destroys all of the index's data. Logged as
    /// a delete: from the method name alone the auto-logger could only record it as UNKNOWN.
    ///
    /// @return the number of shards marked for deletion, which is zero if the index had none
    @AutoLogged(value = OperationType.DELETE, verb = "Resetting index, deleting all its shards")
    @Override
    public Long reset(final String uuid) {
        RestUtil.requireNonNull(uuid, "uuid not supplied");
        final DocRef docRef = getDocRef(uuid);
        final SecurityContext securityContext = securityContextProvider.get();
        if (!securityContext.hasDocumentPermission(docRef, DocumentPermission.DELETE)) {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to reset this index");
        }

        final FindIndexShardCriteria criteria = FindIndexShardCriteria.builder()
                .indexUuidSet(new Selection<>(false, Collections.singleton(uuid)))
                .build();
        final ResultPage<IndexShard> shards = indexShardServiceProvider.get().find(criteria);
        final Set<String> nodeNames = shards.stream()
                .map(IndexShard::getNodeName)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        long deletedCount = 0;
        for (final String nodeName : nodeNames) {
            final Long nodeCount = deleteIndexShards(nodeName, criteria);
            if (nodeCount != null) {
                deletedCount += nodeCount;
            }
        }
        return deletedCount;
    }
}
