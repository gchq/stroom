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

package stroom.credentials.shared;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// An AWS access key: an access key ID, its secret access key and, for temporary credentials, a
/// session token.
@JsonPropertyOrder({
        "accessKeyId",
        "secretAccessKey",
        "sessionToken"
})
@JsonInclude(Include.NON_NULL)
public final class AwsKeySecret implements Secret {

    @JsonProperty
    private final String accessKeyId;
    @JsonProperty
    private final String secretAccessKey;
    @JsonProperty
    private final String sessionToken;

    /// @param accessKeyId     The access key ID, such as `AKIA...`.
    /// @param secretAccessKey The secret access key.
    /// @param sessionToken    The session token of temporary credentials, or `null` for a long-term key.
    @JsonCreator
    public AwsKeySecret(@JsonProperty("accessKeyId") final String accessKeyId,
                        @JsonProperty("secretAccessKey") final String secretAccessKey,
                        @JsonProperty("sessionToken") final String sessionToken) {
        this.accessKeyId = accessKeyId;
        this.secretAccessKey = secretAccessKey;
        this.sessionToken = sessionToken;
    }

    /// Creates a long-term key, with no session token.
    ///
    /// @param accessKeyId     The access key ID, such as `AKIA...`.
    /// @param secretAccessKey The secret access key.
    public AwsKeySecret(final String accessKeyId,
                        final String secretAccessKey) {
        this(accessKeyId, secretAccessKey, null);
    }

    /// @return The access key ID.
    public String getAccessKeyId() {
        return accessKeyId;
    }

    /// @return The secret access key.
    public String getSecretAccessKey() {
        return secretAccessKey;
    }

    /// @return The session token of temporary credentials, or `null` for a long-term key.
    public String getSessionToken() {
        return sessionToken;
    }

    @Override
    public boolean equals(final Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final AwsKeySecret that = (AwsKeySecret) o;
        return Objects.equals(accessKeyId, that.accessKeyId)
               && Objects.equals(secretAccessKey, that.secretAccessKey)
               && Objects.equals(sessionToken, that.sessionToken);
    }

    @Override
    public int hashCode() {
        return Objects.hash(accessKeyId, secretAccessKey, sessionToken);
    }

    // The secret access key and session token are left out.
    @Override
    public String toString() {
        return "AwsKeySecret{accessKeyId='" + accessKeyId + "'}";
    }
}
