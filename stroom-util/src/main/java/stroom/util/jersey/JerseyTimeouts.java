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

package stroom.util.jersey;

import stroom.util.time.StroomDuration;

import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import org.glassfish.jersey.client.ClientProperties;

import java.util.Objects;

/// Sets read and connect timeouts on a single Jersey request or target, overriding the
/// timeouts of the client it came from.
///
/// A timeout set on an [Invocation.Builder] wins over one set on the [WebTarget] it was
/// built from, which wins over the client's own config.
public final class JerseyTimeouts {

    private JerseyTimeouts() {
    }

    /// Sets the longest wait for a reply on every request made from webTarget.
    ///
    /// @param webTarget   The target to set the timeout on.
    /// @param readTimeout The timeout, which must not be negative. Zero means no limit.
    /// @return webTarget, for chaining.
    public static WebTarget setReadTimeout(final WebTarget webTarget,
                                           final StroomDuration readTimeout) {
        Objects.requireNonNull(webTarget);
        return webTarget.property(ClientProperties.READ_TIMEOUT, toTimeoutMillis(readTimeout));
    }

    /// Sets the longest wait for a reply on the request being built.
    ///
    /// @param builder     The request builder to set the timeout on.
    /// @param readTimeout The timeout, which must not be negative. Zero means no limit.
    /// @return builder, for chaining.
    public static Invocation.Builder setReadTimeout(final Invocation.Builder builder,
                                                    final StroomDuration readTimeout) {
        Objects.requireNonNull(builder);
        return builder.property(ClientProperties.READ_TIMEOUT, toTimeoutMillis(readTimeout));
    }

    /// Sets the longest wait to open a connection for the request being built.
    ///
    /// @param builder        The request builder to set the timeout on.
    /// @param connectTimeout The timeout, which must not be negative. Zero means no limit.
    /// @return builder, for chaining.
    public static Invocation.Builder setConnectTimeout(final Invocation.Builder builder,
                                                       final StroomDuration connectTimeout) {
        Objects.requireNonNull(builder);
        return builder.property(ClientProperties.CONNECT_TIMEOUT, toTimeoutMillis(connectTimeout));
    }

    /// Converts a timeout to the whole milliseconds Jersey expects, capped at
    /// [Integer#MAX_VALUE].
    ///
    /// @param timeout The timeout, which must not be null or negative.
    /// @return The timeout in milliseconds.
    /// @throws IllegalArgumentException If timeout is negative.
    static int toTimeoutMillis(final StroomDuration timeout) {
        Objects.requireNonNull(timeout, "Null timeout");
        final long millis = timeout.toMillis();
        if (millis < 0) {
            throw new IllegalArgumentException("Timeout must not be negative: " + timeout);
        }
        return (int) Math.min(millis, Integer.MAX_VALUE);
    }
}
