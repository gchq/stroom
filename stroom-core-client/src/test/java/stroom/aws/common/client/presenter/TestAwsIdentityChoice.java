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

package stroom.aws.common.client.presenter;

import stroom.aws.common.shared.AwsIdentitySource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestAwsIdentityChoice {

    @ParameterizedTest
    @EnumSource(AwsIdentitySource.class)
    void everySourceHasAChoiceWithItsName(final AwsIdentitySource source) {
        final AwsIdentityChoice choice = AwsIdentityChoice.of(source);

        assertThat(choice.getSource()).isEqualTo(source);
        assertThat(choice.getDisplayValue()).isEqualTo(source.getDisplayValue());
    }

    @Test
    void s3SettingsIsNoSource() {
        assertThat(AwsIdentityChoice.S3_SETTINGS.getSource()).isNull();
        assertThat(AwsIdentityChoice.S3_SETTINGS.getDisplayValue())
                .isEqualTo("Credentials in the S3 client settings below");
    }
}
