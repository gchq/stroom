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

package stroom.aws.s3.client;

import stroom.aws.common.ResolvedAwsIdentity;
import stroom.aws.common.ResolvedAwsIdentity.PoolKey;
import stroom.aws.s3.shared.S3ClientConfig;
import stroom.util.shared.NullSafe;

import java.util.Objects;

/// What a pooled S3 client is built from: the S3 client settings and, optionally, a resolved AWS
/// identity. Two keys are equal when their settings and the identity's [PoolKey] are, so only
/// callers that would act as the same AWS principal share a client. The identity's access key
/// is compared only as a hash, and never printed.
///
/// A key also records when its identity's stored credential was read, so the pool can refuse a
/// key whose credential changed after that.
public final class S3ClientKey {

    private final S3ClientConfig config;
    private final ResolvedAwsIdentity identity;
    private final PoolKey poolKey;
    // System.nanoTime() just before the identity's credential was read, or when the key was made if
    // it has no identity. Not part of equality.
    private final long createdNanos;

    /// @param config   The S3 client settings.
    /// @param identity The resolved AWS identity, or `null` to use the older `credentials` and
    ///                 `assumeRole` in the settings.
    public S3ClientKey(final S3ClientConfig config, final ResolvedAwsIdentity identity) {
        this.config = Objects.requireNonNull(config);
        this.identity = identity;
        this.poolKey = NullSafe.get(identity, ResolvedAwsIdentity::poolKey);
        this.createdNanos = identity != null
                ? identity.lookedUpNanos()
                : System.nanoTime();
    }

    /// @return The S3 client settings.
    public S3ClientConfig getConfig() {
        return config;
    }

    /// @return The resolved AWS identity, or `null` if the settings' own credentials are used.
    public ResolvedAwsIdentity getIdentity() {
        return identity;
    }

    /// @return The UUID of the stored credential the identity uses, or `null` if it uses none.
    public String getCredentialUuid() {
        return NullSafe.get(poolKey, PoolKey::credentialUuid);
    }

    /// @param nanos A time from `System.nanoTime()`.
    /// @return Whether this key's credential was read at or before that time.
    public boolean madeAtOrBefore(final long nanos) {
        return nanos - createdNanos >= 0;
    }

    /// @param credentialUuid The UUID of a stored credential.
    /// @return Whether a client for this key was built from that credential.
    public boolean usesCredential(final String credentialUuid) {
        return poolKey != null
               && credentialUuid != null
               && credentialUuid.equals(poolKey.credentialUuid());
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final S3ClientKey that = (S3ClientKey) o;
        return Objects.equals(config, that.config) && Objects.equals(poolKey, that.poolKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(config, poolKey);
    }

    // ResolvedAwsIdentity.toString() leaves the access key out.
    @Override
    public String toString() {
        return "S3ClientKey{" +
               "config=" + config +
               ", identity=" + identity +
               '}';
    }
}
