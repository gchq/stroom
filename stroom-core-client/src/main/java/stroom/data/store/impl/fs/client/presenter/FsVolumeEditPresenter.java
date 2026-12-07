/*
 * Copyright 2016 Crown Copyright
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

import stroom.alert.client.event.AlertEvent;
import stroom.alert.client.event.ConfirmEvent;
import stroom.aws.common.client.presenter.AwsIdentityPresenter;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.common.shared.AwsIdentity;
import stroom.data.store.impl.fs.client.presenter.FsVolumeEditPresenter.FsVolumeEditView;
import stroom.data.store.impl.fs.shared.FsVolume;
import stroom.data.store.impl.fs.shared.FsVolume.VolumeUseStatus;
import stroom.data.store.impl.fs.shared.FsVolumeResource;
import stroom.data.store.impl.fs.shared.FsVolumeType;
import stroom.dispatch.client.RestErrorHandler;
import stroom.dispatch.client.RestFactory;
import stroom.editor.client.presenter.EditorPresenter;
import stroom.item.client.SelectionBox;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.NullSafe;
import stroom.widget.popup.client.event.HidePopupRequestEvent;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupSize;
import stroom.widget.popup.client.presenter.PopupType;

import com.google.gwt.core.client.GWT;
import com.google.gwt.user.client.Timer;
import com.google.gwt.user.client.ui.Focus;
import com.google.gwt.user.client.ui.HasText;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;
import edu.ycp.cs.dh.acegwt.client.ace.AceEditorMode;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class FsVolumeEditPresenter
        extends MyPresenterWidget<FsVolumeEditView> {

    private static final FsVolumeResource FS_VOLUME_RESOURCE = GWT.create(FsVolumeResource.class);
    // How long typing in the S3 settings must pause before the AWS identity is checked again.
    private static final int RECHECK_DELAY_MS = 500;

    private final EditorPresenter editorPresenter;
    private final AwsIdentityPresenter identityPresenter;
    private final RestFactory restFactory;
    private final Timer recheckTimer;
    // The identity the volume was read with, put in the identity part the first time it shows.
    private AwsIdentity identityToShow;
    private boolean identityShown;

    @Inject
    public FsVolumeEditPresenter(final EventBus eventBus,
                                 final FsVolumeEditView view,
                                 final EditorPresenter editorPresenter,
                                 final AwsIdentityPresenter identityPresenter,
                                 final RestFactory restFactory) {
        super(eventBus, view);
        this.editorPresenter = editorPresenter;
        this.identityPresenter = identityPresenter;
        this.restFactory = restFactory;

        editorPresenter.setMode(AceEditorMode.JSON);
        view.setConfigView(editorPresenter.getView());

        identityPresenter.setCaller(AwsCaller.S3);
        // The check covers the S3 settings too, such as the older inline credentials and the endpoint.
        identityPresenter.setS3ClientConfigJsonSupplier(editorPresenter::getText);
        view.setIdentityView(identityPresenter.getView());
        recheckTimer = new Timer() {
            @Override
            public void run() {
                identityPresenter.recheck();
            }
        };
        registerHandler(editorPresenter.addValueChangeHandler(event -> scheduleRecheck()));
        registerHandler(view.getVolumeType().addValueChangeHandler(event -> showIdentity()));
    }

    /// Checks the AWS identity again once typing in the S3 settings pauses, as the check covers
    /// the settings. Each call puts the check off again.
    void scheduleRecheck() {
        if (isS3(getView().getVolumeType().getValue())) {
            recheckTimer.schedule(RECHECK_DELAY_MS);
        }
    }

    @Override
    protected void onUnbind() {
        recheckTimer.cancel();
        super.onUnbind();
    }

    // Only S3 volumes have an AWS identity. Showing it checks it, as the settings may have been
    // entered while it was hidden; it is read the first time, as reading checks it too.
    private void showIdentity() {
        final boolean s3 = isS3(getView().getVolumeType().getValue());
        getView().setIdentityVisible(s3);
        if (s3) {
            if (identityShown) {
                identityPresenter.recheck();
            } else {
                identityShown = true;
                identityPresenter.read(identityToShow);
            }
        }
    }

    private static boolean isS3(final FsVolumeType volumeType) {
        return volumeType != null && volumeType.isS3VolumeType();
    }

    void show(final FsVolume volume, final String title, final Consumer<FsVolume> consumer) {
        read(volume);

        final PopupSize popupSize = PopupSize.resizable(650, 650, 400, 500);
        ShowPopupEvent.builder(this)
                .popupType(PopupType.OK_CANCEL_DIALOG)
                .popupSize(popupSize)
                .caption(title)
                .onShow(ignored -> getView().focus())
                .onHideRequest(e -> {
                    if (e.isOk()) {
                        final FsVolume updated = write(volume);
                        try {
                            if (updated.getId() == null) {
                                doWithVolumeValidation(updated, () -> createVolume(consumer, updated, e), e);
                            } else {
                                doWithVolumeValidation(updated, () -> updateVolume(consumer, updated, e), e);
                            }
                        } catch (final RuntimeException ex) {
                            AlertEvent.fireError(FsVolumeEditPresenter.this, ex.getMessage(), e::reset);
                        }
                    } else {
                        consumer.accept(null);
                        e.hide();
                    }
                })
                .fire();
    }

    private void doWithVolumeValidation(final FsVolume volume,
                                        final Runnable work,
                                        final HidePopupRequestEvent event) {
        restFactory
                .create(FS_VOLUME_RESOURCE)
                .method(res ->
                        res.validate(volume))
                .onSuccess(validationResult -> {
                    if (validationResult.isOk()) {
                        work.run();
                    } else if (validationResult.isWarning()) {
                        ConfirmEvent.fireWarn(
                                FsVolumeEditPresenter.this,
                                validationResult.getMessage(),
                                confirmOk -> {
                                    if (confirmOk) {
                                        work.run();
                                    } else {
                                        event.reset();
                                    }
                                });
                    } else {
                        AlertEvent.fireError(
                                FsVolumeEditPresenter.this,
                                validationResult.getMessage(),
                                event::reset);
                    }
                })
                .onFailure(RestErrorHandler.forPopup(this, event))
                .taskMonitorFactory(this)
                .exec();
    }

    private void updateVolume(final Consumer<FsVolume> consumer,
                              final FsVolume volume,
                              final HidePopupRequestEvent event) {
        restFactory
                .create(FS_VOLUME_RESOURCE)
                .method(res ->
                        res.update(volume.getId(), volume))
                .onSuccess(r -> {
                    consumer.accept(r);
                    event.hide();
                })
                .onFailure(RestErrorHandler.forPopup(this, event))
                .taskMonitorFactory(this)
                .exec();
    }

    private void createVolume(final Consumer<FsVolume> consumer,
                              final FsVolume volume,
                              final HidePopupRequestEvent event) {
        restFactory
                .create(FS_VOLUME_RESOURCE)
                .method(res -> res.create(volume))
                .onSuccess(r -> {
                    consumer.accept(r);
                    event.hide();
                })
                .onFailure(RestErrorHandler.forPopup(this, event))
                .taskMonitorFactory(this)
                .exec();
    }

    private List<FsVolumeType> getVolumeTypesInDisplayOrder() {
        return Arrays.stream(FsVolumeType.values())
                .sorted(Comparator.comparingInt(FsVolumeType::getDisplayIndex))
                .collect(Collectors.toList());
    }

    /// Shows a volume.
    ///
    /// @param volume The volume.
    void read(final FsVolume volume) {
        getView().getVolumeType().addItems(getVolumeTypesInDisplayOrder());
        getView().getVolumeType().setValue(volume.getVolumeType());
        getView().getPath().setText(volume.getPath());
        getView().getVolumeStatus().addItems(VolumeUseStatus.values());
        getView().getVolumeStatus().setValue(volume.getStatus());
        editorPresenter.setText(NullSafe.string(volume.getS3ClientConfigData()));
        // After the settings, as checking the identity sends them.
        identityToShow = volume.getAwsIdentity();
        identityShown = false;
        showIdentity();

        if (volume.getByteLimit() != null) {
            getView().getByteLimit().setText(ModelStringUtil.formatIECByteSizeString(
                    volume.getByteLimit(),
                    true,
                    ModelStringUtil.DEFAULT_SIGNIFICANT_FIGURES));
        } else {
            getView().getByteLimit().setText("");
        }
    }

    /// Takes the volume as entered, with an AWS identity only if it is an S3 volume.
    ///
    /// @param volume The volume as it was shown.
    /// @return The volume as entered.
    FsVolume write(final FsVolume volume) {
        Long bytesLimit = null;
        final String limit = getView().getByteLimit().getText().trim();
        if (NullSafe.isNonEmptyString(limit)) {
            bytesLimit = ModelStringUtil.parseIECByteSizeString(limit);
        }
        final FsVolumeType volumeType = getView().getVolumeType().getValue();
        return volume
                .copy()
                .volumeType(volumeType)
                .path(getView().getPath().getText())
                .status(getView().getVolumeStatus().getValue())
                .s3ClientConfigData(editorPresenter.getText())
                .awsIdentity(isS3(volumeType)
                        ? identityPresenter.write()
                        : null)
                .byteLimit(bytesLimit)
                .build();
    }

    // --------------------------------------------------------------------------------

    public interface FsVolumeEditView extends View, Focus {

        SelectionBox<FsVolumeType> getVolumeType();

        HasText getPath();

        SelectionBox<VolumeUseStatus> getVolumeStatus();

        HasText getByteLimit();

        void setConfigView(View view);

        /// @param view The AWS identity part's view.
        void setIdentityView(View view);

        /// @param visible Whether the AWS identity part shows, as only S3 volumes have one.
        void setIdentityVisible(boolean visible);
    }
}
