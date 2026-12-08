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

import stroom.aws.s3.client.component.S3ConfigEditor;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.aws.s3.shared.S3ConfigResource;
import stroom.docref.DocRef;
import stroom.gwt.workbench.client.app.editors.DocEditors.DocResource;
import stroom.gwt.workbench.client.app.rest.RequestMatcher;
import stroom.gwt.workbench.client.app.rest.RestFixtures;
import stroom.gwt.workbench.client.app.rest.RestReply;
import stroom.gwt.workbench.client.app.screen.ScreenHarness;
import stroom.gwt.workbench.framework.client.play.Play;
import stroom.gwt.workbench.framework.client.play.Query;
import stroom.gwt.workbench.framework.client.play.Value;
import stroom.gwt.workbench.framework.client.story.StoryContext;
import stroom.gwt.workbench.framework.client.story.StoryLayout;
import stroom.gwt.workbench.framework.client.story.StoryRegistry;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.ui.Widget;

import java.util.List;

/// The `App/Editors/S3ConfigEditor` stories, showing Stroom's real [S3ConfigEditor] (an S3
/// Config's tab: Config, Documentation and Permissions) with fake REST replies. Its Config tab is
/// the AWS identity form above the S3 client settings, so the identity check covers the settings.
///
/// As `S3ConfigPlugin` does, the story fetches the document (`GET /s3/v1/{uuid}`) and reads it into
/// the editor ([DocEditors#open]). The other routes:
///
/// | Stroom endpoint | Used for |
/// |---|---|
/// | `POST /aws/v1/checkIdentity` | whether the `aws` configuration allows the identity ([AwsIdentityPlays]) |
/// | `POST /credentials/findCredentials` (and `getByName` for the saved one) | the AWS access keys |
/// | `POST /s3/v1/download` | Download |
/// | the Permissions tab's routes | the Permissions tab |
public final class S3ConfigEditorStories {

    private static final DocRef DOC_REF = new DocRef(S3ConfigDoc.TYPE, "s3-1", "My S3");
    private static final String UPDATE = "/s3/v1/s3-1";

    // S3ConfigResource.fetch(): settings with no identity, so their own credentials are used
    private static final String SETTINGS_DOC = """
            {"type": "S3Config", "uuid": "s3-1", "name": "My S3",
              "data": "{\\"region\\": \\"eu-west-2\\"}", "description": "# S3 docs"}""";

    // One with an AWS profile and a role to assume
    private static final String PROFILE_DOC = """
            {"type": "S3Config", "uuid": "s3-1", "name": "My S3",
              "identity": {"source": "PROFILE", "profileName": "athena-readonly", "roleArn": "ROLE"},
              "data": "{\\"region\\": \\"eu-west-2\\"}"}""".replace("ROLE", AwsIdentityPlays.ROLE);

    private static final String DOWNLOAD_REPLY = """
            {"resourceKey": {"key": "k1", "name": "my-s3.json"}, "messageList": []}""";

    private S3ConfigEditorStories() {
        // Static utility
    }

    /// Adds the stories to the registry.
    ///
    /// @param registry The registry to add to.
    public static void addTo(final StoryRegistry registry) {
        registry.component("App/Editors/S3ConfigEditor", S3ConfigEditorStories.class)
                .layout(StoryLayout.FULLSCREEN)
                // A document with no identity shows that its settings' own credentials are used:
                // no credential or role, and it is checked as having no identity, with the settings
                .story("Default", context -> render(context, SETTINGS_DOC, false))
                .withPlay(play -> {
                    for (final String label : new String[]{"Config", "Documentation", "Permissions"}) {
                        play.waitFor(() -> play.expect(DocEditors.tab(play, label)).toBeInTheDocument());
                    }
                    play.expect(play.getByRole("button", "Download S3 Configuration")).toBeInTheDocument();
                    play.waitFor(() -> play.expect(AwsIdentityPlays.source(play))
                            .toHaveValue("Credentials in the S3 client settings below"));
                    play.expect(play.getByText("Credential", "label")).not().toBeVisible();
                    play.expect(play.getByText("Role ARN (optional)", "label")).not().toBeVisible();
                    play.expect(play.getByText("S3 Client Settings", "label")).toBeVisible();
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post(AwsIdentityPlays.CHECK)
                                    .withJsonBodyContaining("""
                                            {"caller": "S3",
                                             "s3ClientConfigJson": "{\\"region\\": \\"eu-west-2\\"}"}""")
                                    .withBody("no identity", body -> !AwsIdentityPlays.hasValue(body, "identity"))
                                    .toSpyMatcher()));
                    play.expect(play.getByRole("button", "Save")).toHaveAttribute("aria-disabled", "true");
                    DocEditors.expectNoProblems(play);
                })
                // Read only: the identity and the settings can be read, not changed
                .story("ReadOnly", context -> render(context, PROFILE_DOC, true))
                .withPlay(play -> {
                    play.waitFor(() -> play.expect(AwsIdentityPlays.source(play)).toHaveValue("AWS profile"));
                    play.expect(play.querySelector(AwsIdentityPlays.SOURCE))
                            .toHaveClass("selection-box--read-only");
                    play.expect(play.querySelector(AwsIdentityPlays.ROLE_ARN)).toHaveAttribute("readonly");
                    play.expect(play.getByText("Read only", ".link-tab-panel__read-only-note")).toBeVisible();
                    DocEditors.expectNoProblems(play);
                })
                // S3 may use no credentials, and a screen with S3 client settings may use theirs
                .story("Sources", context -> render(context, SETTINGS_DOC, false))
                .withPlay(play -> {
                    final Play screen = play.screen();
                    play.waitFor(() -> play.expect(AwsIdentityPlays.source(play))
                            .toHaveValue("Credentials in the S3 client settings below"));
                    play.click(AwsIdentityPlays.source(play));
                    screen.findByRole("option", "No credentials (public bucket)");
                    final Value<List<String>> options = play.capture("options",
                            screen.getAllByRole("option").textContents());
                    play.expect("the sources", () -> options.get()).toEqual(List.of(
                            "Credentials in the S3 client settings below",
                            "Stored credential",
                            "AWS profile",
                            "Stroom's default AWS identity",
                            "No credentials (public bucket)"));
                    play.keyboard("{Escape}");
                    DocEditors.expectNoProblems(play);
                })
                // Stored credential chosen, though none is picked yet, is saved, so the warning asks
                // for one rather than the settings being used without a word
                .story("StoredCredentialSaved", context -> render(context, SETTINGS_DOC, false))
                .withPlay(play -> {
                    final Query save = play.findByRole("button", "Save");
                    play.waitFor(() -> play.expect(AwsIdentityPlays.source(play))
                            .toHaveValue("Credentials in the S3 client settings below"));
                    AwsIdentityPlays.chooseSource(play, "Stored credential");
                    play.waitFor(() -> play.expect(play.getByText("Credential", "label")).toBeVisible());
                    play.expect(play.getByText("Role ARN (optional)", "label")).toBeVisible();
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.click(save);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE)
                                    .withJsonBodyContaining("{\"identity\": {\"source\": \"CREDENTIAL\"}}")
                                    .toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                // Choosing the settings' own credentials saves no identity
                .story("SettingsDropIdentity", context -> render(context, PROFILE_DOC, false))
                .withPlay(play -> {
                    final Query save = play.findByRole("button", "Save");
                    play.waitFor(() -> play.expect(AwsIdentityPlays.source(play)).toHaveValue("AWS profile"));
                    AwsIdentityPlays.chooseSource(play, "Credentials in the S3 client settings below");
                    play.waitFor(() -> play.expect(play.getByText("Role ARN (optional)", "label"))
                            .not().toBeVisible());
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.click(save);
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.put(UPDATE)
                                    .withBody("no identity", body -> !AwsIdentityPlays.hasValue(body, "identity"))
                                    .toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                // The settings are checked with the identity chosen
                .story("SettingsCheckedWithIdentity", context -> render(context, SETTINGS_DOC, false))
                .withPlay(play -> {
                    play.waitFor(() -> play.expect(AwsIdentityPlays.source(play))
                            .toHaveValue("Credentials in the S3 client settings below"));
                    AwsIdentityPlays.chooseSource(play, "No credentials (public bucket)");
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post(AwsIdentityPlays.CHECK)
                                    .withJsonBodyContaining("""
                                            {"identity": {"source": "ANONYMOUS"}, "caller": "S3",
                                             "s3ClientConfigJson": "{\\"region\\": \\"eu-west-2\\"}"}""")
                                    .toSpyMatcher()));
                    // No credentials, so no role either
                    play.expect(play.getByText("Role ARN (optional)", "label")).not().toBeVisible();
                    DocEditors.expectNoProblems(play);
                })
                // Typing in the settings checks the identity again, with the settings as typed, once
                // the typing pauses
                .story("EditingSettingsRechecks", context -> render(context, SETTINGS_DOC, false))
                .withPlay(play -> {
                    final Query save = play.findByRole("button", "Save");
                    play.waitFor(() -> play.expect(AwsIdentityPlays.source(play))
                            .toHaveValue("Credentials in the S3 client settings below"));
                    play.click(play.querySelector(".ace_content"));
                    play.waitFor(() -> play.expect(play.querySelector(".ace_text-input")).toHaveFocus());
                    play.keyboard("x");
                    play.waitFor(() -> play.expect(save).not().toHaveAttribute("aria-disabled"));
                    play.waitFor(3000, () -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post(AwsIdentityPlays.CHECK)
                                    .withBody("the settings as typed",
                                            body -> body.contains("x") && body.contains("eu-west-2"))
                                    .withJsonBodyContaining("{\"caller\": \"S3\"}")
                                    .toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                })
                .story("Download", context -> render(context, SETTINGS_DOC, false))
                .withPlay(play -> {
                    play.click(play.findByRole("button", "Download S3 Configuration"));
                    play.waitFor(() -> play.expect(play.spy(ScreenHarness.REQUEST_SPY)).toHaveBeenCalledWith(
                            RequestMatcher.post("/s3/v1/download").toSpyMatcher()));
                    DocEditors.expectNoProblems(play);
                });
    }

    private static Widget render(final StoryContext context, final String docJson, final boolean readOnly) {
        final RestFixtures fixtures = AwsIdentityPlays.routes(DocEditors.permissionRoutes(RestFixtures.builder()))
                .get(UPDATE, RestReply.json(docJson))
                .put(UPDATE, request -> RestReply.json(request.getBody()))
                .post("/s3/v1/download", RestReply.json(DOWNLOAD_REPLY))
                .build();
        final S3ConfigResource resource = GWT.create(S3ConfigResource.class);
        return DocEditors.render(context, fixtures, readOnly, (harness, injector) -> DocEditors.open(harness,
                DOC_REF,
                injector.getS3ConfigEditor(),
                DocResource.of(
                        restFactory -> restFactory.create(resource).method(res -> res.fetch(DOC_REF.getUuid())),
                        (restFactory, doc) -> restFactory.create(resource)
                                .method(res -> res.update(doc.getUuid(), doc)))));
    }
}
