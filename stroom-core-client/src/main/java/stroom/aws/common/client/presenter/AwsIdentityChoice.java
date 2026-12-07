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

package stroom.aws.common.client.presenter;

import stroom.aws.common.shared.AwsIdentitySource;
import stroom.docref.HasDisplayValue;

/// A choice in the AWS identity part's source list: one of the identity sources, or, on screens
/// that also edit S3 client settings, no identity, so the older credentials in those settings are
/// used.
public enum AwsIdentityChoice implements HasDisplayValue {

    /// No identity: the `credentials` and `assumeRole` in the S3 client settings are used, or
    /// Stroom's own AWS identity if they hold none.
    S3_SETTINGS(null, "Credentials in the S3 client settings below"),
    /// An AWS access key held in the Credentials store.
    CREDENTIAL(AwsIdentitySource.CREDENTIAL, null),
    /// A named profile from the AWS files of the Stroom node.
    PROFILE(AwsIdentitySource.PROFILE, null),
    /// Stroom's own AWS identity.
    DEFAULT(AwsIdentitySource.DEFAULT, null),
    /// No credentials at all, for public S3 buckets.
    ANONYMOUS(AwsIdentitySource.ANONYMOUS, null);

    private final AwsIdentitySource source;
    private final String displayValue;

    AwsIdentityChoice(final AwsIdentitySource source, final String displayValue) {
        this.source = source;
        this.displayValue = source != null
                ? source.getDisplayValue()
                : displayValue;
    }

    /// @return The identity source, or `null` for [#S3_SETTINGS].
    public AwsIdentitySource getSource() {
        return source;
    }

    @Override
    public String getDisplayValue() {
        return displayValue;
    }

    /// @param source An identity source.
    /// @return The choice for it.
    public static AwsIdentityChoice of(final AwsIdentitySource source) {
        return switch (source) {
            case CREDENTIAL -> CREDENTIAL;
            case PROFILE -> PROFILE;
            case DEFAULT -> DEFAULT;
            case ANONYMOUS -> ANONYMOUS;
        };
    }
}
