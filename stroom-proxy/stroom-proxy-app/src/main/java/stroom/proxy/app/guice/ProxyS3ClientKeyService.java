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

package stroom.proxy.app.guice;

import stroom.aws.s3.client.S3ClientKey;
import stroom.aws.s3.client.S3ClientKeyService;

import java.util.Optional;

/// Stroom-Proxy does not yet read the objects S3 events name, as it has no S3 client settings
/// that cover the buckets they are in.
public class ProxyS3ClientKeyService implements S3ClientKeyService {

    /// Would find the S3 client key for a bucket, but Stroom-Proxy has none yet.
    ///
    /// @param regionName The AWS region of the bucket.
    /// @param bucketName The name of the bucket.
    /// @return Never returns.
    /// @throws UnsupportedOperationException Always.
    @Override
    public Optional<S3ClientKey> getS3ClientKey(final String regionName, final String bucketName) {
        // We need to add s3ClientConfig into either ReceiveDataConfig or somewhere else so
        // proxy can connect to it, e.g. matching the region and bucket of the clientConfig of
        // one of proxyConfig.getForwardS3Destinations().
        throw new UnsupportedOperationException("Not supported in proxy yet.");
    }
}
