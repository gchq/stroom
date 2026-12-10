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

package stroom.preferences.client;

import com.gwtplatform.mvp.client.UiHandlers;

public interface UserPreferencesUiHandlers extends UiHandlers {

    void onChange();

    /// Makes the settings shown on the selected tab the default for everyone who has not chosen their own, once
    /// confirmed. For those who may set the defaults only.
    void onSetAsDefault();

    /// Shows the defaults on the selected tab, leaving the other tabs as they are; on OK the user's own settings on
    /// it are cleared, so they follow the default, and Cancel undoes it.
    void onRevertToDefault();

    /// Clears every user's own settings on the selected tab, so that everyone follows the default for them, once
    /// confirmed. For those who may set the defaults only.
    void onApplyToAllUsers();
}
