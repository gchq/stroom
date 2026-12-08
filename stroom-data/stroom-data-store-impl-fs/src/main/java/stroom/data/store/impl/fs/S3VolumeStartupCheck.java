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

import stroom.aws.common.AwsIdentityRules;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolume.VolumeUseStatus;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.List;
import java.util.Optional;

/// Logs, at startup, each S3 volume that the AWS identity rules refuse, so an administrator learns
/// of it before the volume's reads and writes fail. For example, a volume that sends requests
/// signed with Stroom's own AWS identity to an `endpointOverride` is refused. The `aws` allow lists
/// do not apply to volumes. Nothing is changed or stopped. Closed volumes are not used, so they are
/// not checked.
public class S3VolumeStartupCheck implements Runnable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(S3VolumeStartupCheck.class);

    private final FsVolumeDao fsVolumeDao;
    private final AwsIdentityRules awsIdentityRules;
    private final SecurityContext securityContext;

    /// @param fsVolumeDao      Lists the volumes, without the service creating default volumes.
    /// @param awsIdentityRules The AWS identity rules.
    /// @param securityContext  Runs the check as the processing user.
    @Inject
    public S3VolumeStartupCheck(final FsVolumeDao fsVolumeDao,
                                final AwsIdentityRules awsIdentityRules,
                                final SecurityContext securityContext) {
        this.fsVolumeDao = fsVolumeDao;
        this.awsIdentityRules = awsIdentityRules;
        this.securityContext = securityContext;
    }

    /// Checks every S3 volume that is not closed, logging an ERROR for each one refused.
    @Override
    public void run() {
        try {
            final List<String> refusals = securityContext.asProcessingUserResult(this::findRefusals);
            refusals.forEach(LOGGER::error);
            LOGGER.debug(() -> LogUtil.message("run() - {} S3 volumes refused", refusals.size()));
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message(
                    "Unable to check the S3 volumes against the aws configuration: {}",
                    LogUtil.exceptionMessage(e)), e);
        }
    }

    /// @return One message for each S3 volume, not closed, that the rules refuse, naming the volume
    ///         and why.
    List<String> findRefusals() {
        return fsVolumeDao.getAll()
                .stream()
                .filter(volume -> volume.getVolumeType().isS3VolumeType())
                .filter(volume -> volume.getStatus() != VolumeUseStatus.CLOSED)
                .map(this::findRefusal)
                .flatMap(Optional::stream)
                .toList();
    }

    private Optional<String> findRefusal(final FsVolume volume) {
        final S3ClientConfig config = volume.getS3ClientConfig();
        final List<String> problems = config == null
                ? List.of("Its S3 client settings are missing or cannot be read.")
                : awsIdentityRules.findS3Problems(config, volume.getAwsIdentity(), AwsCaller.S3_VOLUME);
        return problems.isEmpty()
                ? Optional.empty()
                : Optional.of(LogUtil.message(
                        "S3 volume {} (bucket '{}') cannot be used until this is fixed: {}",
                        volume.getId(),
                        NullSafe.get(config, S3ClientConfig::getBucketName),
                        String.join(" ", problems)));
    }
}
