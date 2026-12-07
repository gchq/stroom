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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

// Drives the presenter through a mocked view and a REST factory whose calls wait until the test
// answers them, as the presenter's widgets only work in a browser.
class TestAwsIdentityPresenterState {

    private static final String ROLE = "arn:aws:iam::123456789012:role/StroomAthenaReadOnly";
    private static final AwsIdentity PROFILE = AwsIdentity.builder()
            .source(AwsIdentitySource.PROFILE)
            .profileName("athena-readonly")
            .roleArn(ROLE)
            .externalId("stroom-prod")
            .build();

    private final List<PendingCall> pending = new ArrayList<>();
    private SelectionBox<AwsIdentitySource> sourceBox;
    private SelectionBox<String> profileBox;
    private AwsIdentityView view;
    private String roleArn;
    private String externalId;
    private int changes;
    private AwsIdentityPresenter presenter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // The presenter's REST resource is made with GWT.create, which only works in a browser.
        GWTMockUtilities.disarm();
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

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    void readMarksNothingChangedAndChecksWhatIsShown() {
        presenter.read(PROFILE);

        assertThat(changes).isZero();
        assertThat(pending).hasSize(1);
        assertThat(pending.getFirst().request()).isEqualTo(new AwsIdentityCheckRequest(PROFILE, AwsCaller.ATHENA));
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
        final ArgumentCaptor<Function<AwsIdentitySource, String>> nameFunction =
                ArgumentCaptor.forClass(Function.class);
        Mockito.verify(sourceBox).setDisplayValueFunction(nameFunction.capture());
        presenter.read(PROFILE);
        Mockito.clearInvocations(sourceBox);

        pending.getFirst().succeed(new AwsIdentityCheck(false, List.of(), List.of()));

        // The list works out each item's name as it is added, so the items must be added again.
        Mockito.verify(sourceBox).clear();
        Mockito.verify(sourceBox).addItems(Mockito.<List<AwsIdentitySource>>any());
        assertThat(nameFunction.getValue().apply(AwsIdentitySource.DEFAULT))
                .isEqualTo("Stroom's default AWS identity (turned off)");
        assertThat(sourceBox.getValue()).isEqualTo(AwsIdentitySource.PROFILE);
        Mockito.verify(profileBox, Mockito.atLeastOnce()).addItems(List.of("athena-readonly"));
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
        sourceBox.setValue(AwsIdentitySource.DEFAULT);
        roleArn = " ";

        final AwsIdentity written = presenter.write();

        assertThat(written).isEqualTo(AwsIdentity.builder()
                .source(AwsIdentitySource.DEFAULT)
                .build());
    }

    @Test
    void documentWithoutAnIdentityKeepsNone() {
        presenter.read(null);

        assertThat(sourceBox.getValue()).isEqualTo(AwsIdentitySource.CREDENTIAL);
        assertThat(presenter.write()).isNull();
        assertThat(pending.getFirst().request().getIdentity()).isEqualTo(AwsIdentity.builder()
                .source(AwsIdentitySource.CREDENTIAL)
                .build());
    }

    @Test
    void s3ListsNoCredentials() {
        presenter.setCaller(AwsCaller.S3);

        Mockito.verify(sourceBox).addItems(List.of(
                AwsIdentitySource.CREDENTIAL,
                AwsIdentitySource.PROFILE,
                AwsIdentitySource.DEFAULT,
                AwsIdentitySource.ANONYMOUS));
    }

    /// With S3 client settings, a document with no identity is checked as having none, so the
    /// settings' own credentials are checked rather than "choose a credential".
    @Test
    void s3SettingsAreSentAndNoIdentityStaysNone() {
        presenter.setCaller(AwsCaller.S3);
        presenter.setS3ClientConfigJsonSupplier(() -> "{\"region\": \"eu-west-2\"}");

        presenter.read(null);

        assertThat(pending.getFirst().request())
                .isEqualTo(new AwsIdentityCheckRequest(null, AwsCaller.S3, "{\"region\": \"eu-west-2\"}"));
    }

    @Test
    void s3SettingsAreSentWithTheChosenIdentity() {
        presenter.setCaller(AwsCaller.S3);
        presenter.setS3ClientConfigJsonSupplier(() -> "{}");
        presenter.read(null);
        sourceBox.setValue(AwsIdentitySource.ANONYMOUS);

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
        Mockito.when(box.addValueChangeHandler(Mockito.any())).thenReturn(Mockito.mock(HandlerRegistration.class));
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
