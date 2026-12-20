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

package stroom.data.client.presenter;

import com.google.gwt.event.shared.EventHandler;
import com.google.gwt.event.shared.GwtEvent;
import com.google.gwt.event.shared.HasHandlers;

/// Fired after data has been uploaded through the upload dialog, so that open lists of
/// streams can refresh to show the new streams.
public class DataUploadedEvent extends GwtEvent<DataUploadedEvent.Handler> {

    private static Type<Handler> TYPE;

    private DataUploadedEvent() {
    }

    /// Fires the event.
    ///
    /// @param source Where to fire the event from.
    public static void fire(final HasHandlers source) {
        source.fireEvent(new DataUploadedEvent());
    }

    /// @return The type of this event, used to add handlers for it.
    public static Type<Handler> getType() {
        if (TYPE == null) {
            TYPE = new Type<>();
        }
        return TYPE;
    }

    @Override
    public Type<Handler> getAssociatedType() {
        return getType();
    }

    @Override
    protected void dispatch(final Handler handler) {
        handler.onUploaded(this);
    }


    // --------------------------------------------------------------------------------


    /// Handles [DataUploadedEvent]s.
    public interface Handler extends EventHandler {

        /// Called after data has been uploaded.
        ///
        /// @param event The event.
        void onUploaded(DataUploadedEvent event);
    }
}
