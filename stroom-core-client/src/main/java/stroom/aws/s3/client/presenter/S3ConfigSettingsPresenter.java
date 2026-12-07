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
import stroom.aws.s3.client.presenter.S3ConfigSettingsPresenter.S3ConfigSettingsView;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.editor.client.presenter.EditorPresenter;
import stroom.util.shared.NullSafe;

import com.google.gwt.user.client.Timer;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;
import edu.ycp.cs.dh.acegwt.client.ace.AceEditorMode;

import java.util.Objects;

/// The Config tab of an S3 Config document: the AWS identity part above the JSON editor holding
/// the other S3 client settings.
public class S3ConfigSettingsPresenter extends MyPresenterWidget<S3ConfigSettingsView> {

    // How long typing in the editor must pause before the identity is checked again.
    private static final int RECHECK_DELAY_MS = 500;

    private final AwsIdentityPresenter identityPresenter;
    private final EditorPresenter editorPresenter;
    private final Timer recheckTimer;
    private Runnable changeHandler = () -> {
    };

    /// @param eventBus          The event bus.
    /// @param view              The view.
    /// @param identityPresenter The AWS identity part.
    /// @param editorPresenter   The JSON editor.
    @Inject
    public S3ConfigSettingsPresenter(final EventBus eventBus,
                                     final S3ConfigSettingsView view,
                                     final AwsIdentityPresenter identityPresenter,
                                     final EditorPresenter editorPresenter) {
        super(eventBus, view);
        this.identityPresenter = identityPresenter;
        this.editorPresenter = editorPresenter;

        identityPresenter.setCaller(AwsCaller.S3);
        // The check covers the settings too, such as the older inline credentials and the endpoint.
        identityPresenter.setS3ClientConfigJsonSupplier(editorPresenter::getText);
        identityPresenter.setChangeHandler(() -> changeHandler.run());
        editorPresenter.setMode(AceEditorMode.PROPERTIES);
        recheckTimer = new Timer() {
            @Override
            public void run() {
                identityPresenter.recheck();
            }
        };

        view.setIdentityView(identityPresenter.getView());
        view.setEditorView(editorPresenter.getView());
        registerHandler(editorPresenter.addValueChangeHandler(event -> {
            changeHandler.run();
            scheduleRecheck();
        }));
        registerHandler(editorPresenter.addFormatHandler(event -> changeHandler.run()));
    }

    /// Checks the identity again once typing in the editor pauses, as the check covers the
    /// settings. Each call puts the check off again.
    void scheduleRecheck() {
        recheckTimer.schedule(RECHECK_DELAY_MS);
    }

    @Override
    protected void onUnbind() {
        recheckTimer.cancel();
        super.onUnbind();
    }

    /// @param changeHandler Called whenever the user changes the identity or the settings.
    public void setChangeHandler(final Runnable changeHandler) {
        this.changeHandler = Objects.requireNonNull(changeHandler);
    }

    /// Shows a document's settings and AWS identity.
    ///
    /// @param document The document.
    /// @param readOnly Whether the user may change them.
    public void read(final S3ConfigDoc document, final boolean readOnly) {
        editorPresenter.setReadOnly(readOnly);
        editorPresenter.getFormatAction().setAvailable(!readOnly);
        editorPresenter.setText(NullSafe.string(document.getData()));
        // After the settings, as checking the identity sends them.
        identityPresenter.read(document.getIdentity());
        identityPresenter.setReadOnly(readOnly);
    }

    /// @param document The document as it was read.
    /// @return The document with the settings and AWS identity as entered.
    public S3ConfigDoc write(final S3ConfigDoc document) {
        return document.copy()
                .data(editorPresenter.getText())
                .identity(identityPresenter.write())
                .build();
    }


    // --------------------------------------------------------------------------------


    /// The view: the AWS identity part above the JSON editor.
    public interface S3ConfigSettingsView extends View {

        /// @param view The AWS identity part's view.
        void setIdentityView(View view);

        /// @param view The JSON editor's view.
        void setEditorView(View view);
    }
}
