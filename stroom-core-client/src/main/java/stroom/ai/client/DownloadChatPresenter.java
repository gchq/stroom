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

import com.google.gwt.user.client.ui.Focus;
import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

public class DownloadChatPresenter extends MyPresenterWidget<DownloadChatPresenter.DownloadChatView> {

    @Inject
    public DownloadChatPresenter(final EventBus eventBus, final DownloadChatView view) {
        super(eventBus, view);
    }

    public boolean isIncludeDataContexts() {
        return getView().isIncludeDataContexts();
    }

    /**
     * @return True if the user wants the model's reasoning and tool activity in the download.
     */
    public boolean isIncludeActivity() {
        return getView().isIncludeActivity();
    }

    /// @return True if the user wants the chat's debug detail in the download (request detail and summaries of
    /// earlier steps, with the tool activity they are detail of).
    public boolean isIncludeDebugDetail() {
        return getView().isIncludeDebugDetail();
    }

    public interface DownloadChatView extends View, Focus {

        boolean isIncludeDataContexts();

        boolean isIncludeActivity();

        /// @return True if the debug detail box is ticked.
        boolean isIncludeDebugDetail();
    }
}
