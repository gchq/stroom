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

package stroom.aws.common.shared;

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestAwsIdentity {

    @ParameterizedTest
    @EnumSource(AwsIdentitySource.class)
    void survivesJsonForEverySource(final AwsIdentitySource source) {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(source)
                .credentialName("athena-key")
                .profileName("athena-readonly")
                .roleArn("arn:aws:iam::123456789012:role/StroomAthenaReadOnly")
                .externalId("stroom-prod")
                .build();

        final String json = JsonUtil.writeValueAsString(identity);
        final AwsIdentity fromJson = JsonUtil.readValue(json, AwsIdentity.class);

        assertThat(fromJson).isEqualTo(identity);
        assertThat(fromJson.getSource()).isEqualTo(source);
    }

    @Test
    void jsonOmitsUnsetValues() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .build();

        final String json = JsonUtil.writeValueAsString(identity);

        assertThat(json)
                .contains("\"source\"")
                .doesNotContain("credentialName")
                .doesNotContain("profileName")
                .doesNotContain("roleArn")
                .doesNotContain("externalId");
    }

    @Test
    void copyKeepsEveryField() {
        final AwsIdentity identity = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .profileName("athena-readonly")
                .roleArn("arn:aws:iam::123456789012:role/Reader")
                .externalId("ext-1")
                .build();

        assertThat(identity.copy().build()).isEqualTo(identity);
        assertThat(identity.copy().roleArn(null).build())
                .isNotEqualTo(identity)
                .extracting(AwsIdentity::getRoleArn)
                .isNull();
    }

    @Test
    void everySourceHasADisplayValue() {
        for (final AwsIdentitySource source : AwsIdentitySource.values()) {
            assertThat(source.getDisplayValue()).isNotBlank();
        }
    }
}
