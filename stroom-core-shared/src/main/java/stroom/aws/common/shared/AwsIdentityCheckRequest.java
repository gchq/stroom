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

/// Asks whether the administrator's `aws` configuration allows an AWS identity for a feature.
@JsonPropertyOrder({"identity", "caller"})
@JsonInclude(Include.NON_NULL)
public final class AwsIdentityCheckRequest {

    @JsonProperty
    private final AwsIdentity identity;
    @JsonProperty
    private final AwsCaller caller;

    /// @param identity The identity as entered, or `null` if none is chosen.
    /// @param caller   The kind of feature that will use it.
    @JsonCreator
    public AwsIdentityCheckRequest(@JsonProperty("identity") final AwsIdentity identity,
                                   @JsonProperty("caller") final AwsCaller caller) {
        this.identity = identity;
        this.caller = caller;
    }

    /// @return The identity as entered, or `null` if none is chosen.
    public AwsIdentity getIdentity() {
        return identity;
    }

    /// @return The kind of feature that will use the identity.
    public AwsCaller getCaller() {
        return caller;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final AwsIdentityCheckRequest that = (AwsIdentityCheckRequest) o;
        return Objects.equals(identity, that.identity) && caller == that.caller;
    }

    @Override
    public int hashCode() {
        return Objects.hash(identity, caller);
    }

    @Override
    public String toString() {
        return "AwsIdentityCheckRequest{" +
               "identity=" + identity +
               ", caller=" + caller +
               '}';
    }
}
