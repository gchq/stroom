/*
 * Copyright 2017 Crown Copyright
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

package stroom.receive.rules.impl;

import stroom.cluster.lock.api.ClusterLockService;
import stroom.docref.DocRef;
import stroom.docstore.api.AbstractDocumentStore;
import stroom.docstore.api.DependencyRemapFunction;
import stroom.docstore.api.DependencyRemapper;
import stroom.docstore.api.Serialiser2;
import stroom.docstore.api.Serialiser2Factory;
import stroom.docstore.api.StoreFactory;
import stroom.importexport.api.ImportExportDocument;
import stroom.importexport.shared.ImportSettings;
import stroom.importexport.shared.ImportState;
import stroom.query.api.datasource.ConditionSet;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.datasource.QueryField.Builder;
import stroom.receive.rules.shared.ReceiveDataRule;
import stroom.receive.rules.shared.ReceiveDataRules;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.util.concurrent.LazyValue;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;

/**
 * A bit of a special store that only ever holds one doc with a hard coded name.
 */
@Singleton
public class ReceiveDataRuleSetStoreImpl
        extends AbstractDocumentStore<ReceiveDataRules>
        implements ReceiveDataRuleSetStore {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ReceiveDataRuleSetStoreImpl.class);
    private static final String LOCK_NAME = "ReceiveDataRuleSetStore";

    private static final String DOC_NAME = "Receive Data Rules";

    private final Serialiser2<ReceiveDataRules> serialiser;
    private final SecurityContext securityContext;
    private final Provider<StroomReceiptPolicyConfig> stroomReceiptPolicyConfigProvider;
    private final ClusterLockService clusterLockService;
    private final LazyValue<DocRef> lazyRulesDocRef = LazyValue.initialisedBy(this::doGetOrCreate);

    @Inject
    public ReceiveDataRuleSetStoreImpl(final StoreFactory storeFactory,
                                       final SecurityContext securityContext,
                                       final Serialiser2Factory serialiser2Factory,
                                       final Provider<StroomReceiptPolicyConfig> stroomReceiptPolicyConfigProvider,
                                       final ClusterLockService clusterLockService) {
        super(storeFactory,
                securityContext,
                serialiser2Factory.createSerialiser(ReceiveDataRules.class),
                ReceiveDataRules.TYPE,
                ReceiveDataRules::builder,
                ReceiveDataRules::copy);
        this.serialiser = serialiser2Factory.createSerialiser(ReceiveDataRules.class);
        this.securityContext = securityContext;
        this.stroomReceiptPolicyConfigProvider = stroomReceiptPolicyConfigProvider;
        this.clusterLockService = clusterLockService;
    }

    @Override
    public ReceiveDataRules getOrCreate() {
        final DocRef docRef = lazyRulesDocRef.getValueWithLocks();
        Objects.requireNonNull(docRef);
        return readDocument(docRef);
    }

    private DocRef doGetOrCreate() {
        // Should return 0-1 docs of our store's type, unless we have a problem
        final List<DocRef> docRefs = getStore().list();
        final DocRef docRef;
        if (NullSafe.isEmptyCollection(docRefs)) {
            docRef = clusterLockService.lockResult(LOCK_NAME, this::doGetOrCreateUnderLock);
        } else {
            docRef = getFirst(docRefs);
        }
        return docRef;
    }

    private DocRef doGetOrCreateUnderLock() {
        // Re-check under lock
        // Should return 0-1 docs of our store's type, unless we have a problem
        final List<DocRef> docRefs = getStore().list();
        final DocRef docRef;
        if (NullSafe.isEmptyCollection(docRefs)) {
            // Not there so create it
            docRef = createDocument(DOC_NAME);
            final ReceiveDataRules receiveDataRules = getStore().readDocument(docRef);
            final StroomReceiptPolicyConfig receiptPolicyConfig = stroomReceiptPolicyConfigProvider.get();
            final List<QueryField> fields = NullSafe.map(receiptPolicyConfig.getReceiptRulesInitialFields())
                    .entrySet()
                    .stream()
                    .sorted(Entry.comparingByKey(String.CASE_INSENSITIVE_ORDER))
                    .map(entry -> {
                        final String fieldName = entry.getKey();
                        final String typeName = entry.getValue();
                        final FieldType fieldType = FieldType.fromTypeName(typeName);
                        if (fieldType == null) {
                            LOGGER.error("Unknown field type in config '{}', ignoring.", typeName);
                            return null;
                        } else {
                            final Builder builder = QueryField.builder()
                                    .fldName(fieldName)
                                    .fldType(fieldType)
                                    .conditionSet(ConditionSet.RECEIPT_POLICY_CONDITIONS);
                            return builder.build();
                        }
                    })
                    .filter(Objects::nonNull)
                    .toList();

            getStore().writeDocument(receiveDataRules.copy().fields(fields).build());
            LOGGER.info("Created document {}", docRef);
        } else {
            docRef = getFirst(docRefs);
        }
        return docRef;
    }

    private DocRef getFirst(final List<DocRef> docRefs) {
        final DocRef docRef;
        if (docRefs.size() > 1) {
            throw new RuntimeException("Found multiple documents, expecting one. " + docRefs);
        } else {
            docRef = Objects.requireNonNull(docRefs.getFirst());
            if (!Objects.equals(DOC_NAME, docRef.getName())) {
                throw new RuntimeException("Unexpected document " + docRef);
            }
        }
        return docRef;
    }

    @Override
    public DocRef copyDocument(final DocRef docRef,
                               final String name,
                               final boolean makeNameUnique,
                               final Set<String> existingNames) {
        throw new UnsupportedOperationException("Copy not supported by Data Receipt Rules");
    }

    @Override
    public DocRef moveDocument(final DocRef docRef) {
        throw new UnsupportedOperationException("Move not supported by Data Receipt Rules");
    }

    @Override
    public DocRef renameDocument(final DocRef docRef, final String name) {
        throw new UnsupportedOperationException("Rename not supported by Data Receipt Rules");
    }

    @Override
    public void deleteDocument(final DocRef docRef) {
        throw new UnsupportedOperationException("Delete not supported by Data Receipt Rules");
    }

    @Override
    protected DependencyRemapFunction<ReceiveDataRules> getDependencyRemapFunction() {
        return (doc, dependencyRemapper) -> {
            final List<ReceiveDataRule> rules = doc.getRules();
            if (NullSafe.hasItems(rules)) {
                final List<ReceiveDataRule> remappedRules = rules
                        .stream()
                        .map(rule -> remapRule(rule, dependencyRemapper))
                        .toList();
                return doc.copy().rules(remappedRules).build();
            }
            return doc;
        };
    }

    private ReceiveDataRule remapRule(final ReceiveDataRule rule,
                                      final DependencyRemapper dependencyRemapper) {
        if (rule.getExpression() == null) {
            return rule;
        }
        return rule.copy()
                .withExpression(dependencyRemapper.remapExpression(rule.getExpression()))
                .build();
    }

    /// Imports the rules, refusing those that proxies can't read, as saving them refuses them.
    @Override
    public DocRef importDocument(final DocRef docRef,
                                 final ImportExportDocument importExportDocument,
                                 final ImportState importState,
                                 final ImportSettings importSettings) {
        try {
            ReceiveDataRuleSetServiceImpl.refuseNewForms(serialiser.read(importExportDocument));
        } catch (final IOException e) {
            throw new UncheckedIOException(LogUtil.message("Error de-serialising receipt rules {}: {}",
                    docRef, e.getMessage()), e);
        }
        return super.importDocument(docRef, importExportDocument, importState, importSettings);
    }

    @Override
    public ReceiveDataRules readDocument(final DocRef docRef) {
        return securityContext.secureResult(() ->
                getStore().readDocument(docRef));
    }

    @Override
    public ReceiveDataRules writeDocument(final ReceiveDataRules document) {
        // Authorised by the APPLICATION permission, not by a document permission.
        return securityContext.secureResult(AppPermission.MANAGE_DATA_RECEIPT_RULES_PERMISSION,
                () -> getStore().writeDocument(document));
    }

    /**
     * The data receipt rules are not an explorer document and no user will ever hold a document
     * permission on them, so a document check has nothing to consult. Authority comes from
     * {@link AppPermission#MANAGE_DATA_RECEIPT_RULES_PERMISSION}, checked at the entry points above.
     * <p>
     * This is the store's way of saying "my documents carry no permissions", which keeps the write
     * running as the real user, so the audit trail names whoever changed the rules.
     */
    @Override
    protected boolean isDocumentPermissionCheckRequired() {
        return false;
    }
}
