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
    private static final StroomDuration DEFAULT_PING_TIMEOUT = StroomDuration.ofSeconds(10);
    private static final StroomDuration DEFAULT_CLUSTER_CALL_LONG_READ_TIMEOUT = StroomDuration.ofMinutes(30);

    private final boolean clusterCallUseLocal;
    private final StroomDuration clusterCallReadTimeout;
    private final boolean clusterCallIgnoreSSLHostnameVerifier;
    private final StroomDuration clusterResponseTimeout;
    private final StroomDuration pingTimeout;
    private final StroomDuration clusterCallLongReadTimeout;

    public ClusterConfig() {
        clusterCallUseLocal = DEFAULT_CLUSTER_CALL_USE_LOCAL;
        clusterCallReadTimeout = DEFAULT_CLUSTER_CALL_READ_TIMEOUT;
        clusterCallIgnoreSSLHostnameVerifier = DEFAULT_CLUSTER_CALL_IGNORE_SSL_HOSTNAME_VERIFIER;
        clusterResponseTimeout = StroomDuration.ofSeconds(30);
        pingTimeout = DEFAULT_PING_TIMEOUT;
        clusterCallLongReadTimeout = DEFAULT_CLUSTER_CALL_LONG_READ_TIMEOUT;
    }

    @SuppressWarnings("unused")
    @JsonCreator
    public ClusterConfig(
            @JsonProperty("clusterCallUseLocal") final Boolean clusterCallUseLocal,
            @JsonProperty("clusterCallReadTimeout") final StroomDuration clusterCallReadTimeout,
            @JsonProperty("clusterCallIgnoreSSLHostnameVerifier") final Boolean clusterCallIgnoreSSLHostnameVerifier,
            @JsonProperty("clusterResponseTimeout") final StroomDuration clusterResponseTimeout,
            @JsonProperty("pingTimeout") final StroomDuration pingTimeout,
            @JsonProperty("clusterCallLongReadTimeout") final StroomDuration clusterCallLongReadTimeout) {
        this.clusterCallUseLocal = Objects.requireNonNullElse(clusterCallUseLocal,
                DEFAULT_CLUSTER_CALL_USE_LOCAL);
        this.clusterCallReadTimeout = Objects.requireNonNullElse(clusterCallReadTimeout,
                DEFAULT_CLUSTER_CALL_READ_TIMEOUT);
        this.clusterCallIgnoreSSLHostnameVerifier = Objects.requireNonNullElse(clusterCallIgnoreSSLHostnameVerifier,
                DEFAULT_CLUSTER_CALL_IGNORE_SSL_HOSTNAME_VERIFIER);
        this.clusterResponseTimeout = clusterResponseTimeout;
        this.pingTimeout = Objects.requireNonNullElse(pingTimeout, DEFAULT_PING_TIMEOUT);
        this.clusterCallLongReadTimeout = Objects.requireNonNullElse(clusterCallLongReadTimeout,
                DEFAULT_CLUSTER_CALL_LONG_READ_TIMEOUT);
    }

    @RequiresRestart(RequiresRestart.RestartScope.SYSTEM)
    @JsonPropertyDescription("Do local calls when calling our own local services (true is an optimisation)")
    public boolean isClusterCallUseLocal() {
        return clusterCallUseLocal;
    }

    /// @return The read timeout for calls to another node.
    @JsonPropertyDescription("The longest time to wait for a reply to a call to another Stroom node, " +
            "e.g. a cache clear or a token revocation. A node that accepts the call but never " +
            "replies then fails the call instead of holding it forever. Calls to other nodes use this " +
            "instead of jerseyClients.STROOM.timeout. Must be greater than zero. " +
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

    /// @return The read timeout for calls to another node that are known to run long.
    @JsonPropertyDescription("The longest time to wait for a reply to a call to another Stroom node that is " +
            "known to run long because the node does all the work before it replies, e.g. a search, a " +
            "download, a reference data purge, an index shard delete or flush, assigning processor tasks, " +
            "or sending or fetching Plan B data. Used instead of clusterCallReadTimeout for those calls. " +
            "Must be greater than zero. A change applies to the next call.")
    public StroomDuration getClusterCallLongReadTimeout() {
        return clusterCallLongReadTimeout;
    }

    /// @return True if the long cluster call read timeout is greater than zero.
    @SuppressWarnings("unused")
    @JsonIgnore
    @ValidationMethod(message = "clusterCallLongReadTimeout must be greater than zero")
    public boolean isClusterCallLongReadTimeoutValid() {
        return clusterCallLongReadTimeout.toMillis() > 0;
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

    /// @return The connect and read timeout for a ping to another node.
    @JsonPropertyDescription("The longest time to wait for another Stroom node to answer a ping. A ping " +
            "gets this long to connect and this long again for the reply. A node that does not answer in time " +
            "is treated as inactive, so it stops being sent cluster work and cannot be master. A ping still " +
            "running after twice this time, e.g. stuck in a TLS handshake, also counts as no answer. " +
            "Must be greater than zero. A change applies to the next ping.")
    public StroomDuration getPingTimeout() {
        return pingTimeout;
    }

    /// @return True if the ping timeout is greater than zero.
    @SuppressWarnings("unused")
    @JsonIgnore
    @ValidationMethod(message = "pingTimeout must be greater than zero")
    public boolean isPingTimeoutValid() {
        return pingTimeout.toMillis() > 0;
    }

    @Override
    public String toString() {
        return "ClusterConfig{" +
                "clusterCallUseLocal=" + clusterCallUseLocal +
                ", clusterCallReadTimeout='" + clusterCallReadTimeout + '\'' +
                ", clusterCallIgnoreSSLHostnameVerifier=" + clusterCallIgnoreSSLHostnameVerifier +
                ", clusterResponseTimeout='" + clusterResponseTimeout + '\'' +
                ", pingTimeout='" + pingTimeout + '\'' +
                ", clusterCallLongReadTimeout='" + clusterCallLongReadTimeout + '\'' +
                '}';
    }
}
