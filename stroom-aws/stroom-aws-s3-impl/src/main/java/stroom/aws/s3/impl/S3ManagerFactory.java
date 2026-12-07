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

package stroom.aws.s3.impl;

import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.s3.client.S3ClientHelper;
import stroom.aws.s3.client.S3ClientKey;
import stroom.aws.s3.client.S3ClientPool;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.cache.api.TemplateCache;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.string.TemplateUtil.ContextVariableResolver;

import jakarta.inject.Inject;

import java.util.function.Supplier;

public class S3ManagerFactory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3ManagerFactory.class);

    private final TemplateCache templateCache;
    private final S3ClientPool s3ClientPool;
    //    private final S3ClientConfigCache s3ClientConfigCache;
    private final ContextVariableResolver contextVariableResolver;

    @Inject
    public S3ManagerFactory(final TemplateCache templateCache,
                            final S3ClientPool s3ClientPool,
//                            final S3ClientConfigCache s3ClientConfigCache,
                            final ContextVariableResolver contextVariableResolver) {
        this.templateCache = templateCache;
        this.s3ClientPool = s3ClientPool;
//        this.s3ClientConfigCache = s3ClientConfigCache;
        this.contextVariableResolver = contextVariableResolver;
    }

    /// Makes an S3 manager that uses the credentials in the S3 client settings.
    ///
    /// @param s3ClientConfig The S3 client settings.
    /// @return The S3 manager.
    public S3Manager createS3Manager(final S3ClientConfig s3ClientConfig) {
        return createS3Manager(s3ClientConfig, null);
    }

    /// Makes an S3 manager whose clients act as a resolved AWS identity.
    ///
    /// @param s3ClientConfig The S3 client settings.
    /// @param identity       The resolved AWS identity, or `null` to use the credentials in the
    ///                       settings.
    /// @return The S3 manager.
    public S3Manager createS3Manager(final S3ClientConfig s3ClientConfig, final ResolvedAwsIdentity identity) {
        return createS3Manager(new S3ClientKey(s3ClientConfig, identity));
    }

    /// Makes an S3 manager whose clients are built from a client key.
    ///
    /// @param key The S3 client settings and, optionally, the resolved AWS identity.
    /// @return The S3 manager.
    public S3Manager createS3Manager(final S3ClientKey key) {
        LOGGER.debug("createS3Manager() - key: {}", key);
        final S3ClientHelper s3ClientHelper = new S3ClientHelper(key, s3ClientPool);
        return new S3Manager(key.getConfig(), s3ClientHelper, templateCache, contextVariableResolver);
    }

    /// Makes an S3 manager whose AWS identity is resolved at its first AWS call, and again if the
    /// identity's stored credential changes while the manager is in use.
    ///
    /// @param s3ClientConfig The S3 client settings.
    /// @param keySource      Makes the client key from the settings, resolving the identity.
    /// @return The S3 manager.
    public S3Manager createS3ManagerWithKeySource(final S3ClientConfig s3ClientConfig,
                                                  final Supplier<S3ClientKey> keySource) {
        LOGGER.debug("createS3Manager() - s3ClientConfig: {}", s3ClientConfig);
        final S3ClientHelper s3ClientHelper = new S3ClientHelper(s3ClientConfig, keySource, s3ClientPool);
        return new S3Manager(s3ClientConfig, s3ClientHelper, templateCache, contextVariableResolver);
    }

//    public S3Manager createS3Manager(final DocRef s3ConfigRef) {
//        LOGGER.debug("createS3Manager() - s3ConfigRef: {}", s3ConfigRef);
//        final S3ClientConfig s3ClientConfig = s3ClientConfigCache.get(s3ConfigRef)
//                .orElseThrow(() -> new IllegalArgumentException(
//                        "No S£ Client Config found with docRef " + s3ConfigRef));
//        return createS3Manager(s3ClientConfig);
//    }
}
