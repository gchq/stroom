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

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAwsClientWithCredentials {

    private final SqsClient client = Mockito.mock(SqsClient.class);
    private final AutoCloseable credentials = Mockito.mock(AutoCloseable.class);

    @Test
    void closesTheClientThenItsCredentials() throws Exception {
        new AwsClientWithCredentials<>(client, credentials).close();

        final InOrder inOrder = Mockito.inOrder(client, credentials);
        inOrder.verify(client).close();
        inOrder.verify(credentials).close();
    }

    @Test
    void credentialsAreClosedEvenIfTheClientFails() throws Exception {
        final IllegalStateException clientError = new IllegalStateException("client");
        Mockito.doThrow(clientError).when(client).close();

        assertThatThrownBy(() -> new AwsClientWithCredentials<>(client, credentials).close())
                .isSameAs(clientError);

        Mockito.verify(credentials).close();
    }

    @Test
    void checkedCredentialsErrorIsWrapped() throws Exception {
        final IOException credentialsError = new IOException("credentials");
        Mockito.doThrow(credentialsError).when(credentials).close();

        assertThatThrownBy(() -> new AwsClientWithCredentials<>(client, credentials).close())
                .isInstanceOf(RuntimeException.class)
                .hasCause(credentialsError);
    }

    @Test
    void clientErrorWinsWhenBothFail() throws Exception {
        final IllegalStateException clientError = new IllegalStateException("client");
        final IllegalArgumentException credentialsError = new IllegalArgumentException("credentials");
        Mockito.doThrow(clientError).when(client).close();
        Mockito.doThrow(credentialsError).when(credentials).close();

        assertThatThrownBy(() -> new AwsClientWithCredentials<>(client, credentials).close())
                .isSameAs(clientError);
        assertThat(clientError.getSuppressed()).containsExactly(credentialsError);
    }

    @Test
    void nullsAreRefused() {
        assertThatThrownBy(() -> new AwsClientWithCredentials<SqsClient>(null, credentials))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new AwsClientWithCredentials<>(client, null))
                .isInstanceOf(NullPointerException.class);
    }
}
