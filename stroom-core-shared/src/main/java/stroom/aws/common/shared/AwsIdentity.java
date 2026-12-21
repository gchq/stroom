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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// The AWS identity a Stroom feature uses to call AWS: where its base identity comes from, and an
/// optional IAM role for that identity to assume.
///
/// Only the fields of the chosen [AwsIdentitySource] are meant to be set: the credential name for
/// [AwsIdentitySource#CREDENTIAL] and the profile name for [AwsIdentitySource#PROFILE]. The role
/// ARN may go with any source but [AwsIdentitySource#ANONYMOUS], and the external ID only with a
/// role ARN. Nothing here is secret: a credential is named, never held.
@JsonPropertyOrder({
        "source",
        "credentialName",
        "profileName",
        "roleArn",
        "externalId"
})
@JsonInclude(Include.NON_NULL)
public final class AwsIdentity {

    @JsonProperty
    private final AwsIdentitySource source;
    @JsonProperty
    private final String credentialName;
    @JsonProperty
    private final String profileName;
    @JsonProperty
    private final String roleArn;
    @JsonProperty
    private final String externalId;

    /// @param source         Where the base identity comes from.
    /// @param credentialName The name of an AWS access key credential, for a stored credential.
    /// @param profileName    The name of an AWS profile, for a profile.
    /// @param roleArn        The ARN of an IAM role to assume, or `null` to use the base identity.
    /// @param externalId     The external ID the role's trust policy requires, or `null`.
    @JsonCreator
    public AwsIdentity(@JsonProperty("source") final AwsIdentitySource source,
                       @JsonProperty("credentialName") final String credentialName,
                       @JsonProperty("profileName") final String profileName,
                       @JsonProperty("roleArn") final String roleArn,
                       @JsonProperty("externalId") final String externalId) {
        this.source = source;
        this.credentialName = credentialName;
        this.profileName = profileName;
        this.roleArn = roleArn;
        this.externalId = externalId;
    }

    /// @return Where the base identity comes from, or `null` if not chosen.
    public AwsIdentitySource getSource() {
        return source;
    }

    /// @return The name of the AWS access key credential, or `null`.
    public String getCredentialName() {
        return credentialName;
    }

    /// @return The name of the AWS profile, or `null`.
    public String getProfileName() {
        return profileName;
    }

    /// @return The ARN of the IAM role to assume, or `null` to use the base identity itself.
    public String getRoleArn() {
        return roleArn;
    }

    /// @return The external ID the role's trust policy requires, or `null`.
    public String getExternalId() {
        return externalId;
    }

    /// @return A builder holding a copy of this identity.
    public Builder copy() {
        return new Builder(this);
    }

    /// @return A builder for a new identity.
    public static Builder builder() {
        return new Builder();
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final AwsIdentity that = (AwsIdentity) o;
        return source == that.source
               && Objects.equals(credentialName, that.credentialName)
               && Objects.equals(profileName, that.profileName)
               && Objects.equals(roleArn, that.roleArn)
               && Objects.equals(externalId, that.externalId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(source, credentialName, profileName, roleArn, externalId);
    }

    @Override
    public String toString() {
        return "AwsIdentity{" +
               "source=" + source +
               ", credentialName='" + credentialName + '\'' +
               ", profileName='" + profileName + '\'' +
               ", roleArn='" + roleArn + '\'' +
               ", externalId='" + externalId + '\'' +
               '}';
    }


    // --------------------------------------------------------------------------------


    /// Builds an [AwsIdentity].
    public static final class Builder {

        private AwsIdentitySource source;
        private String credentialName;
        private String profileName;
        private String roleArn;
        private String externalId;

        private Builder() {
        }

        private Builder(final AwsIdentity identity) {
            this.source = identity.source;
            this.credentialName = identity.credentialName;
            this.profileName = identity.profileName;
            this.roleArn = identity.roleArn;
            this.externalId = identity.externalId;
        }

        /// @param source Where the base identity comes from.
        /// @return This builder.
        public Builder source(final AwsIdentitySource source) {
            this.source = source;
            return this;
        }

        /// @param credentialName The name of an AWS access key credential.
        /// @return This builder.
        public Builder credentialName(final String credentialName) {
            this.credentialName = credentialName;
            return this;
        }

        /// @param profileName The name of an AWS profile.
        /// @return This builder.
        public Builder profileName(final String profileName) {
            this.profileName = profileName;
            return this;
        }

        /// @param roleArn The ARN of an IAM role to assume.
        /// @return This builder.
        public Builder roleArn(final String roleArn) {
            this.roleArn = roleArn;
            return this;
        }

        /// @param externalId The external ID the role's trust policy requires.
        /// @return This builder.
        public Builder externalId(final String externalId) {
            this.externalId = externalId;
            return this;
        }

        /// @return The identity.
        public AwsIdentity build() {
            return new AwsIdentity(source, credentialName, profileName, roleArn, externalId);
        }
    }
}
