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

import stroom.aws.common.AwsIdentityException;
import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.s3.client.S3ClientKey;
import stroom.aws.s3.impl.S3Manager;
import stroom.aws.s3.impl.S3ManagerFactory;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;

import jakarta.inject.Inject;

import java.util.List;
import java.util.Objects;

/// Makes the S3 client key of an S3 volume: checks its settings and AWS identity against the
/// rules for volumes, which the `aws` allow lists do not limit, and resolves the identity for
/// background work, as volumes are used by no real user. Each stream read, written or deleted
/// makes its key once, at its first AWS call, and keeps it to the end, so a change to the
/// configuration, the volume or its credential applies from the next stream.
public class S3VolumeClientKeys {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3VolumeClientKeys.class);

    private final AwsIdentityRules awsIdentityRules;
    private final AwsIdentityResolver awsIdentityResolver;
    private final S3ManagerFactory s3ManagerFactory;

    /// @param awsIdentityRules    The AWS identity rules.
    /// @param awsIdentityResolver Resolves the volume's identity.
    /// @param s3ManagerFactory    Makes the volume's S3 managers.
    @Inject
    public S3VolumeClientKeys(final AwsIdentityRules awsIdentityRules,
                              final AwsIdentityResolver awsIdentityResolver,
                              final S3ManagerFactory s3ManagerFactory) {
        this.awsIdentityRules = awsIdentityRules;
        this.awsIdentityResolver = awsIdentityResolver;
        this.s3ManagerFactory = s3ManagerFactory;
    }

    /// Makes an S3 manager for a volume. The volume is checked and its identity resolved, as by
    /// [#keyFor], once, at the manager's first AWS call, so deriving an object's location needs
    /// neither.
    ///
    /// @param volume An S3 volume.
    /// @return The S3 manager.
    public S3Manager managerFor(final FsVolume volume) {
        Objects.requireNonNull(volume);
        final S3ClientConfig config = Objects.requireNonNull(volume.getS3ClientConfig(),
                () -> "S3 volume " + volume.getId() + " has no S3 client settings");
        return s3ManagerFactory.createS3ManagerWithKeySource(config, () -> keyFor(volume));
    }

    /// Makes an S3 manager for a volume. The volume is checked and its identity resolved, as by
    /// [#keyFor], once, at the manager's first AWS call, so deriving an object's location needs
    /// neither.
    ///
    /// @param dataVolume An S3 volume.
    /// @return The S3 manager.
    public S3Manager managerFor(final DataVolume dataVolume) {
        Objects.requireNonNull(dataVolume);
        return managerFor(dataVolume.volume());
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
        final List<String> problems = awsIdentityRules.findS3Problems(config, identity, AwsCaller.S3_VOLUME);
        if (!problems.isEmpty()) {
            throw refused(volume, String.join(" ", problems), null);
        }
        final ResolvedAwsIdentity resolved;
        try {
            resolved = NullSafe.get(identity, id -> awsIdentityResolver.resolveForBackground(id, AwsCaller.S3_VOLUME));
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
}
