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

package stroom.aws.common.client.component;

import stroom.aws.common.client.model.AwsIdentityChoice;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentityCheck;
import stroom.aws.common.shared.AwsIdentitySource;

import com.google.gwt.junit.GWTMockUtilities;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// The form only works in a browser, so the controller's logic is tested through its static
// methods here, and its behaviour by the workbench stories of the screens that use it.
class TestAwsIdentityController {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";
    private static final AwsIdentityCheck NOTHING_ALLOWED = new AwsIdentityCheck(false, List.of(), List.of());
    private static final AwsIdentityCheck ALL_ALLOWED = new AwsIdentityCheck(
            true, List.of("athena-readonly"), List.of());

    @BeforeAll
    static void disarm() {
        // The controller's REST resource is made with GWT.create, which only works in a browser.
        GWTMockUtilities.disarm();
    }

    @AfterAll
    static void restore() {
        GWTMockUtilities.restore();
    }

    @Test
    void onlyS3MayUseNoCredentials() {
        assertThat(AwsIdentityController.sources(AwsCaller.ATHENA, false)).containsExactly(
                AwsIdentityChoice.CREDENTIAL, AwsIdentityChoice.PROFILE, AwsIdentityChoice.DEFAULT);
        assertThat(AwsIdentityController.sources(AwsCaller.S3, false)).containsExactly(
                AwsIdentityChoice.CREDENTIAL,
                AwsIdentityChoice.PROFILE,
                AwsIdentityChoice.DEFAULT,
                AwsIdentityChoice.ANONYMOUS);
    }

    @Test
    void onlyScreensWithS3SettingsMayUseThem() {
        assertThat(AwsIdentityController.sources(AwsCaller.S3, true)).containsExactly(
                AwsIdentityChoice.S3_SETTINGS,
                AwsIdentityChoice.CREDENTIAL,
                AwsIdentityChoice.PROFILE,
                AwsIdentityChoice.DEFAULT,
                AwsIdentityChoice.ANONYMOUS);
    }

    @Test
    void refusedSourcesAreMarkedInTheirNames() {
        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.PROFILE, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("AWS profile (none allowed)");
        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.DEFAULT, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Stroom's default AWS identity (turned off)");
        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.CREDENTIAL, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Stored credential");
        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.S3_SETTINGS, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Credentials in the S3 client settings below");

        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.PROFILE, ALL_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("AWS profile");
        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.DEFAULT, ALL_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Stroom's default AWS identity");
        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.DEFAULT, null, AwsCaller.ATHENA))
                .as("nothing is marked before the first check returns")
                .isEqualTo("Stroom's default AWS identity");
        assertThat(AwsIdentityController.sourceName(null, null, AwsCaller.ATHENA)).isEmpty();
    }

    /// An S3 volume may use any profile, so none are listed, and it is not marked as refused.
    @Test
    void profileIsNotMarkedRefusedForAVolume() {
        assertThat(AwsIdentityController.sourceName(AwsIdentityChoice.PROFILE, NOTHING_ALLOWED, AwsCaller.S3_VOLUME))
                .isEqualTo("AWS profile");
    }

    @Test
    void unlistedProfileIsKeptAndMarked() {
        // So a save never changes a stored profile the administrator has since removed.
        assertThat(AwsIdentityController.profileItems(ALL_ALLOWED, "athena-old"))
                .containsExactly("athena-readonly", "athena-old");
        assertThat(AwsIdentityController.profileItems(ALL_ALLOWED, "athena-readonly"))
                .containsExactly("athena-readonly");
        assertThat(AwsIdentityController.profileItems(null, null)).isEmpty();
        assertThat(AwsIdentityController.profileName("athena-old", ALL_ALLOWED)).isEqualTo("athena-old (not allowed)");
        assertThat(AwsIdentityController.profileName("athena-readonly", ALL_ALLOWED)).isEqualTo("athena-readonly");
    }

    @Test
    void hiddenFieldsAreLeftOut() {
        assertThat(AwsIdentityController.build(
                AwsIdentitySource.PROFILE, "athena-key", " athena-readonly ", " " + ROLE + " ", "stroom-prod"))
                .isEqualTo(AwsIdentity.builder()
                        .source(AwsIdentitySource.PROFILE)
                        .profileName("athena-readonly")
                        .roleArn(ROLE)
                        .externalId("stroom-prod")
                        .build());
        assertThat(AwsIdentityController.build(
                AwsIdentitySource.CREDENTIAL, "athena-key", "athena-readonly", " ", "stroom-prod"))
                .as("an external ID left when Role ARN is emptied is cleared")
                .isEqualTo(AwsIdentity.builder()
                        .source(AwsIdentitySource.CREDENTIAL)
                        .credentialName("athena-key")
                        .build());
        assertThat(AwsIdentityController.build(AwsIdentitySource.ANONYMOUS, "athena-key", null, ROLE, null))
                .as("no credentials take no role")
                .isEqualTo(AwsIdentity.builder()
                        .source(AwsIdentitySource.ANONYMOUS)
                        .build());
    }

    @Test
    void warningJoinsTheProblems() {
        assertThat(AwsIdentityController.warning(new AwsIdentityCheck(true, List.of(), List.of("One.", "Two."))))
                .isEqualTo("One. Two.");
        assertThat(AwsIdentityController.warning(ALL_ALLOWED)).isNull();
        assertThat(AwsIdentityController.warning(null)).isNull();
    }
}
