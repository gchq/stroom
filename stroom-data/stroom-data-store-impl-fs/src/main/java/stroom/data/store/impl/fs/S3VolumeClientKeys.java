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

package stroom.data.store.impl.fs;

import stroom.aws.common.AwsConfig;
import stroom.aws.common.AwsIdentityException;
import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.s3.client.S3ClientKey;
import stroom.aws.s3.client.S3ClientPool;
import stroom.aws.s3.impl.S3Manager;
import stroom.aws.s3.impl.S3ManagerFactory;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/// Makes the S3 client key of an S3 volume: checks its settings and AWS identity against the
/// `aws` configuration and resolves the identity for background work, as volumes are used by no
/// real user. Every read and write of a volume asks for a key at its first AWS call, so a change
/// to the configuration, the volume or its credential applies from the next one, and a change to
/// the credential also reaches a stream that is open.
///
/// The last key made for each volume is reused while the volume's settings and identity, the
/// `aws` configuration and the key's stored credential are unchanged, so streams do not each
/// look the credential up.
public class S3VolumeClientKeys {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3VolumeClientKeys.class);

    private final AwsIdentityRules awsIdentityRules;
    private final AwsIdentityResolver awsIdentityResolver;
    private final S3ManagerFactory s3ManagerFactory;
    private final S3ClientPool s3ClientPool;
    private final Provider<AwsConfig> awsConfigProvider;
    // One entry per volume, so it holds no more than there are volumes.
    private final Map<Integer, CachedKey> keysByVolumeId = new ConcurrentHashMap<>();

    /// @param awsIdentityRules    The rules from the `aws` configuration.
    /// @param awsIdentityResolver Resolves the volume's identity.
    /// @param s3ManagerFactory    Makes the volume's S3 managers.
    /// @param s3ClientPool        Says whether a key's stored credential has changed since it was
    ///                            read.
    /// @param awsConfigProvider   The `aws` configuration, to notice it change.
    @Inject
    public S3VolumeClientKeys(final AwsIdentityRules awsIdentityRules,
                              final AwsIdentityResolver awsIdentityResolver,
                              final S3ManagerFactory s3ManagerFactory,
                              final S3ClientPool s3ClientPool,
                              final Provider<AwsConfig> awsConfigProvider) {
        this.awsIdentityRules = awsIdentityRules;
        this.awsIdentityResolver = awsIdentityResolver;
        this.s3ManagerFactory = s3ManagerFactory;
        this.s3ClientPool = s3ClientPool;
        this.awsConfigProvider = awsConfigProvider;
    }

    /// Makes an S3 manager for a volume. The volume is checked and its identity resolved, as by
    /// [#keyFor], at the manager's first AWS call, so deriving an object's location needs neither,
    /// and again if the identity's stored credential changes while the manager is in use.
    ///
    /// @param volume An S3 volume.
    /// @return The S3 manager.
    public S3Manager managerFor(final FsVolume volume) {
        Objects.requireNonNull(volume);
        final S3ClientConfig config = Objects.requireNonNull(volume.getS3ClientConfig(),
                () -> "S3 volume " + volume.getId() + " has no S3 client settings");
        return s3ManagerFactory.createS3ManagerWithKeySource(config, () -> keyFor(volume));
    }

    /// @param volume An S3 volume.
    /// @return The key to build its S3 client from.
    /// @throws AwsIdentityException If the rules refuse the volume's settings or identity, or its
    ///                              stored credential is gone or holds no AWS access key.
    public S3ClientKey keyFor(final FsVolume volume) {
        Objects.requireNonNull(volume);
        final S3ClientConfig config = Objects.requireNonNull(volume.getS3ClientConfig(),
                () -> "S3 volume " + volume.getId() + " has no S3 client settings");
        final AwsIdentity identity = volume.getAwsIdentity();
        // Read before the key is made, so a change while it is made is not missed.
        final AwsConfig awsConfig = awsConfigProvider.get();
        final Integer volumeId = volume.getId();
        final CachedKey cached = NullSafe.get(volumeId, keysByVolumeId::get);
        if (cached != null
            && cached.isFor(config, identity, awsConfig)
            && s3ClientPool.isCurrent(cached.key())) {
            return cached.key();
        }
        final S3ClientKey key = makeKey(volume, config, identity);
        if (volumeId != null) {
            keysByVolumeId.put(volumeId, new CachedKey(config, identity, awsConfig, key));
        }
        return key;
    }

    private S3ClientKey makeKey(final FsVolume volume,
                                final S3ClientConfig config,
                                final AwsIdentity identity) {
        final List<String> problems = awsIdentityRules.findS3Problems(config, identity);
        if (!problems.isEmpty()) {
            throw refused(volume, String.join(" ", problems), null);
        }
        final ResolvedAwsIdentity resolved;
        try {
            resolved = NullSafe.get(identity, id -> awsIdentityResolver.resolveForBackground(id, AwsCaller.S3));
        } catch (final AwsIdentityException | PermissionException e) {
            throw refused(volume, e.getMessage(), e);
        }
        LOGGER.debug(() -> LogUtil.message("keyFor() - volume: {}, identity: {}", volume.getId(), resolved));
        return new S3ClientKey(config, resolved);
    }

    private static AwsIdentityException refused(final FsVolume volume,
                                                final String reason,
                                                final Exception cause) {
        final String problem = "S3 volume " + volume.getId()
                               + " (bucket '" + volume.getS3ClientConfig().getBucketName()
                               + "') cannot be used: " + reason;
        LOGGER.debug(problem);
        return cause == null
                ? new AwsIdentityException(List.of(problem))
                : new AwsIdentityException(List.of(problem), cause);
    }


    // --------------------------------------------------------------------------------


    // A key and what it was made from.
    private record CachedKey(S3ClientConfig config,
                             AwsIdentity identity,
                             AwsConfig awsConfig,
                             S3ClientKey key) {

        boolean isFor(final S3ClientConfig config, final AwsIdentity identity, final AwsConfig awsConfig) {
            return Objects.equals(this.config, config)
                   && Objects.equals(this.identity, identity)
                   && Objects.equals(this.awsConfig, awsConfig);
        }
    }
}
