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

package stroom.aws.common;

import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.credentials.shared.AwsKeySecret;

import java.util.Objects;

/// An AWS identity that has passed the rules and is ready to build a credentials provider from.
///
/// @param identity        The identity, with only the fields its source uses.
/// @param awsKey          The access key of a stored credential, or `null` for other sources.
/// @param credentialUuid  The UUID of the stored credential, or `null` for other sources.
/// @param roleSessionName The session name to give STS when assuming the identity's role.
/// @param nodeName        The node it was resolved on, whose AWS files hold any profile.
/// @param lookedUpNanos   `System.nanoTime()` just before the stored credential was read, so a
///                        change to the credential from then on makes this identity out of date.
///                        Not part of equality.
public record ResolvedAwsIdentity(AwsIdentity identity,
                                  AwsKeySecret awsKey,
                                  String credentialUuid,
                                  String roleSessionName,
                                  String nodeName,
                                  long lookedUpNanos) {

    /// @param identity        The identity, with only the fields its source uses.
    /// @param awsKey          The access key of a stored credential, or `null` for other sources.
    /// @param credentialUuid  The UUID of the stored credential, or `null` for other sources.
    /// @param roleSessionName The session name to give STS when assuming the identity's role.
    /// @param nodeName        The node it was resolved on, whose AWS files hold any profile.
    /// @param lookedUpNanos   `System.nanoTime()` just before the stored credential was read.
    public ResolvedAwsIdentity {
        Objects.requireNonNull(identity);
        Objects.requireNonNull(identity.getSource());
        if (identity.getSource() == AwsIdentitySource.CREDENTIAL) {
            Objects.requireNonNull(awsKey, "A stored credential needs its access key");
        }
    }

    /// For an identity whose credential, if any, was read just now.
    ///
    /// @param identity        The identity, with only the fields its source uses.
    /// @param awsKey          The access key of a stored credential, or `null` for other sources.
    /// @param credentialUuid  The UUID of the stored credential, or `null` for other sources.
    /// @param roleSessionName The session name to give STS when assuming the identity's role.
    /// @param nodeName        The node it was resolved on, whose AWS files hold any profile.
    public ResolvedAwsIdentity(final AwsIdentity identity,
                               final AwsKeySecret awsKey,
                               final String credentialUuid,
                               final String roleSessionName,
                               final String nodeName) {
        this(identity, awsKey, credentialUuid, roleSessionName, nodeName, System.nanoTime());
    }

    /// Gives the parts of the identity that decide which AWS principal and role session a client
    /// acts as, so clients are only shared between callers that would act as the same one. The
    /// access key is held only as a hash, so a client built before a credential's key was
    /// replaced is not reused for the new key.
    ///
    /// @return The pool key.
    public PoolKey poolKey() {
        return new PoolKey(
                identity.getSource(),
                credentialUuid,
                identity.getProfileName(),
                identity.getRoleArn(),
                identity.getExternalId(),
                roleSessionName,
                awsKey == null
                        ? null
                        : AwsHashes.sha256Hex(
                                awsKey.getAccessKeyId(),
                                awsKey.getSecretAccessKey(),
                                awsKey.getSessionToken()));
    }

    // When the credential was read is not part of what the identity is.
    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ResolvedAwsIdentity that = (ResolvedAwsIdentity) o;
        return Objects.equals(identity, that.identity)
               && Objects.equals(awsKey, that.awsKey)
               && Objects.equals(credentialUuid, that.credentialUuid)
               && Objects.equals(roleSessionName, that.roleSessionName)
               && Objects.equals(nodeName, that.nodeName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(identity, awsKey, credentialUuid, roleSessionName, nodeName);
    }

    // The access key and session token are left out.
    @Override
    public String toString() {
        return "ResolvedAwsIdentity{" +
               "identity=" + identity +
               ", credentialUuid='" + credentialUuid + '\'' +
               ", roleSessionName='" + roleSessionName + '\'' +
               ", nodeName='" + nodeName + '\'' +
               '}';
    }


    // --------------------------------------------------------------------------------


    /// The parts of a resolved identity that decide which AWS principal and role session a client
    /// acts as.
    ///
    /// @param source          Where the base identity comes from.
    /// @param credentialUuid  The UUID of the stored credential, or `null`.
    /// @param profileName     The profile name, or `null`.
    /// @param roleArn         The role ARN, or `null`.
    /// @param externalId      The external ID, or `null`.
    /// @param roleSessionName The role session name.
    /// @param keyHash         A SHA-256 hash of the stored access key, or `null`.
    public record PoolKey(AwsIdentitySource source,
                          String credentialUuid,
                          String profileName,
                          String roleArn,
                          String externalId,
                          String roleSessionName,
                          String keyHash) {

    }
}
