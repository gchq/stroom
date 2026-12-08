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
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.AbstractDocumentStore;
import stroom.docstore.api.StoreFactory;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.Objects;

@Singleton
class S3ConfigStoreImpl
        extends AbstractDocumentStore<S3ConfigDoc>
        implements S3ConfigStore {

    private final Provider<S3Config> s3ConfigProvider;
    private final Provider<AwsIdentityResolver> awsIdentityResolverProvider;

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
}
