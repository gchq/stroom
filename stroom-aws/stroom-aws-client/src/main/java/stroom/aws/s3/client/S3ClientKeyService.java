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

import stroom.aws.s3.shared.S3Location;

import java.util.Optional;

/// Finds how to reach the objects in an S3 bucket: the S3 client settings that cover it, and the
/// AWS identity they act as, checked against the `aws` configuration. Used to read an object an
/// S3 event names.
public interface S3ClientKeyService {

    /// @param regionName The bucket's region.
    /// @param bucketName The bucket.
    /// @return The key to build an S3 client from, or empty if no settings cover the bucket.
    /// @throws stroom.aws.common.AwsIdentityException If the rules refuse the settings' identity.
    Optional<S3ClientKey> getS3ClientKey(String regionName, String bucketName);

    /// @param s3Location An object's location.
    /// @return The key to build an S3 client from, or empty if no settings cover its bucket.
    /// @throws stroom.aws.common.AwsIdentityException If the rules refuse the settings' identity.
    default Optional<S3ClientKey> getS3ClientKey(final S3Location s3Location) {
        return getS3ClientKey(s3Location.getRegionName(), s3Location.getBucketName());
    }
}
