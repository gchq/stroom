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
import stroom.credentials.client.presenter.CredentialClient;
import stroom.credentials.shared.Credential;
import stroom.dispatch.client.RestErrorHandler;
import stroom.dispatch.client.RestFactory;
import stroom.item.client.SelectionBox;
import stroom.task.client.TaskMonitorFactory;

import com.google.gwt.event.shared.HandlerRegistration;
import com.google.gwt.junit.GWTMockUtilities;
import com.google.web.bindery.event.shared.EventBus;
import org.fusesource.restygwt.client.DirectRestService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

// The presenter's widgets only work in a browser, so its logic is tested through its static
// methods, and its behaviour through a mocked view in the nested class.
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
        assertThat(AwsIdentityPresenter.sources(AwsCaller.ATHENA, false)).containsExactly(
                AwsIdentityChoice.CREDENTIAL, AwsIdentityChoice.PROFILE, AwsIdentityChoice.DEFAULT);
        assertThat(AwsIdentityPresenter.sources(AwsCaller.S3, false)).containsExactly(
                AwsIdentityChoice.CREDENTIAL,
                AwsIdentityChoice.PROFILE,
                AwsIdentityChoice.DEFAULT,
                AwsIdentityChoice.ANONYMOUS);
    }

    @Test
    void onlyScreensWithS3SettingsMayUseThem() {
        assertThat(AwsIdentityPresenter.sources(AwsCaller.S3, true)).containsExactly(
                AwsIdentityChoice.S3_SETTINGS,
                AwsIdentityChoice.CREDENTIAL,
                AwsIdentityChoice.PROFILE,
                AwsIdentityChoice.DEFAULT,
                AwsIdentityChoice.ANONYMOUS);
    }

    @Test
    void refusedSourcesAreMarkedInTheirNames() {
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.PROFILE, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("AWS profile (none allowed)");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.DEFAULT, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Stroom's default AWS identity (turned off)");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.CREDENTIAL, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Stored credential");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.S3_SETTINGS, NOTHING_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Credentials in the S3 client settings below");

        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.PROFILE, ALL_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("AWS profile");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.DEFAULT, ALL_ALLOWED, AwsCaller.ATHENA))
                .isEqualTo("Stroom's default AWS identity");
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.DEFAULT, null, AwsCaller.ATHENA))
                .as("nothing is marked before the first check returns")
                .isEqualTo("Stroom's default AWS identity");
        assertThat(AwsIdentityPresenter.sourceName(null, null, AwsCaller.ATHENA)).isEmpty();
    }

    /// An S3 volume may use any profile, so none are listed, and it is not marked as refused.
    @Test
    void profileIsNotMarkedRefusedForAVolume() {
        assertThat(AwsIdentityPresenter.sourceName(AwsIdentityChoice.PROFILE, NOTHING_ALLOWED, AwsCaller.S3_VOLUME))
                .isEqualTo("AWS profile");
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
    void warningJoinsTheProblems() {
        assertThat(AwsIdentityPresenter.warning(new AwsIdentityCheck(true, List.of(), List.of("One.", "Two."))))
                .isEqualTo("One. Two.");
        assertThat(AwsIdentityPresenter.warning(ALL_ALLOWED)).isNull();
        assertThat(AwsIdentityPresenter.warning(null)).isNull();
    }


    // --------------------------------------------------------------------------------


    // Drives the presenter through a mocked view and a REST factory whose calls wait until the test
    // answers them.
    @Nested
    class Behaviour {

        private static final AwsIdentity PROFILE = AwsIdentity.builder()
                .source(AwsIdentitySource.PROFILE)
                .profileName("athena-readonly")
                .roleArn(ROLE)
                .externalId("stroom-prod")
                .build();

        private final List<PendingCall> pending = new ArrayList<>();
        private SelectionBox<AwsIdentityChoice> sourceBox;
        private SelectionBox<String> profileBox;
        private AwsIdentityView view;
        private String profileName;
        private String roleArn;
        private String externalId;
        private int changes;
        private AwsIdentityPresenter presenter;

        @BeforeEach
        void setUp() {
            sourceBox = box();
            profileBox = box();
            view = Mockito.mock(AwsIdentityView.class);
            Mockito.when(view.getSourceBox()).thenReturn(sourceBox);
            Mockito.when(view.getProfileBox()).thenReturn(profileBox);
            final SelectionBox<Credential> credentialBox = box();
            Mockito.when(view.getCredentialBox()).thenReturn(credentialBox);
            Mockito.when(view.getRoleArn()).thenAnswer(invocation -> roleArn);
            Mockito.doAnswer(invocation -> roleArn = invocation.getArgument(0)).when(view).setRoleArn(Mockito.any());
            Mockito.when(view.getExternalId()).thenAnswer(invocation -> externalId);
            Mockito.doAnswer(invocation -> externalId = invocation.getArgument(0))
                    .when(view).setExternalId(Mockito.any());

            presenter = new AwsIdentityPresenter(
                    Mockito.mock(EventBus.class), view, new WaitingRestFactory(), Mockito.mock(CredentialClient.class));
            presenter.setChangeHandler(() -> changes++);
        }

        @Test
        void readMarksNothingChangedAndChecksWhatIsShown() {
            presenter.read(PROFILE);

            assertThat(changes).isZero();
            assertThat(pending).hasSize(1);
            assertThat(pending.getFirst().request())
                    .isEqualTo(new AwsIdentityCheckRequest(PROFILE, AwsCaller.ATHENA));
            Mockito.verify(view).setExternalIdVisible(true);
            Mockito.verify(view).setProfileVisible(true);
        }

        @Test
        void lateReplyIsIgnored() {
            presenter.read(PROFILE);
            presenter.onTextChange();

            pending.get(0).succeed(new AwsIdentityCheck(true, List.of("athena-readonly"), List.of("Old problem.")));
            pending.get(1).succeed(new AwsIdentityCheck(true, List.of("athena-readonly"), List.of("New problem.")));

            Mockito.verify(view, Mockito.never()).setWarning("Old problem.");
            Mockito.verify(view).setWarning("New problem.");
        }

        @Test
        @SuppressWarnings("unchecked")
        void checkMarksRefusedSourcesInTheList() {
            final ArgumentCaptor<Function<AwsIdentityChoice, String>> nameFunction =
                    ArgumentCaptor.forClass(Function.class);
            Mockito.verify(sourceBox).setDisplayValueFunction(nameFunction.capture());
            presenter.read(PROFILE);
            Mockito.clearInvocations(sourceBox);

            pending.getFirst().succeed(new AwsIdentityCheck(false, List.of(), List.of()));

            // The list works out each item's name as it is added, so the items must be added again.
            Mockito.verify(sourceBox).clear();
            Mockito.verify(sourceBox).addItems(Mockito.<List<AwsIdentityChoice>>any());
            assertThat(nameFunction.getValue().apply(AwsIdentityChoice.DEFAULT))
                    .isEqualTo("Stroom's default AWS identity (turned off)");
            assertThat(sourceBox.getValue()).isEqualTo(AwsIdentityChoice.PROFILE);
            Mockito.verify(profileBox, Mockito.atLeastOnce()).addItems(List.of("athena-readonly"));
        }

        /// A volume's profile is typed, as it need only be defined on the nodes that do its work.
        @Test
        void volumeProfileIsTyped() {
            Mockito.when(view.getProfileName()).thenAnswer(invocation -> profileName);
            Mockito.doAnswer(invocation -> profileName = invocation.getArgument(0))
                    .when(view).setProfileName(Mockito.any());
            presenter.setCaller(AwsCaller.S3_VOLUME);
            presenter.read(PROFILE);
            Mockito.verify(view, Mockito.atLeastOnce()).setProfileNameVisible(true);
            Mockito.verify(view, Mockito.never()).setProfileVisible(true);

            profileName = "s3-store";
            presenter.onTextEdit();

            assertThat(changes).isEqualTo(1);
            assertThat(presenter.write()).isEqualTo(PROFILE.copy().profileName("s3-store").build());
        }

        @Test
        void keysThatChangeNothingDoNotMarkTheDocumentChanged() {
            presenter.read(PROFILE);

            // Tab into the field, or Ctrl+C in it.
            presenter.onTextEdit();
            assertThat(changes).isZero();

            roleArn = ROLE + "2";
            presenter.onTextEdit();
            assertThat(changes).isEqualTo(1);
        }

        @Test
        void textEnteredWithoutKeysMarksTheDocumentChangedWhenTheFieldIsLeft() {
            presenter.read(PROFILE);

            // Pasted with the mouse, so no key event.
            externalId = "other";
            presenter.onTextChange();
            assertThat(changes).isEqualTo(1);

            // Leaving the field again with nothing changed.
            presenter.onTextChange();
            assertThat(changes).isEqualTo(1);
        }

        @Test
        void writeDropsFieldsHiddenForTheChosenSource() {
            presenter.read(PROFILE);
            sourceBox.setValue(AwsIdentityChoice.DEFAULT);
            roleArn = " ";

            final AwsIdentity written = presenter.write();

            assertThat(written).isEqualTo(AwsIdentity.builder()
                    .source(AwsIdentitySource.DEFAULT)
                    .build());
        }

        /// A new Athena document saves what it shows, Stored credential with none chosen, so a
        /// query is refused with the same message as the screen shows.
        @Test
        void documentWithoutAnIdentitySavesWhatItShows() {
            presenter.read(null);

            assertThat(sourceBox.getValue()).isEqualTo(AwsIdentityChoice.CREDENTIAL);
            assertThat(presenter.write()).isEqualTo(AwsIdentity.builder()
                    .source(AwsIdentitySource.CREDENTIAL)
                    .build());
            assertThat(pending.getFirst().request().getIdentity()).isEqualTo(AwsIdentity.builder()
                    .source(AwsIdentitySource.CREDENTIAL)
                    .build());
        }

        @Test
        void s3ListsNoCredentials() {
            presenter.setCaller(AwsCaller.S3);

            Mockito.verify(sourceBox).addItems(List.of(
                    AwsIdentityChoice.CREDENTIAL,
                    AwsIdentityChoice.PROFILE,
                    AwsIdentityChoice.DEFAULT,
                    AwsIdentityChoice.ANONYMOUS));
        }

        /// With S3 client settings, a document with no identity shows that its settings are used,
        /// and is checked as having none, so the settings' own credentials are checked.
        @Test
        void s3DocumentWithoutAnIdentityShowsItsSettingsAreUsed() {
            presenter.setCaller(AwsCaller.S3);
            presenter.setS3ClientConfigJsonSupplier(() -> "{\"region\": \"eu-west-2\"}");
            Mockito.clearInvocations(view);

            presenter.read(null);

            assertThat(sourceBox.getValue()).isEqualTo(AwsIdentityChoice.S3_SETTINGS);
            Mockito.verify(view).setCredentialVisible(false);
            Mockito.verify(view).setRoleArnVisible(false);
            assertThat(presenter.write()).isNull();
            assertThat(pending.getFirst().request())
                    .isEqualTo(new AwsIdentityCheckRequest(null, AwsCaller.S3, "{\"region\": \"eu-west-2\"}"));
            Mockito.verify(sourceBox, Mockito.atLeastOnce()).addItems(List.of(
                    AwsIdentityChoice.S3_SETTINGS,
                    AwsIdentityChoice.CREDENTIAL,
                    AwsIdentityChoice.PROFILE,
                    AwsIdentityChoice.DEFAULT,
                    AwsIdentityChoice.ANONYMOUS));
        }

        /// Choosing Stored credential with S3 settings saves it, even with none picked yet, so the
        /// warning asks for one rather than the settings being used silently.
        @Test
        void s3StoredCredentialChosenWithNonePickedIsSaved() {
            presenter.setCaller(AwsCaller.S3);
            presenter.setS3ClientConfigJsonSupplier(() -> "{}");
            presenter.read(null);

            sourceBox.setValue(AwsIdentityChoice.CREDENTIAL);

            assertThat(presenter.write()).isEqualTo(AwsIdentity.builder()
                    .source(AwsIdentitySource.CREDENTIAL)
                    .build());
        }

        @Test
        void s3ChoosingTheSettingsDropsTheIdentity() {
            presenter.setCaller(AwsCaller.S3);
            presenter.setS3ClientConfigJsonSupplier(() -> "{}");
            presenter.read(PROFILE);
            assertThat(sourceBox.getValue()).isEqualTo(AwsIdentityChoice.PROFILE);

            sourceBox.setValue(AwsIdentityChoice.S3_SETTINGS);

            assertThat(presenter.write()).isNull();
        }

        @Test
        void s3SettingsAreSentWithTheChosenIdentity() {
            presenter.setCaller(AwsCaller.S3);
            presenter.setS3ClientConfigJsonSupplier(() -> "{}");
            presenter.read(null);
            sourceBox.setValue(AwsIdentityChoice.ANONYMOUS);

            presenter.recheck();

            assertThat(pending.getLast().request()).isEqualTo(new AwsIdentityCheckRequest(
                    AwsIdentity.builder().source(AwsIdentitySource.ANONYMOUS).build(), AwsCaller.S3, "{}"));
        }

        @Test
        void readOnlyDisablesTheFields() {
            presenter.setReadOnly(true);

            Mockito.verify(view).setEnabled(false);
        }

        // A selection box that keeps the value set on it, as the real one does without firing events.
        @SuppressWarnings("unchecked")
        private static <T> SelectionBox<T> box() {
            final SelectionBox<T> box = Mockito.mock(SelectionBox.class);
            final Object[] value = new Object[1];
            Mockito.doAnswer(invocation -> value[0] = invocation.getArgument(0)).when(box).setValue(Mockito.any());
            Mockito.when(box.getValue()).thenAnswer(invocation -> (T) value[0]);
            Mockito.when(box.addValueChangeHandler(Mockito.any()))
                    .thenReturn(Mockito.mock(HandlerRegistration.class));
            return box;
        }


        // --------------------------------------------------------------------------------


        // A call the presenter has sent, waiting for the test to answer it.
        private record PendingCall(Function<Object, Object> function, Consumer<Object> onSuccess) {

            AwsIdentityCheckRequest request() {
                final AwsResource resource = Mockito.mock(AwsResource.class);
                function.apply(resource);
                final ArgumentCaptor<AwsIdentityCheckRequest> request =
                        ArgumentCaptor.forClass(AwsIdentityCheckRequest.class);
                Mockito.verify(resource).checkIdentity(request.capture());
                return request.getValue();
            }

            void succeed(final Object result) {
                onSuccess.accept(result);
            }
        }


        // --------------------------------------------------------------------------------


        // Holds every call until the test answers it.
        @SuppressWarnings({"unchecked", "rawtypes"})
        private final class WaitingRestFactory implements RestFactory {

            @Override
            public <T extends DirectRestService> Resource<T> create(final T service) {
                return new Resource<>() {
                    @Override
                    public <R> MethodExecutor<T, R> method(final Function<T, R> function) {
                        return new Call(function);
                    }

                    @Override
                    public MethodExecutor<T, Void> call(final Consumer<T> consumer) {
                        throw new UnsupportedOperationException();
                    }
                };
            }

            private final class Call implements RestFactory.MethodExecutor, RestFactory.TaskExecutor {

                private final Function function;
                private Consumer onSuccess = result -> {
                };

                private Call(final Function function) {
                    this.function = function;
                }

                @Override
                public RestFactory.TaskExecutor taskMonitorFactory(final TaskMonitorFactory taskMonitorFactory) {
                    return this;
                }

                @Override
                public RestFactory.TaskExecutor taskMonitorFactory(final TaskMonitorFactory taskMonitorFactory,
                                                                   final String taskMessage) {
                    return this;
                }

                @Override
                public RestFactory.MethodExecutor onSuccess(final Consumer resultConsumer) {
                    onSuccess = resultConsumer;
                    return this;
                }

                @Override
                public RestFactory.MethodExecutor onFailure(final RestErrorHandler errorHandler) {
                    return this;
                }

                @Override
                public void exec() {
                    pending.add(new PendingCall(function, onSuccess));
                }
            }
        }
    }
}
