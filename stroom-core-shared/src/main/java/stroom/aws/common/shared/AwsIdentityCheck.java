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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// What the administrator's `aws` configuration allows, and what stops an identity being used.
///
/// It holds no secret and never the role ARN patterns, only what a screen needs to offer the
/// allowed choices and explain a refusal.
@JsonPropertyOrder({"defaultAllowed", "profiles", "problems"})
@JsonInclude(Include.NON_NULL)
public final class AwsIdentityCheck {

    @JsonProperty
    private final boolean defaultAllowed;
    @JsonProperty
    private final List<String> profiles;
    @JsonProperty
    private final List<String> problems;

    /// @param defaultAllowed Whether Stroom's default AWS identity may be used.
    /// @param profiles       The AWS profiles that may be used.
    /// @param problems       What stops the identity being used, in the words the screens show.
    @JsonCreator
    public AwsIdentityCheck(@JsonProperty("defaultAllowed") final Boolean defaultAllowed,
                            @JsonProperty("profiles") final List<String> profiles,
                            @JsonProperty("problems") final List<String> problems) {
        this.defaultAllowed = Boolean.TRUE.equals(defaultAllowed);
        this.profiles = profiles == null
                ? List.of()
                : new ArrayList<>(profiles);
        this.problems = problems == null
                ? List.of()
                : new ArrayList<>(problems);
    }

    /// @return Whether Stroom's default AWS identity may be used.
    public boolean isDefaultAllowed() {
        return defaultAllowed;
    }

    /// @return The AWS profiles that may be used, never `null`.
    public List<String> getProfiles() {
        return profiles;
    }

    /// @return What stops the identity being used, never `null`.
    public List<String> getProblems() {
        return problems;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final AwsIdentityCheck that = (AwsIdentityCheck) o;
        return defaultAllowed == that.defaultAllowed
               && Objects.equals(profiles, that.profiles)
               && Objects.equals(problems, that.problems);
    }

    @Override
    public int hashCode() {
        return Objects.hash(defaultAllowed, profiles, problems);
    }

    @Override
    public String toString() {
        return "AwsIdentityCheck{" +
               "defaultAllowed=" + defaultAllowed +
               ", profiles=" + profiles +
               ", problems=" + problems +
               '}';
    }
}
