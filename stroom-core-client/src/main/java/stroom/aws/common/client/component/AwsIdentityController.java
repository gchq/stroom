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
import stroom.aws.common.shared.AwsIdentityCheckRequest;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.common.shared.AwsResource;
import stroom.credentials.client.CredentialClient;
import stroom.credentials.client.model.CredentialChoice;
import stroom.credentials.client.model.CredentialListModel;
import stroom.credentials.shared.CredentialType;
import stroom.dispatch.client.RestFactory;
import stroom.util.shared.NullSafe;
import stroom.widget.component.client.Contexts;
import stroom.widget.component.client.Controller;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.Timer;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/// Edits an AWS identity ([AwsIdentityForm]): where its base identity comes from, the credential or
/// profile that goes with it, and an optional role to assume. Every screen that calls AWS uses it,
/// declaring the form in its template and attaching this to it ([#attach(AwsIdentityForm)]).
///
/// It asks the server whether the administrator's `aws` configuration allows the identity, and
/// shows any problem in a warning that never blocks a save, as the configuration is checked again
/// on every AWS call. Choices the configuration refuses are still listed, marked in their names,
/// so a user can see what exists and why it is refused.
public class AwsIdentityController extends Controller {

    private static final AwsResource AWS_RESOURCE = GWT.create(AwsResource.class);
    // How long typing in the S3 client settings must pause before the identity is checked again
    private static final int RECHECK_DELAY_MS = 500;

    private final RestFactory restFactory;
    private final CredentialClient credentialClient;
    private final CredentialChoice credentialChoice = new CredentialChoice();
    private final Timer recheckTimer = new Timer() {
        @Override
        public void run() {
            check();
        }
    };

    private AwsIdentityForm view;
    private AwsCaller caller = AwsCaller.ATHENA;
    private AwsIdentityCheck lastCheck;
    // Counts checks, so a reply that arrives after a later check was sent is ignored
    private int checkCount;
    // The text fields as last seen, so keys that change nothing, such as Tab or Ctrl+C, do not mark
    // the document changed
    private String lastRoleArn;
    private String lastExternalId;
    private String lastProfileName;
    private Runnable onChange = () -> {
    };
    // Gives the S3 client settings JSON on screens that have one, or null
    private Supplier<String> s3ClientConfigJsonSupplier;

    /// Made by GIN; [#attach(AwsIdentityForm)] gives it its form.
    ///
    /// @param eventBus         The application's event bus.
    /// @param restFactory      Checks the identity and looks up its credential.
    /// @param credentialClient Lists the credentials.
    @Inject
    public AwsIdentityController(final EventBus eventBus,
                                 final RestFactory restFactory,
                                 final CredentialClient credentialClient) {
        super(eventBus);
        this.restFactory = restFactory;
        this.credentialClient = credentialClient;
        onDispose(recheckTimer::cancel);
    }

    /// Attaches this to a form, e.g. one a template declares.
    ///
    /// @param view The form.
    /// @return This, for its owner to keep.
    public AwsIdentityController attach(final AwsIdentityForm view) {
        this.view = Objects.requireNonNull(view, "view");
        initWidget(view);

        final CredentialListModel model = new CredentialListModel(
                getEventBus(), credentialClient, Set.of(CredentialType.AWS_KEY));
        model.setTaskMonitorFactory(taskMonitor());
        view.setCredentialModel(model);
        setSources();
        showFields();

        view.setOnSourceChange(choice -> {
            showFields();
            changed();
        });
        view.setOnProfileChange(profile -> changed());
        view.setOnCredentialChange(credential -> {
            credentialChoice.pick(credential);
            view.setCredentialNote(null);
            changed();
        });
        view.setOnTextEdit(() -> {
            showFields();
            markChangedIfTextDiffers();
        });
        view.setOnTextChange(() -> {
            showFields();
            // Text pasted with the mouse, dropped in or filled by the browser fires no key event
            markChangedIfTextDiffers();
            check();
        });
        watch(Contexts.READ_ONLY, view::setReadOnly);
        return this;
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

    /// @param onChange Run whenever the user changes the identity.
    public void setOnChange(final Runnable onChange) {
        this.onChange = Objects.requireNonNull(onChange);
    }

    /// Checks the identity again, e.g. after the S3 client settings beside it change.
    public void recheck() {
        check();
    }

    /// Checks the identity again once typing in the S3 client settings beside it pauses. Each call
    /// puts the check off again.
    public void scheduleRecheck() {
        recheckTimer.schedule(RECHECK_DELAY_MS);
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
        view.setSource(choice);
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
        return hasS3Settings() && view.getSource() == AwsIdentityChoice.S3_SETTINGS
                ? null
                : entered();
    }

    // Marks the document changed only when the text really differs, so Tab or Ctrl+C do not
    private void markChangedIfTextDiffers() {
        final String profileName = view.getProfileName();
        final String roleArn = view.getRoleArn();
        final String externalId = view.getExternalId();
        if (!Objects.equals(profileName, lastProfileName)
            || !Objects.equals(roleArn, lastRoleArn)
            || !Objects.equals(externalId, lastExternalId)) {
            lastProfileName = profileName;
            lastRoleArn = roleArn;
            lastExternalId = externalId;
            onChange.run();
        }
    }

    private boolean isProfileTyped() {
        return caller == AwsCaller.S3_VOLUME;
    }

    private void changed() {
        onChange.run();
        check();
    }

    private boolean hasS3Settings() {
        return s3ClientConfigJsonSupplier != null;
    }

    private AwsIdentity entered() {
        return build(
                NullSafe.get(view.getSource(), AwsIdentityChoice::getSource),
                credentialChoice.getName(),
                isProfileTyped()
                        ? view.getProfileName()
                        : view.getProfile(),
                view.getRoleArn(),
                view.getExternalId());
    }

    private void setSources() {
        if (view != null) {
            final AwsIdentityCheck check = lastCheck;
            final AwsCaller currentCaller = caller;
            view.setSources(sources(caller, hasS3Settings()),
                    choice -> sourceName(choice, check, currentCaller));
        }
    }

    private void setProfiles(final String current) {
        final AwsIdentityCheck check = lastCheck;
        view.setProfiles(profileItems(check, current), profile -> profileName(profile, check), current);
    }

    private void showFields() {
        if (view != null) {
            final AwsIdentityChoice choice = view.getSource();
            // The settings' own role settings are used with their credentials
            final boolean roleShown = choice != AwsIdentityChoice.ANONYMOUS
                                      && choice != AwsIdentityChoice.S3_SETTINGS;
            view.showFields(
                    choice == AwsIdentityChoice.CREDENTIAL,
                    choice == AwsIdentityChoice.PROFILE && !isProfileTyped(),
                    choice == AwsIdentityChoice.PROFILE && isProfileTyped(),
                    roleShown,
                    roleShown && !NullSafe.isBlankString(view.getRoleArn()));
        }
    }

    // Shows the document's credential, once looked up. If it can't be shown, as it is gone or the
    // user may not use it, a note says so and the document keeps it
    private void showCredential(final String credentialName) {
        credentialChoice.reset(credentialName);
        view.setCredential(null);
        view.setCredentialNote(null);
        if (!NullSafe.isBlankString(credentialName)) {
            restFactory
                    .create(CredentialClient.CREDENTIALS_RESOURCE)
                    .method(res -> res.getCredentialByName(credentialName))
                    .onSuccess(credential -> {
                        // The user may have picked another while the lookup ran, or the identity may
                        // have been read again
                        if (credentialChoice.awaits(credentialName)) {
                            if (credential == null) {
                                view.setCredentialNote(credentialChoice.unresolvedNote());
                            } else {
                                view.setCredential(credential);
                            }
                        }
                    })
                    .onFailure(error -> {
                        if (credentialChoice.awaits(credentialName)) {
                            view.setCredentialNote(credentialChoice.unresolvedNote());
                        }
                    })
                    .owner(this)
                    .taskMonitorFactory(taskMonitor())
                    .exec();
        }
    }

    private void check() {
        final int count = ++checkCount;
        final AwsIdentityCheckRequest request = s3ClientConfigJsonSupplier == null
                ? new AwsIdentityCheckRequest(entered(), caller)
                // The identity as it would be saved, which is none if nothing is chosen, so the
                // settings' own credentials are checked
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
                        view.setWarning("Unable to check the AWS identity: " + error.getMessage());
                    }
                })
                .owner(this)
                .taskMonitorFactory(taskMonitor())
                .exec();
    }

    private void showCheck(final AwsIdentityCheck result) {
        lastCheck = result;
        // The lists work out each item's name when it is added, so add the items again to mark
        // those the configuration refuses
        setSources();
        setProfiles(view.getProfile());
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
}
