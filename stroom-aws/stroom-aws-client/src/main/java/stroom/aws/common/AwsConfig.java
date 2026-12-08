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

import stroom.util.shared.AbstractConfig;
import stroom.util.shared.IsStroomConfig;
import stroom.util.shared.NullSafe;
import stroom.util.shared.validation.ValidRegex;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.Objects;

/// Server configuration for the AWS identities that Stroom features may use.
///
/// Profiles and the default identity belong to the Stroom server, and a role can reach whatever
/// the role can, so an administrator decides which of them Athena Data Connections and S3 Config
/// documents may use. Everything is off by default. S3 volumes are not limited by these, as only a
/// user who may manage volumes can change one.
@JsonPropertyOrder(alphabetic = true)
public class AwsConfig extends AbstractConfig implements IsStroomConfig {

    private final boolean allowDefaultCredentials;
    private final List<String> allowedProfiles;
    private final List<String> allowedRoleArns;

    /// Creates the configuration with its default values.
    public AwsConfig() {
        this(null, null, null);
    }

    /// Creates the configuration from JSON or YAML. Any value not supplied takes its default.
    ///
    /// @param allowDefaultCredentials True to let features use Stroom's own AWS identity.
    /// @param allowedProfiles         The names of the AWS profiles features may use.
    /// @param allowedRoleArns         Regular expressions a role ARN must match one of.
    @SuppressWarnings("unused")
    @JsonCreator
    public AwsConfig(@JsonProperty("allowDefaultCredentials") final Boolean allowDefaultCredentials,
                     @JsonProperty("allowedProfiles") final List<String> allowedProfiles,
                     @JsonProperty("allowedRoleArns") final List<String> allowedRoleArns) {
        this.allowDefaultCredentials = Objects.requireNonNullElse(allowDefaultCredentials, false);
        this.allowedProfiles = trimmed(allowedProfiles);
        this.allowedRoleArns = trimmed(allowedRoleArns);
    }

    /// @return True if features may use Stroom's own AWS identity.
    @JsonPropertyDescription("Whether Athena Data Connections and S3 Config documents may use " +
            "Stroom's own AWS identity from the AWS SDK's default credentials chain: environment variables, " +
            "system properties, web identity, the default profile, or the container or instance role. " +
            "Any user who can create a document could then reach whatever that identity can, so it is off " +
            "by default. S3 Config documents that name no credentials use this identity, so turn this on " +
            "before upgrading if they rely on it. S3 volumes may always use it.")
    @JsonProperty("allowDefaultCredentials")
    public boolean isAllowDefaultCredentials() {
        return allowDefaultCredentials;
    }

    /// @return The names of the AWS profiles features may use.
    @NotNull
    @JsonPropertyDescription("The names of the AWS profiles that Athena Data Connections and S3 Config " +
            "documents may use, from the AWS config and credentials files of the Stroom nodes, e.g. " +
            "'athena-readonly'. Names are matched exactly. Each profile must be defined on every node that " +
            "may make the AWS call. With none, no profile may be used. S3 volumes may use any profile.")
    @JsonProperty("allowedProfiles")
    public List<String> getAllowedProfiles() {
        return allowedProfiles;
    }

    /// @return The regular expressions a role ARN must match one of.
    @NotNull
    @JsonPropertyDescription("Regular expressions that the ARN of an IAM role must match one of before " +
            "an Athena Data Connection or S3 Config document may assume it, e.g. " +
            "'^arn:aws:iam::123456789012:role/StroomAthena.*$'. With none, no role may be assumed. S3 " +
            "volumes may assume any role.")
    @JsonProperty("allowedRoleArns")
    public List<@ValidRegex String> getAllowedRoleArns() {
        return allowedRoleArns;
    }

    // Entries are trimmed and blank ones dropped, so stray spaces in YAML or the UI do not stop a
    // match.
    private static List<String> trimmed(final List<String> values) {
        return NullSafe.list(values)
                .stream()
                .filter(NullSafe::isNonBlankString)
                .map(String::trim)
                .toList();
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final AwsConfig that = (AwsConfig) o;
        return allowDefaultCredentials == that.allowDefaultCredentials
               && Objects.equals(allowedProfiles, that.allowedProfiles)
               && Objects.equals(allowedRoleArns, that.allowedRoleArns);
    }

    @Override
    public int hashCode() {
        return Objects.hash(allowDefaultCredentials, allowedProfiles, allowedRoleArns);
    }

    @Override
    public String toString() {
        return "AwsConfig{" +
               "allowDefaultCredentials=" + allowDefaultCredentials +
               ", allowedProfiles=" + allowedProfiles +
               ", allowedRoleArns=" + allowedRoleArns +
               '}';
    }
}
