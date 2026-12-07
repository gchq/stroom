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

package stroom.aws.s3.client.view;

import stroom.aws.s3.client.presenter.S3ConfigSettingsPresenter.S3ConfigSettingsView;

import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.SimplePanel;
import com.google.gwt.user.client.ui.Widget;
import com.google.inject.Inject;
import com.gwtplatform.mvp.client.View;
import com.gwtplatform.mvp.client.ViewImpl;

/// The Config tab of an S3 Config document: the AWS identity part above the JSON editor.
public class S3ConfigSettingsViewImpl extends ViewImpl implements S3ConfigSettingsView {

    private final Widget widget;

    @UiField
    SimplePanel identity;
    @UiField
    SimplePanel editor;

    /// @param binder Builds the view from its template.
    @Inject
    public S3ConfigSettingsViewImpl(final Binder binder) {
        widget = binder.createAndBindUi(this);
    }

    @Override
    public Widget asWidget() {
        return widget;
    }

    @Override
    public void setIdentityView(final View view) {
        identity.setWidget(view.asWidget());
    }

    @Override
    public void setEditorView(final View view) {
        editor.setWidget(view.asWidget());
    }


    // --------------------------------------------------------------------------------


    /// Builds the view from its template.
    public interface Binder extends UiBinder<Widget, S3ConfigSettingsViewImpl> {

    }
}
