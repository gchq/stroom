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

import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.s3.shared.S3ClientConfig;

import java.util.Objects;

/// What an S3 Config document gives for building S3 clients.
///
/// @param config   The S3 client settings from the document's JSON.
/// @param identity The document's AWS identity, or `null` if the older `credentials` and
///                 `assumeRole` in the settings are used.
public record S3ClientSettings(S3ClientConfig config, AwsIdentity identity) {

    /// @param config   The S3 client settings from the document's JSON.
    /// @param identity The document's AWS identity, or `null` if the older `credentials` and
    ///                 `assumeRole` in the settings are used.
    public S3ClientSettings {
        Objects.requireNonNull(config);
    }
}
