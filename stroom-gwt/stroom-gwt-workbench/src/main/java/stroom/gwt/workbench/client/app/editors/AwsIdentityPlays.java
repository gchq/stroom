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

package stroom.gwt.workbench.client.app.editors;

import stroom.gwt.workbench.client.app.rest.RestFixtures;
import stroom.gwt.workbench.client.app.rest.RestReply;
import stroom.gwt.workbench.client.app.screen.StroomDom;
import stroom.gwt.workbench.framework.client.play.Play;
import stroom.gwt.workbench.framework.client.play.Query;

/// What the stories of the screens with an AWS identity (`AwsIdentityForm`: an Athena Data
/// Connection, an S3 Config, an S3 volume) share: the routes the form's controller calls, and how
/// a play finds and changes its fields.
///
/// | Stroom endpoint | Used for |
/// |---|---|
/// | `POST /aws/v1/checkIdentity` | whether the `aws` configuration allows the identity |
/// | `POST /credentials/findCredentials` | the AWS access keys listed |
/// | `POST /credentials/getByName` | the saved credential |
public final class AwsIdentityPlays {

    /// The identity check's path.
    public static final String CHECK = "/aws/v1/checkIdentity";

    /// A role to assume.
    public static final String ROLE = "arn:aws:iam::123456789012:role/StroomReadOnly";

    /// AwsResource.checkIdentity(): the profile 'athena-readonly' and Stroom's default identity
    /// allowed, and no problems.
    public static final String ALL_ALLOWED = """
            {"defaultAllowed": true, "profiles": ["athena-readonly"], "problems": []}""";

    /// AwsResource.checkIdentity(): nothing allowed, with the problem the server gives.
    public static final String NOTHING_ALLOWED = """
            {"defaultAllowed": false, "profiles": [],
              "problems": ["No AWS profiles are allowed. Ask an administrator to set aws.allowedProfiles."]}""";

    // A FormGroup gives its control the group's identity as its id (AwsIdentityForm.ui.xml)

    /// The source's selection box.
    public static final String SOURCE = "#awsIdentitySource";
    /// The credential's selection box.
    public static final String CREDENTIAL = "#awsIdentityCredential";
    /// The profile's selection box.
    public static final String PROFILE = "#awsIdentityProfile";
    /// The typed profile name, for an S3 volume.
    public static final String PROFILE_NAME = "#awsIdentityProfileName";
    /// The role ARN.
    public static final String ROLE_ARN = "#awsIdentityRoleArn";
    /// The external ID.
    public static final String EXTERNAL_ID = "#awsIdentityExternalId";

    // CredentialsResource.findCredentials(): the AWS access keys
    private static final String CREDENTIALS = """
            {"values": [{"uuid": "a1", "name": "athena-key", "credentialType": "AWS_KEY"}],
              "pageResponse": {"offset": 0, "length": 1, "total": 1, "exact": true}}""";

    private AwsIdentityPlays() {
        // Static utility
    }

    /// Adds the identity check, answering that everything is allowed, and the AWS access keys.
    ///
    /// @param builder The fixtures to add to.
    /// @return The builder.
    public static RestFixtures.Builder routes(final RestFixtures.Builder builder) {
        return checkRoute(builder, RestReply.json(ALL_ALLOWED))
                .post("/credentials/findCredentials", RestReply.json(CREDENTIALS))
                .post("/credentials/getByName", RestReply.json(
                        "{\"uuid\": \"a1\", \"name\": \"athena-key\", \"credentialType\": \"AWS_KEY\"}"));
    }

    /// Adds the identity check only, for a screen whose stories list credentials of their own.
    ///
    /// @param builder The fixtures to add to.
    /// @param reply   The check's reply.
    /// @return The builder.
    public static RestFixtures.Builder checkRoute(final RestFixtures.Builder builder, final RestReply reply) {
        return builder.post(CHECK, reply);
    }

    /// @param play The play.
    /// @return The source's selection box's text box, which shows the source chosen.
    public static Query source(final Play play) {
        return selectionBox(play, SOURCE);
    }

    /// @param play The play.
    /// @param id   A selection box's id, e.g. [#PROFILE].
    /// @return Its text box, which shows the value chosen.
    public static Query selectionBox(final Play play, final String id) {
        return play.within(play.querySelector(id)).querySelector(StroomDom.SELECTION_BOX);
    }

    /// Whether a JSON body (as GWT's REST client writes it, with nulls) gives a property a value.
    ///
    /// @param body The JSON body.
    /// @param name The property's name.
    /// @return Whether the property is there and isn't `null`.
    public static boolean hasValue(final String body, final String name) {
        // [\s\S] rather than (?s), which a browser's RegExp doesn't take
        return body.matches("[\\s\\S]*\"" + name + "\"\\s*:\\s*[^n\\s][\\s\\S]*");
    }

    /// Chooses a source, as a user does.
    ///
    /// @param play   The play.
    /// @param source The source's name, as listed.
    public static void chooseSource(final Play play, final String source) {
        play.click(source(play));
        play.click(play.screen().findByRole("option", source));
    }
}
