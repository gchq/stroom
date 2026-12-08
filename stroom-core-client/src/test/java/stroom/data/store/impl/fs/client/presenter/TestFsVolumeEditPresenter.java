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

package stroom.data.store.impl.fs.client.presenter;

import stroom.aws.common.client.presenter.AwsIdentityPresenter;
import stroom.aws.common.client.presenter.AwsIdentityPresenter.AwsIdentityView;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.aws.common.shared.AwsIdentitySource;
import stroom.data.store.impl.fs.client.presenter.FsVolumeEditPresenter.FsVolumeEditView;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolume.VolumeUseStatus;
import stroom.data.store.impl.fs.shared.FsVolumeGroup;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.dispatch.client.RestFactory;
import stroom.editor.client.presenter.EditorPresenter;
import stroom.item.client.SelectionBox;

import com.google.gwt.event.logical.shared.ValueChangeHandler;
import com.google.gwt.event.shared.HandlerRegistration;
import com.google.gwt.junit.GWTMockUtilities;
import com.google.gwt.user.client.ui.HasText;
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
class TestFsVolumeEditPresenter {

    private static final String SETTINGS = "{\"region\": \"eu-west-2\", \"bucketName\": \"b\"}";
    private static final AwsIdentity IDENTITY = AwsIdentity.builder()
            .source(AwsIdentitySource.CREDENTIAL)
            .credentialName("s3-key")
            .build();
    private static final FsVolume VOLUME = FsVolume.builder()
            .id(7)
            .volumeGroup(FsVolumeGroup.builder().id(1).name("Group").build())
            .volumeType(FsVolumeType.S3_V1)
            .status(VolumeUseStatus.ACTIVE)
            .s3ClientConfigData(SETTINGS)
            .awsIdentity(IDENTITY)
            .build();

    private FsVolumeEditView view;
    private SelectionBox<FsVolumeType> volumeType;
    private AwsIdentityPresenter identity;
    private AwsIdentityView identityView;
    private EditorPresenter editor;
    private ValueChangeHandler<String> editorChangeHandler;
    private ValueChangeHandler<FsVolumeType> volumeTypeChangeHandler;
    private FsVolumeEditPresenter presenter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // The presenters make GWT objects when loaded, which only works in a browser.
        GWTMockUtilities.disarm();
        view = Mockito.mock(FsVolumeEditView.class);
        volumeType = Mockito.mock(SelectionBox.class);
        final SelectionBox<VolumeUseStatus> status = Mockito.mock(SelectionBox.class);
        final HasText path = Mockito.mock(HasText.class);
        final HasText byteLimit = Mockito.mock(HasText.class);
        Mockito.when(byteLimit.getText()).thenReturn("");
        Mockito.when(view.getVolumeType()).thenReturn(volumeType);
        Mockito.when(view.getVolumeStatus()).thenReturn(status);
        Mockito.when(view.getPath()).thenReturn(path);
        Mockito.when(view.getByteLimit()).thenReturn(byteLimit);
        Mockito.when(volumeType.addValueChangeHandler(Mockito.any())).thenAnswer(invocation -> {
            volumeTypeChangeHandler = invocation.getArgument(0);
            return Mockito.mock(HandlerRegistration.class);
        });
        identity = Mockito.mock(AwsIdentityPresenter.class);
        identityView = Mockito.mock(AwsIdentityView.class);
        Mockito.when(identity.getView()).thenReturn(identityView);
        editor = Mockito.mock(EditorPresenter.class);
        Mockito.when(editor.addValueChangeHandler(Mockito.any())).thenAnswer(invocation -> {
            editorChangeHandler = invocation.getArgument(0);
            return Mockito.mock(HandlerRegistration.class);
        });
        presenter = new FsVolumeEditPresenter(
                Mockito.mock(EventBus.class), view, editor, identity, Mockito.mock(RestFactory.class));
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    @SuppressWarnings("unchecked")
    void identityIsCheckedForS3WithTheSettingsAsEntered() {
        Mockito.verify(identity).setCaller(AwsCaller.S3_VOLUME);
        Mockito.verify(view).setIdentityView(identityView);
        final ArgumentCaptor<Supplier<String>> supplier = ArgumentCaptor.forClass(Supplier.class);
        Mockito.verify(identity).setS3ClientConfigJsonSupplier(supplier.capture());
        Mockito.when(editor.getText()).thenReturn(SETTINGS);

        assertThat(supplier.getValue().get()).isEqualTo(SETTINGS);
    }

    /// The identity check sends the settings, so they must be in the editor first.
    @Test
    void readShowsTheSettingsBeforeTheIdentity() {
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.S3_V1);

        presenter.read(VOLUME);

        final InOrder inOrder = Mockito.inOrder(editor, identity);
        inOrder.verify(editor).setText(SETTINGS);
        inOrder.verify(identity).read(IDENTITY);
        Mockito.verify(view).setIdentityVisible(true);
    }

    /// Reading the identity checks it, which a Standard volume has no need of.
    @Test
    void standardVolumeHidesTheIdentityAndDoesNotCheckIt() {
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.STANDARD);

        presenter.read(VOLUME.copy()
                .volumeType(FsVolumeType.STANDARD)
                .s3ClientConfigData(null)
                .awsIdentity(null)
                .build());

        Mockito.verify(editor).setText("");
        Mockito.verify(view).setIdentityVisible(false);
        Mockito.verify(identity, Mockito.never()).read(Mockito.any());
        Mockito.verify(identity, Mockito.never()).recheck();
    }

    /// The identity is read the first time it shows and checked again each time after, as the
    /// settings may have changed while it was hidden.
    @Test
    void changingTheVolumeTypeShowsOrHidesTheIdentity() {
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.STANDARD);
        presenter.read(VOLUME.copy().volumeType(FsVolumeType.STANDARD).build());

        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.S3_V2);
        volumeTypeChangeHandler.onValueChange(null);
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.STANDARD);
        volumeTypeChangeHandler.onValueChange(null);
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.S3_V1);
        volumeTypeChangeHandler.onValueChange(null);

        final InOrder inOrder = Mockito.inOrder(view, identity);
        inOrder.verify(view).setIdentityVisible(false);
        inOrder.verify(view).setIdentityVisible(true);
        inOrder.verify(identity).read(IDENTITY);
        inOrder.verify(view).setIdentityVisible(false);
        inOrder.verify(view).setIdentityVisible(true);
        inOrder.verify(identity).recheck();
        Mockito.verify(identity, Mockito.times(1)).read(Mockito.any());
    }

    @Test
    void writeTakesTheIdentityOfAnS3Volume() {
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.S3_V1);
        Mockito.when(editor.getText()).thenReturn(SETTINGS);
        Mockito.when(identity.write()).thenReturn(IDENTITY);

        final FsVolume written = presenter.write(VOLUME);

        assertThat(written.getAwsIdentity()).isEqualTo(IDENTITY);
        assertThat(written.getS3ClientConfigData()).isEqualTo(SETTINGS);
        assertThat(written.getId()).isEqualTo(VOLUME.getId());
    }

    /// An identity chosen before the type was changed to Standard is not kept.
    @Test
    void writeDropsTheIdentityOfAStandardVolume() {
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.STANDARD);
        Mockito.when(identity.write()).thenReturn(IDENTITY);

        final FsVolume written = presenter.write(VOLUME);

        assertThat(written.getVolumeType()).isEqualTo(FsVolumeType.STANDARD);
        assertThat(written.getAwsIdentity()).isNull();
    }

    @Test
    void editingTheSettingsChecksTheIdentityAgain() {
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.S3_V1);

        editorChangeHandler.onValueChange(null);
        editorChangeHandler.onValueChange(null);

        Mockito.verify(identity, Mockito.times(2)).scheduleRecheck();
        Mockito.verify(identity, Mockito.never()).recheck();
    }

    /// Only S3 volumes have an identity to check.
    @Test
    void editingTheSettingsOfAStandardVolumeChecksNothing() {
        Mockito.when(volumeType.getValue()).thenReturn(FsVolumeType.STANDARD);

        editorChangeHandler.onValueChange(null);

        Mockito.verify(identity, Mockito.never()).scheduleRecheck();
    }
}
