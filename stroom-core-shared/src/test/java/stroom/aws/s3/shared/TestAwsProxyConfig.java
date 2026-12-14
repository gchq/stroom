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

package stroom.aws.s3.shared;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestAwsProxyConfig {

    /// S3 client settings are logged, and print their proxy settings.
    @Test
    void passwordIsNeverPrinted() {
        final AwsProxyConfig proxy = AwsProxyConfig.builder()
                .host("proxy.example.com")
                .username("jbloggs")
                .password("pr0xy-s3cret")
                .build();

        assertThat(proxy.toString())
                .contains("proxy.example.com", "jbloggs", "password='****'")
                .doesNotContain("pr0xy-s3cret");
        assertThat(AwsProxyConfig.builder().build().toString()).contains("password=null");
    }
}
