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

package stroom.ai.client;

import stroom.ai.client.AiSettingsChangeEvent.Handler;
import stroom.ai.client.AskStroomAiPresenter.DockBehaviour;

import com.google.gwt.event.shared.EventHandler;
import com.google.gwt.event.shared.GwtEvent;
import com.google.gwt.event.shared.HasHandlers;

/// Tells the chat panel that the user's Stroom AI settings have changed in the User Preferences dialog: a dock to
/// preview while the dialog is open (put back on Cancel), or settings just saved, which the panel reads again.
public class AiSettingsChangeEvent extends GwtEvent<Handler> {

    private static Type<Handler> TYPE;

    private final DockBehaviour dockBehaviour;
    private final boolean saved;

    private AiSettingsChangeEvent(final DockBehaviour dockBehaviour, final boolean saved) {
        this.dockBehaviour = dockBehaviour;
        this.saved = saved;
    }

    /// Fires the event, if anything listens for it.
    ///
    /// @param source        Fires the event.
    /// @param dockBehaviour Where to show the chat.
    /// @param saved         True if the settings have just been saved, so the panel reads them again.
    public static void fire(final HasHandlers source, final DockBehaviour dockBehaviour, final boolean saved) {
        if (TYPE != null) {
            source.fireEvent(new AiSettingsChangeEvent(dockBehaviour, saved));
        }
    }

    /// @return The type of the event.
    public static Type<Handler> getType() {
        if (TYPE == null) {
            TYPE = new Type<>();
        }
        return TYPE;
    }

    @Override
    public final Type<Handler> getAssociatedType() {
        return TYPE;
    }

    @Override
    protected void dispatch(final Handler handler) {
        handler.onChange(this);
    }

    /// @return Where to show the chat.
    public DockBehaviour getDockBehaviour() {
        return dockBehaviour;
    }

    /// @return True if the settings have just been saved.
    public boolean isSaved() {
        return saved;
    }

    /// Handles the event.
    public interface Handler extends EventHandler {

        /// @param event The change.
        void onChange(AiSettingsChangeEvent event);
    }
}
