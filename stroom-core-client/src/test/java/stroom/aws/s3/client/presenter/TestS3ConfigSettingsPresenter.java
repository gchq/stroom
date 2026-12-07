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

package stroom.aws.s3.client.presenter;

import stroom.aws.common.client.presenter.AwsIdentityPresenter;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.aws.s3.client.presenter.S3ConfigSettingsPresenter.S3ConfigSettingsView;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.editor.client.event.FormatEvent.FormatHandler;
import stroom.editor.client.presenter.Action;
import stroom.editor.client.presenter.EditorPresenter;

import com.google.gwt.event.logical.shared.ValueChangeHandler;
import com.google.gwt.event.shared.HandlerRegistration;
import com.google.gwt.junit.GWTMockUtilities;
import com.google.web.bindery.event.shared.EventBus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

// Drives the presenter through mocked parts, as its widgets only work in a browser.
class TestS3ConfigSettingsPresenter {

    private static final AwsIdentity IDENTITY = AwsIdentity.builder()
            .source(AwsIdentitySource.CREDENTIAL)
            .credentialName("s3-key")
            .build();
    private static final S3ConfigDoc DOC = S3ConfigDoc.builder()
            .uuid("s3-config-uuid")
            .name("My S3")
            .data("{\"region\": \"eu-west-2\"}")
            .identity(IDENTITY)
            .build();

    private AwsIdentityPresenter identity;
    private EditorPresenter editor;
    private Action formatAction;
    private ValueChangeHandler<String> editorChangeHandler;
    private FormatHandler formatHandler;
    private int changes;
    private int rechecks;
    private S3ConfigSettingsPresenter presenter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // The presenters make GWT objects when loaded, which only works in a browser.
        GWTMockUtilities.disarm();
        identity = Mockito.mock(AwsIdentityPresenter.class);
        editor = Mockito.mock(EditorPresenter.class);
        formatAction = Mockito.mock(Action.class);
        Mockito.when(editor.getFormatAction()).thenReturn(formatAction);
        Mockito.when(editor.addValueChangeHandler(Mockito.any())).thenAnswer(invocation -> {
            editorChangeHandler = invocation.getArgument(0);
            return Mockito.mock(HandlerRegistration.class);
        });
        Mockito.when(editor.addFormatHandler(Mockito.any())).thenAnswer(invocation -> {
            formatHandler = invocation.getArgument(0);
            return Mockito.mock(HandlerRegistration.class);
        });
        presenter = new S3ConfigSettingsPresenter(
                Mockito.mock(EventBus.class), Mockito.mock(S3ConfigSettingsView.class), identity, editor) {
            // The real one uses a GWT timer, which only works in a browser.
            @Override
            void scheduleRecheck() {
                rechecks++;
            }
        };
        presenter.setChangeHandler(() -> changes++);
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    @SuppressWarnings("unchecked")
    void identityIsCheckedForS3WithTheSettingsAsEntered() {
        Mockito.verify(identity).setCaller(AwsCaller.S3);
        final ArgumentCaptor<Supplier<String>> supplier = ArgumentCaptor.forClass(Supplier.class);
        Mockito.verify(identity).setS3ClientConfigJsonSupplier(supplier.capture());
        Mockito.when(editor.getText()).thenReturn("{\"bucketName\": \"b\"}");

        assertThat(supplier.getValue().get()).isEqualTo("{\"bucketName\": \"b\"}");
    }

    /// The identity check sends the settings, so they must be in the editor first.
    @Test
    void readShowsTheSettingsBeforeTheIdentity() {
        presenter.read(DOC, false);

        final InOrder inOrder = Mockito.inOrder(editor, identity);
        inOrder.verify(editor).setText("{\"region\": \"eu-west-2\"}");
        inOrder.verify(identity).read(IDENTITY);
        Mockito.verify(identity).setReadOnly(false);
        Mockito.verify(editor).setReadOnly(false);
        Mockito.verify(formatAction).setAvailable(true);
    }

    @Test
    void documentWithoutSettingsClearsTheEditor() {
        presenter.read(DOC.copy().data(null).identity(null).build(), false);

        Mockito.verify(editor).setText("");
        Mockito.verify(identity).read(null);
    }

    @Test
    void readOnlyAppliesToBothParts() {
        presenter.read(DOC, true);

        Mockito.verify(editor).setReadOnly(true);
        Mockito.verify(identity).setReadOnly(true);
        Mockito.verify(formatAction).setAvailable(false);
    }

    @Test
    void writeTakesTheSettingsAndIdentityAsEntered() {
        Mockito.when(editor.getText()).thenReturn("{\"bucketName\": \"b\"}");
        Mockito.when(identity.write()).thenReturn(null);

        final S3ConfigDoc written = presenter.write(DOC);

        assertThat(written.getData()).isEqualTo("{\"bucketName\": \"b\"}");
        assertThat(written.getIdentity()).as("the settings' own credentials are used").isNull();
        assertThat(written.getUuid()).isEqualTo(DOC.getUuid());
        assertThat(written.getName()).isEqualTo(DOC.getName());
    }

    @Test
    void editingTheSettingsMarksTheDocumentChangedAndChecksAgain() {
        editorChangeHandler.onValueChange(null);
        editorChangeHandler.onValueChange(null);

        assertThat(changes).isEqualTo(2);
        assertThat(rechecks).isEqualTo(2);
        Mockito.verify(identity, Mockito.never()).recheck();
    }

    @Test
    void formattingOrChangingTheIdentityMarksTheDocumentChanged() {
        final ArgumentCaptor<Runnable> identityChangeHandler = ArgumentCaptor.forClass(Runnable.class);
        Mockito.verify(identity).setChangeHandler(identityChangeHandler.capture());

        formatHandler.onFormat(null);
        identityChangeHandler.getValue().run();

        assertThat(changes).isEqualTo(2);
        assertThat(rechecks).isZero();
    }
}
