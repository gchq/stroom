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

package stroom.aws.s3.client.component;

import stroom.aws.common.client.component.AwsIdentityController;
import stroom.aws.common.shared.AwsCaller;
import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.document.client.editor.UnsetText;
import stroom.editor.client.component.CodeEditorController;
import stroom.util.shared.NullSafe;
import stroom.widget.component.client.Contexts;
import stroom.widget.component.client.Controller;

import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import edu.ycp.cs.dh.acegwt.client.ace.AceEditorMode;

import java.util.Objects;

/// An S3 Config document's Config tab ([S3ConfigSettings]): the AWS identity above the editor of
/// the other S3 client settings. The identity check covers the settings too, so it is made again
/// once typing in them pauses.
public class S3ConfigSettingsController extends Controller {

    private final AwsIdentityController identity;
    private final CodeEditorController editor;
    private Runnable onChange = () -> {
    };

    /// Made by GIN, with its tab and its parts' controllers.
    ///
    /// @param eventBus The application's event bus.
    /// @param view     The tab.
    /// @param identity The AWS identity's controller, which this owns.
    /// @param editor   The S3 client settings' editor's controller, which this owns.
    @Inject
    public S3ConfigSettingsController(final EventBus eventBus,
                                      final S3ConfigSettings view,
                                      final AwsIdentityController identity,
                                      final CodeEditorController editor) {
        super(eventBus);
        initWidget(view);
        this.editor = own(editor).attach(view.getEditor());
        this.identity = own(identity).attach(view.getIdentity());

        editor.setMode(AceEditorMode.PROPERTIES);
        identity.setCaller(AwsCaller.S3);
        // The check covers the settings too, such as the older inline credentials and the endpoint
        identity.setS3ClientConfigJsonSupplier(editor::getText);
        identity.setOnChange(() -> onChange.run());
        own(editor.addValueChangeHandler(event -> {
            onChange.run();
            identity.scheduleRecheck();
        }));
        own(editor.addFormatListener(() -> onChange.run()));
        watch(Contexts.READ_ONLY, readOnly -> {
            editor.setReadOnly(readOnly);
            editor.getFormatAction().setAvailable(!readOnly);
        });
    }

    /// @param onChange What to run when the user changes the identity or the settings.
    public void setOnChange(final Runnable onChange) {
        this.onChange = Objects.requireNonNull(onChange, "onChange");
    }

    /// Shows a document's settings and AWS identity.
    ///
    /// @param doc The document.
    public void read(final S3ConfigDoc doc) {
        editor.setText(NullSafe.string(doc.getData()));
        // After the settings, as checking the identity sends them
        identity.read(doc.getIdentity());
    }

    /// @param doc The document as it was read.
    /// @return The document with the settings and AWS identity as entered.
    public S3ConfigDoc write(final S3ConfigDoc doc) {
        return doc.copy()
                .data(UnsetText.asRead(editor.getText(), doc.getData()))
                .identity(identity.write())
                .build();
    }
}
