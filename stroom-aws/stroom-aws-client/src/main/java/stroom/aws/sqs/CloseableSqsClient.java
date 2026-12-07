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

package stroom.aws.sqs;

import software.amazon.awssdk.services.sqs.SqsClient;

import java.util.Objects;

/// An SQS client with the credentials provider it was built with, which the AWS SDK client does
/// not close itself. Closing this closes both.
///
/// @param client      The SQS client.
/// @param credentials The client's credentials provider, such as one holding an STS client.
public record CloseableSqsClient(SqsClient client,
                                 AutoCloseable credentials) implements AutoCloseable {

    /// @param client      The SQS client.
    /// @param credentials The client's credentials provider, such as one holding an STS client.
    public CloseableSqsClient {
        Objects.requireNonNull(client);
        Objects.requireNonNull(credentials);
    }

    /// Closes the client, then its credentials provider, even if closing the client fails.
    ///
    /// @throws Exception If either fails to close. If both fail, the client's error is thrown with
    ///                   the credentials provider's added as suppressed.
    @Override
    public void close() throws Exception {
        try {
            client.close();
        } catch (final RuntimeException e) {
            try {
                credentials.close();
            } catch (final Exception credentialsError) {
                e.addSuppressed(credentialsError);
            }
            throw e;
        }
        credentials.close();
    }
}
