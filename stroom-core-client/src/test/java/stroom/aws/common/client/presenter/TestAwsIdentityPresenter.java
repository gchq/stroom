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

// The presenter builds GWT widgets, which only works in a browser, so its logic is tested through
// its static methods.
class TestAwsIdentityPresenter {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";
    private static final AwsIdentityCheck NOTHING_ALLOWED = new AwsIdentityCheck(false, List.of(), List.of());
    private static final AwsIdentityCheck ALL_ALLOWED = new AwsIdentityCheck(
            true, List.of("athena-readonly"), List.of());

    @BeforeAll
    static void disarm() {
        // The presenter's REST resource is made with GWT.create, which only works in a browser.
        GWTMockUtilities.disarm();
    }

    @AfterAll
    static void restore() {
        GWTMockUtilities.restore();
    }

    @Test
    void onlyS3MayUseNoCredentials() {
        assertThat(AwsIdentityPresenter.sources(AwsCaller.ATHENA)).containsExactly(
                AwsIdentitySource.CREDENTIAL, AwsIdentitySource.PROFILE, AwsIdentitySource.DEFAULT);
        assertThat(AwsIdentityPresenter.sources(AwsCaller.S3)).containsExactly(
                AwsIdentitySource.CREDENTIAL,
                AwsIdentitySource.PROFILE,
                AwsIdentitySource.DEFAULT,
                AwsIdentitySource.ANONYMOUS);
    }

    @Test
    void refusedSourcesAreMarkedInTheirNames() {
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentitySource.PROFILE, NOTHING_ALLOWED))
                .isEqualTo("AWS profile (none allowed)");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentitySource.DEFAULT, NOTHING_ALLOWED))
                .isEqualTo("Stroom's default AWS identity (turned off)");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentitySource.CREDENTIAL, NOTHING_ALLOWED))
                .isEqualTo("Stored credential");

        assertThat(AwsIdentityPresenter.sourceName(AwsIdentitySource.PROFILE, ALL_ALLOWED)).isEqualTo("AWS profile");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentitySource.DEFAULT, ALL_ALLOWED))
                .isEqualTo("Stroom's default AWS identity");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentitySource.DEFAULT, null))
                .as("nothing is marked before the first check returns")
                .isEqualTo("Stroom's default AWS identity");
    }

    @Test
    void unlistedProfileIsKeptAndMarked() {
        // So a save never changes a stored profile the administrator has since removed.
        assertThat(AwsIdentityPresenter.profileItems(ALL_ALLOWED, "athena-old"))
                .containsExactly("athena-readonly", "athena-old");
        assertThat(AwsIdentityPresenter.profileItems(ALL_ALLOWED, "athena-readonly"))
                .containsExactly("athena-readonly");
        assertThat(AwsIdentityPresenter.profileItems(null, null)).isEmpty();
        assertThat(AwsIdentityPresenter.profileName("athena-old", ALL_ALLOWED)).isEqualTo("athena-old (not allowed)");
        assertThat(AwsIdentityPresenter.profileName("athena-readonly", ALL_ALLOWED)).isEqualTo("athena-readonly");
    }

    @Test
    void hiddenFieldsAreLeftOut() {
        assertThat(AwsIdentityPresenter.build(
                AwsIdentitySource.PROFILE, "athena-key", " athena-readonly ", " " + ROLE + " ", "stroom-prod"))
                .isEqualTo(AwsIdentity.builder()
                        .source(AwsIdentitySource.PROFILE)
                        .profileName("athena-readonly")
                        .roleArn(ROLE)
                        .externalId("stroom-prod")
                        .build());
        assertThat(AwsIdentityPresenter.build(
                AwsIdentitySource.CREDENTIAL, "athena-key", "athena-readonly", " ", "stroom-prod"))
                .as("an external ID left when Role ARN is emptied is cleared")
                .isEqualTo(AwsIdentity.builder()
                        .source(AwsIdentitySource.CREDENTIAL)
                        .credentialName("athena-key")
                        .build());
        assertThat(AwsIdentityPresenter.build(AwsIdentitySource.ANONYMOUS, "athena-key", null, ROLE, null))
                .as("no credentials take no role")
                .isEqualTo(AwsIdentity.builder()
                        .source(AwsIdentitySource.ANONYMOUS)
                        .build());
    }

    @Test
    void documentWithoutAnIdentityKeepsNoneUntilOneIsEntered() {
        // New documents show Stored credential with none chosen; reading and writing changes nothing.
        final AwsIdentity untouched = AwsIdentityPresenter.build(AwsIdentitySource.CREDENTIAL, null, null, null, null);
        final AwsIdentity picked = AwsIdentityPresenter.build(
                AwsIdentitySource.CREDENTIAL, "athena-key", null, null, null);

        assertThat(AwsIdentityPresenter.toSave(null, untouched)).isNull();
        assertThat(AwsIdentityPresenter.toSave(null, picked)).isEqualTo(picked);
        assertThat(AwsIdentityPresenter.toSave(picked, untouched))
                .as("a credential the user removed stays removed")
                .isEqualTo(untouched);
    }

    @Test
    void warningJoinsTheProblems() {
        assertThat(AwsIdentityPresenter.warning(new AwsIdentityCheck(true, List.of(), List.of("One.", "Two."))))
                .isEqualTo("One. Two.");
        assertThat(AwsIdentityPresenter.warning(ALL_ALLOWED)).isNull();
        assertThat(AwsIdentityPresenter.warning(null)).isNull();
    }
}
