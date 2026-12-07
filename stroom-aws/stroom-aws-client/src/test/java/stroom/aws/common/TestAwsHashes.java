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

import static org.assertj.core.api.Assertions.assertThat;

class TestAwsHashes {

    @Test
    void sameValuesHashTheSame() {
        assertThat(AwsHashes.sha256Hex("AKIA", "secret", null))
                .isEqualTo(AwsHashes.sha256Hex("AKIA", "secret", null))
                .hasSize(64)
                .matches("[0-9a-f]+");
    }

    @Test
    void whereOneValueEndsMatters() {
        assertThat(AwsHashes.sha256Hex("ab", "c")).isNotEqualTo(AwsHashes.sha256Hex("a", "bc"));
        assertThat(AwsHashes.sha256Hex("a\0", "b")).isNotEqualTo(AwsHashes.sha256Hex("a", "\0b"));
        assertThat(AwsHashes.sha256Hex("ab")).isNotEqualTo(AwsHashes.sha256Hex("a", "b"));
    }

    @Test
    void nullIsNeitherEmptyNorAnyText() {
        assertThat(AwsHashes.sha256Hex((String) null)).isNotEqualTo(AwsHashes.sha256Hex(""));
        assertThat(AwsHashes.sha256Hex((String) null)).isNotEqualTo(AwsHashes.sha256Hex("\0"));
        assertThat(AwsHashes.sha256Hex((String) null)).isNotEqualTo(AwsHashes.sha256Hex("\1"));
        assertThat(AwsHashes.sha256Hex("AKIA", null)).isNotEqualTo(AwsHashes.sha256Hex("AKIA"));
    }

    @Test
    void noValuesHashAsNothing() {
        // The SHA-256 of no bytes.
        assertThat(AwsHashes.sha256Hex())
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }

    @Test
    void textIsHashedAsUtf8() {
        assertThat(AwsHashes.sha256Hex("café")).isNotEqualTo(AwsHashes.sha256Hex("cafe"));
    }
}
