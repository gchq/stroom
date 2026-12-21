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

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;

import java.util.List;
import java.util.Objects;

/// An AWS credentials provider that owns what it was built from, such as the STS client that
/// refreshes a role's session.
///
/// AWS SDK clients do not close the credentials provider they are given, so whoever builds a
/// client with this provider must close it when they close the client.
public final class CloseableAwsCredentialsProvider implements AwsCredentialsProvider, AutoCloseable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CloseableAwsCredentialsProvider.class);

    private final AwsCredentialsProvider delegate;
    private final List<AutoCloseable> resources;

    /// @param delegate  The provider that gives the credentials.
    /// @param resources What to close when this is closed, in order.
    CloseableAwsCredentialsProvider(final AwsCredentialsProvider delegate,
                                    final List<AutoCloseable> resources) {
        this.delegate = Objects.requireNonNull(delegate);
        this.resources = List.copyOf(resources);
    }

    @Override
    public AwsCredentials resolveCredentials() {
        return delegate.resolveCredentials();
    }

    /// @return The provider that gives the credentials, for tests and logging.
    public AwsCredentialsProvider getDelegate() {
        return delegate;
    }

    /// Closes the provider and everything it owns. Failures are logged, not thrown, so one
    /// failure does not stop the rest closing.
    @Override
    public void close() {
        for (final AutoCloseable resource : resources) {
            try {
                resource.close();
            } catch (final Exception e) {
                LOGGER.error(() -> LogUtil.message("Error closing {} - {}",
                        resource, LogUtil.exceptionMessage(e)), e);
            }
        }
    }

    @Override
    public String toString() {
        return "CloseableAwsCredentialsProvider{" +
               "delegate=" + delegate +
               '}';
    }
}
