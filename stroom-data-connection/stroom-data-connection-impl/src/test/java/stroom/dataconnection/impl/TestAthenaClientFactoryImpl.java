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

package stroom.dataconnection.impl;

import stroom.credentials.shared.AwsKeySecret;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentials;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;

import static org.assertj.core.api.Assertions.assertThat;

class TestAthenaClientFactoryImpl {

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    void keyWithoutSessionTokenGivesBasicCredentials(final String sessionToken) {
        final AwsCredentials credentials = AthenaClientFactoryImpl.credentials(
                new AwsKeySecret("AKIAEXAMPLE", "s3cret", sessionToken));

        assertThat(credentials).isInstanceOf(AwsBasicCredentials.class);
        assertThat(credentials.accessKeyId()).isEqualTo("AKIAEXAMPLE");
        assertThat(credentials.secretAccessKey()).isEqualTo("s3cret");
    }

    @Test
    void keyWithSessionTokenGivesSessionCredentials() {
        final AwsCredentials credentials = AthenaClientFactoryImpl.credentials(
                new AwsKeySecret("ASIAEXAMPLE", "s3cret", "session-token"));

        assertThat(credentials).isInstanceOf(AwsSessionCredentials.class);
        assertThat(((AwsSessionCredentials) credentials).sessionToken()).isEqualTo("session-token");
        assertThat(credentials.accessKeyId()).isEqualTo("ASIAEXAMPLE");
    }
}
