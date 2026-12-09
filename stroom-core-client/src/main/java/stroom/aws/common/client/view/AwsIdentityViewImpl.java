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

package stroom.aws.common.client.view;

import stroom.aws.common.client.presenter.AwsIdentityChoice;
import stroom.aws.common.client.presenter.AwsIdentityPresenter.AwsIdentityView;
import stroom.aws.common.client.presenter.AwsIdentityUiHandlers;
import stroom.credentials.shared.Credential;
import stroom.item.client.SelectionBox;
import stroom.widget.form.client.DescriptionHTML;
import stroom.widget.form.client.FormGroup;

import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.TextBox;
import com.google.gwt.user.client.ui.Widget;
import com.google.inject.Inject;
import com.gwtplatform.mvp.client.ViewWithUiHandlers;

/// The fields of an AWS identity: its source, the credential or profile that goes with it, an
/// optional role and external ID, and a warning of what stops it being used.
public class AwsIdentityViewImpl
        extends ViewWithUiHandlers<AwsIdentityUiHandlers>
        implements AwsIdentityView {

    private final Widget widget;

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

    /// @param binder Binds the UiBinder template.
    @Inject
    public AwsIdentityViewImpl(final Binder binder) {
        widget = binder.createAndBindUi(this);
        setCredentialNote(null);
        setWarning(null);

        profileName.addKeyUpHandler(event -> onTextEdit());
        profileName.addValueChangeHandler(event -> onTextChange());
        roleArn.addKeyUpHandler(event -> onTextEdit());
        externalId.addKeyUpHandler(event -> onTextEdit());
        roleArn.addValueChangeHandler(event -> onTextChange());
        externalId.addValueChangeHandler(event -> onTextChange());
    }

    @Override
    public Widget asWidget() {
        return widget;
    }

    @Override
    public SelectionBox<AwsIdentityChoice> getSourceBox() {
        return source;
    }

    @Override
    public SelectionBox<Credential> getCredentialBox() {
        return credential;
    }

    @Override
    public SelectionBox<String> getProfileBox() {
        return profile;
    }

    @Override
    public String getProfileName() {
        return profileName.getValue();
    }

    @Override
    public void setProfileName(final String profileName) {
        this.profileName.setValue(profileName);
    }

    @Override
    public void setProfileNameVisible(final boolean visible) {
        profileNameGroup.setVisible(visible);
    }

    @Override
    public String getRoleArn() {
        return roleArn.getValue();
    }

    @Override
    public void setRoleArn(final String roleArn) {
        this.roleArn.setValue(roleArn);
    }

    @Override
    public String getExternalId() {
        return externalId.getValue();
    }

    @Override
    public void setExternalId(final String externalId) {
        this.externalId.setValue(externalId);
    }

    @Override
    public void setCredentialVisible(final boolean visible) {
        credentialGroup.setVisible(visible);
    }

    @Override
    public void setProfileVisible(final boolean visible) {
        profileGroup.setVisible(visible);
    }

    @Override
    public void setRoleArnVisible(final boolean visible) {
        roleArnGroup.setVisible(visible);
    }

    @Override
    public void setExternalIdVisible(final boolean visible) {
        externalIdGroup.setVisible(visible);
    }

    @Override
    public void setCredentialNote(final String note) {
        showNote(credentialNote, note);
    }

    @Override
    public void setWarning(final String warning) {
        showNote(this.warning, warning);
    }

    @Override
    public void setEnabled(final boolean enabled) {
        source.setEnabled(enabled);
        credential.setEnabled(enabled);
        profile.setEnabled(enabled);
        profileName.setEnabled(enabled);
        roleArn.setEnabled(enabled);
        externalId.setEnabled(enabled);
    }

    private void onTextEdit() {
        if (getUiHandlers() != null) {
            getUiHandlers().onTextEdit();
        }
    }

    private void onTextChange() {
        if (getUiHandlers() != null) {
            getUiHandlers().onTextChange();
        }
    }

    private static void showNote(final DescriptionHTML noteWidget, final String note) {
        noteWidget.setText(note);
        noteWidget.setVisible(note != null);
    }


    // --------------------------------------------------------------------------------


    /// Binds the UiBinder template.
    public interface Binder extends UiBinder<Widget, AwsIdentityViewImpl> {

    }
}
