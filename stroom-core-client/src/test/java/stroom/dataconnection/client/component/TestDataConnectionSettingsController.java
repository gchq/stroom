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

package stroom.dataconnection.client.component;

import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.dataconnection.shared.AthenaConnectionSettings;
import stroom.dataconnection.shared.DataConnectionType;

import com.google.gwt.junit.GWTMockUtilities;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestDataConnectionSettingsController {

    @BeforeAll
    static void disarm() {
        // The controller's REST resource is made with GWT.create, which only works in a browser
        GWTMockUtilities.disarm();
    }

    @AfterAll
    static void restore() {
        GWTMockUtilities.restore();
    }

    @Test
    void emptySettingsAreNothingEntered() {
        assertThat(DataConnectionSettingsController.isNothingEntered(AthenaConnectionSettings.builder().build()))
                .isTrue();
    }

    /// The AWS identity form shows a document with no identity as Stored credential with none
    /// chosen, so a document that never had Athena settings keeps none.
    @Test
    void identityFormShownEmptyIsNothingEntered() {
        assertThat(DataConnectionSettingsController.isNothingEntered(AthenaConnectionSettings.builder()
                .identity(AwsIdentity.builder().source(AwsIdentitySource.CREDENTIAL).build())
                .build()))
                .isTrue();
    }

    @Test
    void chosenIdentityIsEntered() {
        assertThat(DataConnectionSettingsController.isNothingEntered(AthenaConnectionSettings.builder()
                .identity(AwsIdentity.builder().source(AwsIdentitySource.DEFAULT).build())
                .build()))
                .isFalse();
        assertThat(DataConnectionSettingsController.isNothingEntered(AthenaConnectionSettings.builder()
                .identity(AwsIdentity.builder()
                        .source(AwsIdentitySource.CREDENTIAL)
                        .credentialName("athena-reader")
                        .build())
                .build()))
                .isFalse();
    }

    @Test
    void otherSettingIsEntered() {
        assertThat(DataConnectionSettingsController.isNothingEntered(AthenaConnectionSettings.builder()
                .identity(AwsIdentity.builder().source(AwsIdentitySource.CREDENTIAL).build())
                .region("eu-west-2")
                .build()))
                .isFalse();
    }

    /// A new Athena document saved as shown keeps the identity the form shows, so its queries are
    /// refused with the identity form's message rather than for having no Athena settings.
    @Test
    void newAthenaDocumentSavesTheIdentityItShows() {
        final AthenaConnectionSettings shown = AthenaConnectionSettings.builder()
                .identity(AwsIdentity.builder().source(AwsIdentitySource.CREDENTIAL).build())
                .build();
        assertThat(DataConnectionSettingsController.isLeftUnset(null, shown, DataConnectionType.ATHENA))
                .isFalse();
        assertThat(DataConnectionSettingsController.isLeftUnset(null, shown, DataConnectionType.JDBC))
                .as("another type keeps no Athena settings")
                .isTrue();
        assertThat(DataConnectionSettingsController.isLeftUnset(shown, shown, DataConnectionType.JDBC))
                .as("settings once stored are kept")
                .isFalse();
    }
}
