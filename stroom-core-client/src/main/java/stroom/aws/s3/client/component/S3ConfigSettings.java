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

import stroom.aws.common.client.component.AwsIdentityForm;
import stroom.editor.client.component.CodeEditor;
import stroom.widget.component.client.Component;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Widget;

/// An S3 Config document's Config tab ([S3ConfigSettingsController]): its AWS identity above the
/// editor of the other S3 client settings.
public class S3ConfigSettings extends Component {

    private static final Binder BINDER = GWT.create(Binder.class);

    @UiField
    AwsIdentityForm identity;
    @UiField
    CodeEditor editor;

    /// Makes an empty tab.
    public S3ConfigSettings() {
        initWidget(BINDER.createAndBindUi(this));
    }

    /// @return The AWS identity, for its controller to attach to.
    public AwsIdentityForm getIdentity() {
        return identity;
    }

    /// @return The S3 client settings' editor, for its controller to attach to.
    public CodeEditor getEditor() {
        return editor;
    }


    // --------------------------------------------------------------------------------


    interface Binder extends UiBinder<Widget, S3ConfigSettings> {

    }
}
