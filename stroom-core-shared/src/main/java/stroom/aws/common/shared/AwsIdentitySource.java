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

package stroom.aws.common.shared;

import stroom.docref.HasDisplayValue;

/// Where the base AWS identity of an [AwsIdentity] comes from.
///
/// Profiles, the default identity and anonymous access need no secret from the Credentials store.
/// Profiles and the default identity belong to the Stroom server, so administrators decide whether
/// they may be used.
public enum AwsIdentitySource implements HasDisplayValue {

    /// An AWS access key held in the Credentials store.
    CREDENTIAL("Stored credential"),
    /// A named profile from the AWS config and credentials files of the Stroom node.
    PROFILE("AWS profile"),
    /// Stroom's own AWS identity from the AWS SDK's default credentials chain.
    DEFAULT("Stroom's default AWS identity"),
    /// No credentials at all, for public S3 buckets.
    ANONYMOUS("No credentials (public bucket)");

    private final String displayValue;

    AwsIdentitySource(final String displayValue) {
        this.displayValue = displayValue;
    }

    @Override
    public String getDisplayValue() {
        return displayValue;
    }
}
