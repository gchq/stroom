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
import stroom.credentials.shared.Credential;
import stroom.widget.component.client.Component;
import stroom.widget.form.client.DescriptionHTML;
import stroom.widget.form.client.FormGroup;
import stroom.widget.form.client.TextBox;
import stroom.widget.selection.client.SelectionBox;
import stroom.widget.selection.client.SelectionListModel;
import stroom.widget.selection.client.SimpleSelectionItemWrapper;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Widget;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/// An AWS identity ([AwsIdentityController]): where it comes from (a stored credential, an AWS
/// profile, Stroom's default identity, no credentials, or the S3 client settings beside it), the
/// credential or profile that goes with it, and an optional role to assume, under a warning of
/// what stops it being used. Only the fields the chosen source needs are shown.
public class AwsIdentityForm extends Component {

    private static final Binder BINDER = GWT.create(Binder.class);

    @UiField
    DescriptionHTML warning;
    @UiField
    SelectionBox<AwsIdentityChoice> source;
    @UiField
    FormGroup credentialGroup;
    @UiField
    DescriptionHTML credentialNote;
    @UiField
    SelectionBox<Credential> credential;
    @UiField
    FormGroup profileGroup;
    @UiField
    SelectionBox<String> profile;
    @UiField
    FormGroup profileNameGroup;
    @UiField
    TextBox profileName;
    @UiField
    FormGroup roleArnGroup;
    @UiField
    TextBox roleArn;
    @UiField
    FormGroup externalIdGroup;
    @UiField
    TextBox externalId;

    private Runnable onTextEdit = () -> {
    };
    private Runnable onTextChange = () -> {
    };

    /// Makes the form, empty, with no warning or note.
    public AwsIdentityForm() {
        initWidget(BINDER.createAndBindUi(this));
        setCredentialNote(null);
        setWarning(null);
        for (final TextBox textBox : textBoxes()) {
            textBox.addKeyUpHandler(event -> onTextEdit.run());
            textBox.addValueChangeHandler(event -> onTextChange.run());
        }
    }

    /// @param onSourceChange Given the source the user chooses.
    public void setOnSourceChange(final Consumer<AwsIdentityChoice> onSourceChange) {
        source.setOnChange(onSourceChange);
    }

    /// @param onCredentialChange Given the credential the user picks.
    public void setOnCredentialChange(final Consumer<Credential> onCredentialChange) {
        credential.setOnChange(onCredentialChange);
    }

    /// @param onProfileChange Given the profile the user chooses.
    public void setOnProfileChange(final Consumer<String> onProfileChange) {
        profile.setOnChange(onProfileChange);
    }

    /// @param onTextEdit Run on every key in the profile name, role ARN or external ID, which may
    ///                   change nothing (e.g. Tab).
    public void setOnTextEdit(final Runnable onTextEdit) {
        this.onTextEdit = onTextEdit;
    }

    /// @param onTextChange Run when the profile name, role ARN or external ID changes as a whole,
    ///                     e.g. on leaving the field, or text pasted with the mouse.
    public void setOnTextChange(final Runnable onTextChange) {
        this.onTextChange = onTextChange;
    }

    /// @param sources      The sources to choose from, in the order shown.
    /// @param displayValue Names each source, e.g. marked when it is refused.
    public void setSources(final List<AwsIdentityChoice> sources,
                           final Function<AwsIdentityChoice, String> displayValue) {
        final AwsIdentityChoice chosen = source.getValue();
        source.setDisplayValueFunction(displayValue);
        source.clear();
        source.addItems(sources);
        source.setValue(chosen);
    }

    /// @return The source chosen, or `null`.
    public AwsIdentityChoice getSource() {
        return source.getValue();
    }

    /// @param choice The source to show.
    public void setSource(final AwsIdentityChoice choice) {
        source.setValue(choice);
    }

    /// @param model The AWS access key credentials to choose from.
    public void setCredentialModel(final SelectionListModel<Credential, SimpleSelectionItemWrapper<Credential>> model) {
        credential.setModel(model);
    }

    /// @param credential The credential to show, or `null` for none.
    public void setCredential(final Credential credential) {
        this.credential.setValue(credential);
    }

    /// @param note A note about the credential, e.g. that it can't be shown, or `null` for none.
    public void setCredentialNote(final String note) {
        showNote(credentialNote, note);
    }

    /// @param profiles     The profiles to choose from, in the order shown.
    /// @param displayValue Names each profile, e.g. marked when it is not allowed.
    /// @param chosen       The profile to show, or `null`.
    public void setProfiles(final List<String> profiles,
                            final Function<String, String> displayValue,
                            final String chosen) {
        profile.setDisplayValueFunction(displayValue);
        profile.clear();
        profile.addItems(profiles);
        profile.setValue(chosen);
    }

    /// @return The profile chosen, or `null`.
    public String getProfile() {
        return profile.getValue();
    }

    /// @return The profile name as typed, where any profile may be used.
    public String getProfileName() {
        return profileName.getValue();
    }

    /// @param profileName The profile name to show in the typed field, or `null`.
    public void setProfileName(final String profileName) {
        this.profileName.setValue(profileName);
    }

    /// @return The role ARN as entered.
    public String getRoleArn() {
        return roleArn.getValue();
    }

    /// @param roleArn The role ARN to show, or `null`.
    public void setRoleArn(final String roleArn) {
        this.roleArn.setValue(roleArn);
    }

    /// @return The external ID as entered.
    public String getExternalId() {
        return externalId.getValue();
    }

    /// @param externalId The external ID to show, or `null`.
    public void setExternalId(final String externalId) {
        this.externalId.setValue(externalId);
    }

    /// Shows only the fields the chosen source needs.
    ///
    /// @param credentialShown  Whether the credential picker shows.
    /// @param profileShown     Whether the profile choice shows.
    /// @param profileNameShown Whether the typed profile name shows, in place of the choice.
    /// @param roleArnShown     Whether the role ARN shows.
    /// @param externalIdShown  Whether the external ID shows.
    public void showFields(final boolean credentialShown,
                           final boolean profileShown,
                           final boolean profileNameShown,
                           final boolean roleArnShown,
                           final boolean externalIdShown) {
        credentialGroup.setVisible(credentialShown);
        profileGroup.setVisible(profileShown);
        profileNameGroup.setVisible(profileNameShown);
        roleArnGroup.setVisible(roleArnShown);
        externalIdGroup.setVisible(externalIdShown);
    }

    /// @param warning What stops the identity being used, or `null` to hide the warning.
    public void setWarning(final String warning) {
        showNote(this.warning, warning);
    }

    @Override
    protected void onReadOnlyChange(final boolean readOnly) {
        source.setReadOnly(readOnly);
        credential.setReadOnly(readOnly);
        profile.setReadOnly(readOnly);
        for (final TextBox textBox : textBoxes()) {
            textBox.setReadOnly(readOnly);
        }
    }

    private TextBox[] textBoxes() {
        return new TextBox[]{profileName, roleArn, externalId};
    }

    private static void showNote(final DescriptionHTML noteWidget, final String note) {
        noteWidget.setText(note);
        noteWidget.setVisible(note != null);
    }


    // --------------------------------------------------------------------------------


    interface Binder extends UiBinder<Widget, AwsIdentityForm> {

    }
}
