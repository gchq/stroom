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

package stroom.aws.s3.impl;

import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.AbstractDocumentStore;
import stroom.docstore.api.StoreFactory;
import stroom.importexport.api.ImportExportDocument;
import stroom.importexport.shared.ImportSettings;
import stroom.importexport.shared.ImportState;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.util.Objects;

@Singleton
class S3ConfigStoreImpl
        extends AbstractDocumentStore<S3ConfigDoc>
        implements S3ConfigStore {

    private final Provider<S3Config> s3ConfigProvider;
    private final Provider<AwsIdentityResolver> awsIdentityResolverProvider;
    private final S3ConfigSerialiser serialiser;

    @Inject
    S3ConfigStoreImpl(final StoreFactory storeFactory,
                      final SecurityContext securityContext,
                      final Provider<S3Config> s3ConfigProvider,
                      final S3ConfigSerialiser serialiser,
                      final Provider<AwsIdentityResolver> awsIdentityResolverProvider) {
        super(storeFactory,
                securityContext,
                serialiser,
                S3ConfigDoc.TYPE,
                S3ConfigDoc::builder,
                S3ConfigDoc::copy);
        this.s3ConfigProvider = s3ConfigProvider;
        this.awsIdentityResolverProvider = awsIdentityResolverProvider;
        this.serialiser = serialiser;
    }

    @Override
    public DocRef createDocument(final String name) {
        // create the document with some configurable skeleton content
        return getStore().createDocument(
                name,
                (uuid, docName, version, createTime, updateTime, createUser, updateUser) -> {

                    final String skeletonConfigText = s3ConfigProvider.get().getSkeletonConfigContent();

                    return new S3ConfigDoc(
                            uuid,
                            docName,
                            version,
                            createTime,
                            updateTime,
                            createUser,
                            updateUser,
                            "",
                            null,
                            skeletonConfigText);
                });
    }

    /// Saves the document, refusing settings that are not valid JSON, and an AWS identity beside
    /// the older inline `credentials` or `assumeRole`, which would then be ignored. A user who
    /// changes the identity or settings of a document naming a stored credential must be able to
    /// use it, as pipelines run by others send it where the settings say. Other rule problems do
    /// not stop a save, as the rules are checked again on every use.
    ///
    /// @param document The document.
    /// @return The saved document.
    @Override
    public S3ConfigDoc writeDocument(final S3ConfigDoc document) {
        // Test serialisation.
        final S3ClientConfig config = JsonUtil.readValue(document.getData(), S3ClientConfig.class);
        if (document.getIdentity() != null
            && config != null
            && (config.getCredentials() != null || config.getAssumeRole() != null)) {
            throw new IllegalArgumentException(AwsIdentityRules.BOTH_FORMS);
        }
        final S3ConfigDoc stored = readDocument(document.asDocRef());
        awsIdentityResolverProvider.get().checkCurrentUserCanUseIfChanged(
                document.getIdentity(),
                NullSafe.get(stored, S3ConfigDoc::getIdentity),
                stored == null || !Objects.equals(document.getData(), stored.getData()));

        return super.writeDocument(document);
    }

    /// Imports the document. If its identity names a stored credential the importing user cannot
    /// use, or that does not exist, and the identity or settings differ from those stored, the
    /// credential is left out with a warning, as a save would be refused. See
    /// [AwsIdentityResolver#identityToImport].
    ///
    /// @param docRef               The document.
    /// @param importExportDocument The document as exported.
    /// @param importState          Collects the import's messages.
    /// @param importSettings       How to import.
    /// @return The document.
    @Override
    public DocRef importDocument(final DocRef docRef,
                                 final ImportExportDocument importExportDocument,
                                 final ImportState importState,
                                 final ImportSettings importSettings) {
        ImportExportDocument toImport = importExportDocument;
        if (importExportDocument != null) {
            try {
                final S3ConfigDoc doc = serialiser.read(importExportDocument);
                final AwsIdentity incoming = doc.getIdentity();
                if (incoming != null) {
                    final S3ConfigDoc stored = getStore().exists(docRef)
                            ? getStore().readDocument(docRef)
                            : null;
                    final AwsIdentity imported = awsIdentityResolverProvider.get().identityToImport(
                            incoming,
                            NullSafe.get(stored, S3ConfigDoc::getIdentity),
                            stored == null || !Objects.equals(doc.getData(), stored.getData()));
                    if (!Objects.equals(imported, incoming)) {
                        AwsIdentityResolver.warnCredentialLeftOut(
                                importState, incoming.getCredentialName(), docRef.getName());
                        toImport = serialiser.write(doc.copy().identity(imported).build());
                    }
                }
            } catch (final IOException | RuntimeException e) {
                // As the store does for any document it cannot import, so the rest still are.
                importState.addMessage(Severity.ERROR, LogUtil.exceptionMessage(e));
                return docRef;
            }
        }
        return super.importDocument(docRef, toImport, importState, importSettings);
    }
}
