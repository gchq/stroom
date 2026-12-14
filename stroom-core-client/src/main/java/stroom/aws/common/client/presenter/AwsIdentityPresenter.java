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

import stroom.aws.common.client.presenter.AwsIdentityPresenter.AwsIdentityView;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentityCheck;
import stroom.aws.common.shared.AwsIdentityCheckRequest;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.common.shared.AwsResource;
import stroom.credentials.client.presenter.CredentialChoice;
import stroom.credentials.client.presenter.CredentialClient;
import stroom.credentials.client.presenter.CredentialListModel;
import stroom.credentials.shared.Credential;
import stroom.credentials.shared.CredentialType;
import stroom.dispatch.client.RestFactory;
import stroom.item.client.SelectionBox;
import stroom.util.shared.NullSafe;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.Timer;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.HasUiHandlers;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/// Edits an AWS identity: where its base identity comes from, the credential or profile that goes
/// with it, and an optional role to assume. Every screen that calls AWS uses it.
///
/// It asks the server whether the administrator's `aws` configuration allows the identity, and
/// shows any problem in a warning that never blocks a save, as the configuration is checked again
/// on every AWS call. Choices the configuration refuses are still listed, marked in their names,
/// so a user can see what exists and why it is refused.
public class AwsIdentityPresenter
        extends MyPresenterWidget<AwsIdentityView>
        implements AwsIdentityUiHandlers {

    private static final AwsResource AWS_RESOURCE = GWT.create(AwsResource.class);
    // How long typing in the S3 client settings must pause before the identity is checked again.
    private static final int RECHECK_DELAY_MS = 500;

    private final RestFactory restFactory;
    private final CredentialChoice credentialChoice = new CredentialChoice();
    private final Timer recheckTimer = new Timer() {
        @Override
        public void run() {
            check();
        }
    };

    private AwsCaller caller = AwsCaller.ATHENA;
    private AwsIdentityCheck check;
    // Counts checks, so a reply that arrives after a later check was sent is ignored.
    private int checkCount;
    // The text fields as last seen, so keys that change nothing, such as Tab or Ctrl+C, do not mark
    // the document changed.
    private String lastRoleArn;
    private String lastExternalId;
    private String lastProfileName;
    private Runnable changeHandler = () -> {
    };
    // Gives the S3 client settings JSON on screens that have one, or null.
    private Supplier<String> s3ClientConfigJsonSupplier;

    /// @param eventBus         The event bus.
    /// @param view             The view.
    /// @param restFactory      Calls the server.
    /// @param credentialClient Looks up credentials.
    @Inject
    public AwsIdentityPresenter(final EventBus eventBus,
                                final AwsIdentityView view,
                                final RestFactory restFactory,
                                final CredentialClient credentialClient) {
        super(eventBus, view);
        this.restFactory = restFactory;

        final CredentialListModel model = new CredentialListModel(
                eventBus, credentialClient, Set.of(CredentialType.AWS_KEY));
        model.setTaskMonitorFactory(this);
        view.getCredentialBox().setModel(model);
        view.getSourceBox().setDisplayValueFunction(source -> sourceName(source, check, caller));
        view.getProfileBox().setDisplayValueFunction(profile -> profileName(profile, check));
        setSources();

        registerHandler(view.getSourceBox().addValueChangeHandler(event -> {
            showFields();
            changed();
        }));
        registerHandler(view.getProfileBox().addValueChangeHandler(event -> changed()));
        registerHandler(view.getCredentialBox().addValueChangeHandler(event -> {
            credentialChoice.pick(event.getValue());
            view.setCredentialNote(null);
            changed();
        }));
        view.setUiHandlers(this);
    }

    /// Says which kind of feature the identity is for. Only S3 may use no credentials. An S3 volume
    /// may use any profile, defined on the nodes that do its work rather than the one checking it,
    /// so its profile name is typed rather than chosen from a list.
    ///
    /// @param caller The kind of feature.
    public void setCaller(final AwsCaller caller) {
        this.caller = Objects.requireNonNull(caller);
        setSources();
        showFields();
    }

    /// For screens that also edit S3 client settings: the check then covers the settings too, and
    /// the source list offers [AwsIdentityChoice#S3_SETTINGS], no identity, so the older
    /// `credentials` and `assumeRole` in the settings are used. A document with no identity shows
    /// that choice. Call it before [#read].
    ///
    /// @param s3ClientConfigJsonSupplier Gives the settings as JSON, as entered.
    public void setS3ClientConfigJsonSupplier(final Supplier<String> s3ClientConfigJsonSupplier) {
        this.s3ClientConfigJsonSupplier = s3ClientConfigJsonSupplier;
        setSources();
    }

    /// Checks the identity again, for example after the S3 client settings beside it change.
    public void recheck() {
        check();
    }

    /// Checks the identity again once typing in the S3 client settings beside it pauses. Each call
    /// puts the check off again.
    public void scheduleRecheck() {
        recheckTimer.schedule(RECHECK_DELAY_MS);
    }

    @Override
    protected void onUnbind() {
        recheckTimer.cancel();
        super.onUnbind();
    }

    /// @param changeHandler Called whenever the user changes the identity.
    public void setChangeHandler(final Runnable changeHandler) {
        this.changeHandler = Objects.requireNonNull(changeHandler);
    }

    /// Shows an identity and checks it. A document with no identity shows Stored credential with
    /// no credential chosen, or, on screens with S3 client settings, the choice to use those.
    ///
    /// @param identity The document's identity, or `null` for none.
    public void read(final AwsIdentity identity) {
        final AwsIdentitySource source = NullSafe.get(identity, AwsIdentity::getSource);
        final AwsIdentityChoice choice;
        if (source != null) {
            choice = AwsIdentityChoice.of(source);
        } else if (hasS3Settings()) {
            choice = AwsIdentityChoice.S3_SETTINGS;
        } else {
            choice = AwsIdentityChoice.CREDENTIAL;
        }
        final AwsIdentityView view = getView();
        view.getSourceBox().setValue(choice);
        final String profileName = NullSafe.get(identity, AwsIdentity::getProfileName);
        setProfiles(profileName);
        view.setProfileName(profileName);
        view.setRoleArn(NullSafe.get(identity, AwsIdentity::getRoleArn));
        view.setExternalId(NullSafe.get(identity, AwsIdentity::getExternalId));
        lastProfileName = view.getProfileName();
        lastRoleArn = view.getRoleArn();
        lastExternalId = view.getExternalId();
        showCredential(NullSafe.get(identity, AwsIdentity::getCredentialName));
        showFields();
        check();
    }

    /// Builds the identity to save, as shown: fields hidden for the chosen source are left out. A
    /// document that had no identity shows Stored credential with none chosen, and saves that, so
    /// its queries are refused with the same message as the screen shows. With S3 client settings,
    /// choosing to use them saves no identity.
    ///
    /// @return The identity to save, or `null` for none.
    public AwsIdentity write() {
        return hasS3Settings() && getView().getSourceBox().getValue() == AwsIdentityChoice.S3_SETTINGS
                ? null
                : entered();
    }

    /// @param readOnly Whether the fields may be changed. The warning shows either way.
    public void setReadOnly(final boolean readOnly) {
        getView().setEnabled(!readOnly);
    }

    @Override
    public void onTextEdit() {
        showFields();
        markChangedIfTextDiffers();
    }

    @Override
    public void onTextChange() {
        showFields();
        // Text pasted with the mouse, dropped in or filled by the browser fires no key event.
        markChangedIfTextDiffers();
        check();
    }

    // Marks the document changed only when the text really differs, so Tab or Ctrl+C do not.
    private void markChangedIfTextDiffers() {
        final String profileName = getView().getProfileName();
        final String roleArn = getView().getRoleArn();
        final String externalId = getView().getExternalId();
        if (!Objects.equals(profileName, lastProfileName)
            || !Objects.equals(roleArn, lastRoleArn)
            || !Objects.equals(externalId, lastExternalId)) {
            lastProfileName = profileName;
            lastRoleArn = roleArn;
            lastExternalId = externalId;
            changeHandler.run();
        }
    }

    private boolean isProfileTyped() {
        return caller == AwsCaller.S3_VOLUME;
    }

    private void changed() {
        changeHandler.run();
        check();
    }

    private boolean hasS3Settings() {
        return s3ClientConfigJsonSupplier != null;
    }

    private AwsIdentity entered() {
        final AwsIdentityView view = getView();
        return build(
                NullSafe.get(view.getSourceBox().getValue(), AwsIdentityChoice::getSource),
                credentialChoice.getName(),
                isProfileTyped()
                        ? view.getProfileName()
                        : view.getProfileBox().getValue(),
                view.getRoleArn(),
                view.getExternalId());
    }

    private void setSources() {
        final SelectionBox<AwsIdentityChoice> sourceBox = getView().getSourceBox();
        final AwsIdentityChoice choice = sourceBox.getValue();
        sourceBox.clear();
        sourceBox.addItems(sources(caller, hasS3Settings()));
        sourceBox.setValue(choice);
    }

    private void setProfiles(final String current) {
        final SelectionBox<String> profileBox = getView().getProfileBox();
        profileBox.clear();
        profileBox.addItems(profileItems(check, current));
        profileBox.setValue(current);
    }

    private void showFields() {
        final AwsIdentityView view = getView();
        final AwsIdentityChoice choice = view.getSourceBox().getValue();
        // The settings' own role settings are used with their credentials.
        final boolean roleShown = choice != AwsIdentityChoice.ANONYMOUS && choice != AwsIdentityChoice.S3_SETTINGS;
        view.setCredentialVisible(choice == AwsIdentityChoice.CREDENTIAL);
        view.setProfileVisible(choice == AwsIdentityChoice.PROFILE && !isProfileTyped());
        view.setProfileNameVisible(choice == AwsIdentityChoice.PROFILE && isProfileTyped());
        view.setRoleArnVisible(roleShown);
        view.setExternalIdVisible(roleShown && !NullSafe.isBlankString(view.getRoleArn()));
    }

    // Shows the document's credential, once looked up. If it can't be shown, as it is gone or the
    // user may not use it, a note says so and the document keeps it.
    private void showCredential(final String credentialName) {
        final AwsIdentityView view = getView();
        credentialChoice.reset(credentialName);
        view.getCredentialBox().setValue(null);
        view.setCredentialNote(null);
        if (!NullSafe.isBlankString(credentialName)) {
            restFactory
                    .create(CredentialClient.CREDENTIALS_RESOURCE)
                    .method(res -> res.getCredentialByName(credentialName))
                    .onSuccess(credential -> {
                        // The user may have picked another while the lookup ran, or the identity may
                        // have been read again.
                        if (credentialChoice.awaits(credentialName)) {
                            if (credential == null) {
                                view.setCredentialNote(credentialChoice.unresolvedNote());
                            } else {
                                view.getCredentialBox().setValue(credential);
                            }
                        }
                    })
                    .onFailure(error -> {
                        if (credentialChoice.awaits(credentialName)) {
                            view.setCredentialNote(credentialChoice.unresolvedNote());
                        }
                    })
                    .taskMonitorFactory(this)
                    .exec();
        }
    }

    private void check() {
        final int count = ++checkCount;
        final AwsIdentityCheckRequest request = s3ClientConfigJsonSupplier == null
                ? new AwsIdentityCheckRequest(entered(), caller)
                // The identity as it would be saved, which is none if nothing is chosen, so the
                // settings' own credentials are checked.
                : new AwsIdentityCheckRequest(write(), caller, s3ClientConfigJsonSupplier.get());
        restFactory
                .create(AWS_RESOURCE)
                .method(res -> res.checkIdentity(request))
                .onSuccess(result -> {
                    if (count == checkCount) {
                        showCheck(result);
                    }
                })
                .onFailure(error -> {
                    if (count == checkCount) {
                        getView().setWarning("Unable to check the AWS identity: " + error.getMessage());
                    }
                })
                .taskMonitorFactory(this)
                .exec();
    }

    private void showCheck(final AwsIdentityCheck result) {
        check = result;
        final AwsIdentityView view = getView();
        // The lists work out each item's name when it is added, so add the items again to mark
        // those the configuration refuses.
        setSources();
        setProfiles(view.getProfileBox().getValue());
        view.setWarning(warning(result));
    }

    /// The identity sources a feature may choose from. All are listed, even those the
    /// configuration refuses, but only S3 may use no credentials, and only screens with S3 client
    /// settings may use those instead.
    ///
    /// @param caller     The kind of feature.
    /// @param s3Settings Whether the screen also edits S3 client settings.
    /// @return The choices, in the order shown.
    static List<AwsIdentityChoice> sources(final AwsCaller caller, final boolean s3Settings) {
        final List<AwsIdentityChoice> sources = new ArrayList<>();
        if (s3Settings) {
            sources.add(AwsIdentityChoice.S3_SETTINGS);
        }
        sources.add(AwsIdentityChoice.CREDENTIAL);
        sources.add(AwsIdentityChoice.PROFILE);
        sources.add(AwsIdentityChoice.DEFAULT);
        if (caller != AwsCaller.ATHENA) {
            sources.add(AwsIdentityChoice.ANONYMOUS);
        }
        return sources;
    }

    /// The name of a source, marked when the configuration refuses it.
    ///
    /// @param choice The source.
    /// @param check  The last check, or `null` before the first one returns.
    /// @param caller The kind of feature. An S3 volume may use any profile, so none are listed.
    /// @return The name to show.
    static String sourceName(final AwsIdentityChoice choice, final AwsIdentityCheck check, final AwsCaller caller) {
        if (choice == null) {
            return "";
        }
        if (check != null
            && choice == AwsIdentityChoice.PROFILE
            && caller != AwsCaller.S3_VOLUME
            && check.getProfiles().isEmpty()) {
            return choice.getDisplayValue() + " (none allowed)";
        }
        if (check != null && choice == AwsIdentityChoice.DEFAULT && !check.isDefaultAllowed()) {
            return choice.getDisplayValue() + " (turned off)";
        }
        return choice.getDisplayValue();
    }

    /// The name of a profile, marked when the configuration does not allow it.
    ///
    /// @param profile The profile name.
    /// @param check   The last check, or `null` before the first one returns.
    /// @return The name to show.
    static String profileName(final String profile, final AwsIdentityCheck check) {
        if (profile == null) {
            return "";
        }
        return check != null && !check.getProfiles().contains(profile)
                ? profile + " (not allowed)"
                : profile;
    }

    /// The profiles to list: those the configuration allows, and the current one even if it is
    /// not allowed, so a save never changes it silently.
    ///
    /// @param check   The last check, or `null` before the first one returns.
    /// @param current The profile chosen, or `null`.
    /// @return The profiles, in the order shown.
    static List<String> profileItems(final AwsIdentityCheck check, final String current) {
        final List<String> profiles = new ArrayList<>();
        if (check != null) {
            profiles.addAll(check.getProfiles());
        }
        if (!NullSafe.isBlankString(current) && !profiles.contains(current)) {
            profiles.add(current);
        }
        return profiles;
    }

    /// Builds an identity from the fields as entered, leaving out those hidden for the source:
    /// the credential for a source that is not a stored credential, the profile for one that is
    /// not a profile, the role for no credentials, and the external ID without a role.
    ///
    /// @param source         The source chosen, or `null`.
    /// @param credentialName The credential chosen, or `null`.
    /// @param profileName    The profile chosen, or `null`.
    /// @param roleArn        The role ARN as entered.
    /// @param externalId     The external ID as entered.
    /// @return The identity.
    static AwsIdentity build(final AwsIdentitySource source,
                             final String credentialName,
                             final String profileName,
                             final String roleArn,
                             final String externalId) {
        final String role = source == AwsIdentitySource.ANONYMOUS
                ? null
                : trimToNull(roleArn);
        return AwsIdentity.builder()
                .source(source)
                .credentialName(source == AwsIdentitySource.CREDENTIAL
                        ? trimToNull(credentialName)
                        : null)
                .profileName(source == AwsIdentitySource.PROFILE
                        ? trimToNull(profileName)
                        : null)
                .roleArn(role)
                .externalId(role == null
                        ? null
                        : trimToNull(externalId))
                .build();
    }

    /// The warning for a check: its problems, or `null` if there are none.
    ///
    /// @param check The check.
    /// @return The warning, or `null`.
    static String warning(final AwsIdentityCheck check) {
        return check == null || check.getProblems().isEmpty()
                ? null
                : String.join(" ", check.getProblems());
    }

    private static String trimToNull(final String text) {
        return NullSafe.isBlankString(text)
                ? null
                : text.trim();
    }


    // --------------------------------------------------------------------------------


    /// The view of an AWS identity.
    public interface AwsIdentityView extends View, HasUiHandlers<AwsIdentityUiHandlers> {

        /// @return The choice of identity source.
        SelectionBox<AwsIdentityChoice> getSourceBox();

        /// @return The picker of the AWS access key credential.
        SelectionBox<Credential> getCredentialBox();

        /// @return The choice of AWS profile.
        SelectionBox<String> getProfileBox();

        /// @return The role ARN as entered.
        String getRoleArn();

        /// @param roleArn The role ARN to show, or `null`.
        void setRoleArn(String roleArn);

        /// @return The external ID as entered.
        String getExternalId();

        /// @param externalId The external ID to show, or `null`.
        void setExternalId(String externalId);

        /// @param visible Whether the credential picker shows.
        void setCredentialVisible(boolean visible);

        /// @param visible Whether the profile choice shows.
        void setProfileVisible(boolean visible);

        /// @return The profile name as typed, where any profile may be used.
        String getProfileName();

        /// @param profileName The profile name to show in the typed field, or `null`.
        void setProfileName(String profileName);

        /// @param visible Whether the typed profile name shows, in place of the choice.
        void setProfileNameVisible(boolean visible);

        /// @param visible Whether the role ARN shows.
        void setRoleArnVisible(boolean visible);

        /// @param visible Whether the external ID shows.
        void setExternalIdVisible(boolean visible);

        /// Shows or hides a note about the credential.
        ///
        /// @param note The note, or `null` to hide it.
        void setCredentialNote(String note);

        /// Shows or hides the warning of what stops the identity being used.
        ///
        /// @param warning The warning, or `null` to hide it.
        void setWarning(String warning);

        /// @param enabled Whether the fields may be changed.
        void setEnabled(boolean enabled);
    }
}
