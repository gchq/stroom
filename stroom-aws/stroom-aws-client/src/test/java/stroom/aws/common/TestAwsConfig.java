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

import stroom.test.common.util.test.TestingHomeAndTempProvidersModule;
import stroom.util.config.AppConfigValidator;
import stroom.util.config.ConfigValidator;
import stroom.util.json.JsonUtil;
import stroom.util.shared.AbstractConfig;
import stroom.util.validation.ValidationModule;

import com.google.inject.Guice;
import com.google.inject.Injector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAwsConfig {

    @Test
    void everythingIsOffByDefault() {
        final AwsConfig config = new AwsConfig();

        assertThat(config.isAllowDefaultCredentials()).isFalse();
        assertThat(config.getAllowedProfiles()).isEmpty();
        assertThat(config.getAllowedRoleArns()).isEmpty();
    }

    @Test
    void missingValuesTakeDefaults() {
        final AwsConfig config = new AwsConfig(null, null, null);

        assertThat(config).isEqualTo(new AwsConfig());
    }

    @Test
    void readsFromJson() {
        final String json = """
                {
                  "allowDefaultCredentials": true,
                  "allowedProfiles": ["athena-readonly"],
                  "allowedRoleArns": ["^arn:aws:iam::123456789012:role/StroomAthena.*$"]
                }
                """;

        final AwsConfig config = JsonUtil.readValue(json, AwsConfig.class);

        assertThat(config.isAllowDefaultCredentials()).isTrue();
        assertThat(config.getAllowedProfiles()).containsExactly("athena-readonly");
        assertThat(config.getAllowedRoleArns())
                .containsExactly("^arn:aws:iam::123456789012:role/StroomAthena.*$");
    }

    @Test
    void allowedEntriesAreTrimmedAndBlanksDropped() {
        final AwsConfig config = new AwsConfig(
                false,
                List.of(" athena-readonly ", " "),
                List.of(" ^arn:aws:iam::123456789012:role/.*$\t", ""));

        assertThat(config.getAllowedProfiles()).containsExactly("athena-readonly");
        assertThat(config.getAllowedRoleArns()).containsExactly("^arn:aws:iam::123456789012:role/.*$");
    }

    @Test
    void survivesJson() {
        final AwsConfig config = new AwsConfig(
                true,
                List.of("a", "b"),
                List.of("^arn:aws:iam::123456789012:role/.*$"));

        final AwsConfig fromJson = JsonUtil.readValue(JsonUtil.writeValueAsString(config), AwsConfig.class);

        assertThat(fromJson).isEqualTo(config);
    }

    @Test
    void validRoleArnPatternsPassValidation(@TempDir final Path tempDir) {
        final AwsConfig config = new AwsConfig(
                false,
                List.of(),
                List.of("^arn:aws:iam::123456789012:role/StroomAthena.*$"));

        assertThat(validate(tempDir, config).getErrorCount()).isZero();
    }

    @Test
    void invalidRoleArnPatternFailsValidation(@TempDir final Path tempDir) {
        final AwsConfig config = new AwsConfig(
                false,
                List.of(),
                List.of("^arn:aws:iam::123456789012:role/.*$", "role/((("));

        assertThat(validate(tempDir, config).getErrorCount()).isEqualTo(1);
    }

    private static ConfigValidator.Result<AbstractConfig> validate(final Path tempDir, final AwsConfig config) {
        final Injector injector = Guice.createInjector(
                new TestingHomeAndTempProvidersModule(tempDir),
                new ValidationModule());
        return injector.getInstance(AppConfigValidator.class).validateRecursively(config);
    }
}
