/*
 * Copyright 2016-2025 Crown Copyright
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

package stroom.cluster.api;

import stroom.util.config.annotations.RequiresRestart;
import stroom.util.shared.AbstractConfig;
import stroom.util.shared.IsStroomConfig;
import stroom.util.time.StroomDuration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import io.dropwizard.validation.ValidationMethod;

import java.util.Objects;


@JsonPropertyOrder(alphabetic = true)
public class ClusterConfig extends AbstractConfig implements IsStroomConfig {

    private static final boolean DEFAULT_CLUSTER_CALL_USE_LOCAL = true;
    private static final boolean DEFAULT_CLUSTER_CALL_IGNORE_SSL_HOSTNAME_VERIFIER = true;
    private static final StroomDuration DEFAULT_CLUSTER_CALL_READ_TIMEOUT = StroomDuration.ofSeconds(60);

    private final boolean clusterCallUseLocal;
    private final StroomDuration clusterCallReadTimeout;
    private final boolean clusterCallIgnoreSSLHostnameVerifier;
    private final StroomDuration clusterResponseTimeout;

    public ClusterConfig() {
        clusterCallUseLocal = DEFAULT_CLUSTER_CALL_USE_LOCAL;
        clusterCallReadTimeout = DEFAULT_CLUSTER_CALL_READ_TIMEOUT;
        clusterCallIgnoreSSLHostnameVerifier = DEFAULT_CLUSTER_CALL_IGNORE_SSL_HOSTNAME_VERIFIER;
        clusterResponseTimeout = StroomDuration.ofSeconds(30);
    }

    @SuppressWarnings("unused")
    @JsonCreator
    public ClusterConfig(
            @JsonProperty("clusterCallUseLocal") final Boolean clusterCallUseLocal,
            @JsonProperty("clusterCallReadTimeout") final StroomDuration clusterCallReadTimeout,
            @JsonProperty("clusterCallIgnoreSSLHostnameVerifier") final Boolean clusterCallIgnoreSSLHostnameVerifier,
            @JsonProperty("clusterResponseTimeout") final StroomDuration clusterResponseTimeout) {
        this.clusterCallUseLocal = Objects.requireNonNullElse(clusterCallUseLocal,
                DEFAULT_CLUSTER_CALL_USE_LOCAL);
        this.clusterCallReadTimeout = Objects.requireNonNullElse(clusterCallReadTimeout,
                DEFAULT_CLUSTER_CALL_READ_TIMEOUT);
        this.clusterCallIgnoreSSLHostnameVerifier = Objects.requireNonNullElse(clusterCallIgnoreSSLHostnameVerifier,
                DEFAULT_CLUSTER_CALL_IGNORE_SSL_HOSTNAME_VERIFIER);
        this.clusterResponseTimeout = clusterResponseTimeout;
    }

    @RequiresRestart(RequiresRestart.RestartScope.SYSTEM)
    @JsonPropertyDescription("Do local calls when calling our own local services (true is an optimisation)")
    public boolean isClusterCallUseLocal() {
        return clusterCallUseLocal;
    }

    @JsonPropertyDescription("The longest time to wait for a reply to a call to another Stroom node, " +
            "e.g. a search, a cache clear or a token revocation. A node that accepts the call but never " +
            "replies then fails the call instead of holding it forever. Must be greater than zero. " +
            "A change applies to the next call.")
    public StroomDuration getClusterCallReadTimeout() {
        return clusterCallReadTimeout;
    }

    /// @return True if the cluster call read timeout is greater than zero.
    @SuppressWarnings("unused")
    @JsonIgnore
    @ValidationMethod(message = "clusterCallReadTimeout must be greater than zero")
    public boolean isClusterCallReadTimeoutValid() {
        return clusterCallReadTimeout.toMillis() > 0;
    }

    @RequiresRestart(RequiresRestart.RestartScope.SYSTEM)
    @JsonPropertyDescription("If cluster calls are using SSL then choose if we want to ignore host name " +
            "verification")
    public boolean isClusterCallIgnoreSSLHostnameVerifier() {
        return clusterCallIgnoreSSLHostnameVerifier;
    }

    @JsonPropertyDescription("Time before giving up on cluster results")
    public StroomDuration getClusterResponseTimeout() {
        return clusterResponseTimeout;
    }

    @Override
    public String toString() {
        return "ClusterConfig{" +
                "clusterCallUseLocal=" + clusterCallUseLocal +
                ", clusterCallReadTimeout='" + clusterCallReadTimeout + '\'' +
                ", clusterCallIgnoreSSLHostnameVerifier=" + clusterCallIgnoreSSLHostnameVerifier +
                ", clusterResponseTimeout='" + clusterResponseTimeout + '\'' +
                '}';
    }
}
