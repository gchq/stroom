/*
 * Copyright 2025 Crown Copyright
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

import stroom.ai.client.AskStroomAiConfigPresenter.AskStroomAiConfigView;
import stroom.svg.shared.SvgImage;
import stroom.widget.button.client.Button;

import com.google.gwt.event.dom.client.ClickEvent;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.uibinder.client.UiHandler;
import com.google.gwt.user.client.ui.SimplePanel;
import com.google.gwt.user.client.ui.Widget;
import com.google.inject.Inject;
import com.gwtplatform.mvp.client.View;
import com.gwtplatform.mvp.client.ViewImpl;

public class AskStroomAiConfigViewImpl
        extends ViewImpl
        implements AskStroomAiConfigView {

    private final Widget widget;

    @UiField
    SimplePanel content;
    @UiField
    Button revertToDefault;

    private Runnable onRevertToDefault;

    @Inject
    public AskStroomAiConfigViewImpl(final Binder binder) {
        widget = binder.createAndBindUi(this);
        revertToDefault.setIcon(SvgImage.UNDO);
    }

    @Override
    public Widget asWidget() {
        return widget;
    }

    @Override
    public void setContent(final View view) {
        content.setWidget(view.asWidget());
    }

    @Override
    public void setOnRevertToDefault(final Runnable onRevertToDefault) {
        this.onRevertToDefault = onRevertToDefault;
    }

    @UiHandler("revertToDefault")
    void onClickRevertToDefault(final ClickEvent event) {
        if (onRevertToDefault != null) {
            onRevertToDefault.run();
        }
    }

    // ---------------------------------------------------------------------

    public interface Binder extends UiBinder<Widget, AskStroomAiConfigViewImpl> {

    }
}
