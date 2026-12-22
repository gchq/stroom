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

package stroom.ai.client;

import stroom.ai.client.DownloadChatPresenter.DownloadChatView;
import stroom.widget.tickbox.client.view.CustomCheckBox;

import com.google.gwt.event.logical.shared.ValueChangeEvent;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.uibinder.client.UiHandler;
import com.google.gwt.user.client.ui.Widget;
import com.google.inject.Inject;
import com.gwtplatform.mvp.client.ViewImpl;

public class DownloadChatViewImpl extends ViewImpl implements DownloadChatView {

    private final Widget widget;

    @UiField
    CustomCheckBox includeDataContexts;
    @UiField
    CustomCheckBox includeActivity;
    @UiField
    CustomCheckBox includeDebugDetail;

    // The tool activity box's own value, given back when debug detail, which includes it, is unticked.
    private boolean activityChosen;

    @Inject
    public DownloadChatViewImpl(final Binder binder) {
        widget = binder.createAndBindUi(this);
    }

    @Override
    public Widget asWidget() {
        return widget;
    }

    @Override
    public void focus() {
        includeDataContexts.setFocus(true);
    }

    @Override
    public boolean isIncludeDataContexts() {
        return includeDataContexts.getValue();
    }

    @Override
    public boolean isIncludeActivity() {
        return includeActivity.getValue();
    }

    @Override
    public boolean isIncludeDebugDetail() {
        return includeDebugDetail.getValue();
    }

    /// Debug detail includes the tool activity: ticked, it ticks the tool activity box and greys it out; unticked,
    /// it gives the box back as it was.
    ///
    /// @param event The change.
    @SuppressWarnings("unused")
    @UiHandler("includeDebugDetail")
    public void onIncludeDebugDetail(final ValueChangeEvent<Boolean> event) {
        if (Boolean.TRUE.equals(event.getValue())) {
            activityChosen = includeActivity.getValue();
            includeActivity.setValue(true);
            includeActivity.setEnabled(false);
        } else {
            includeActivity.setValue(activityChosen);
            includeActivity.setEnabled(true);
        }
    }

    public interface Binder extends UiBinder<Widget, DownloadChatViewImpl> {

    }
}
