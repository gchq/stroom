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

package stroom.aws.common.client.presenter;

import com.gwtplatform.mvp.client.UiHandlers;

/// What the AWS identity view tells its presenter.
public interface AwsIdentityUiHandlers extends UiHandlers {

    /// Called on each key typed in Role ARN or External ID.
    void onTextEdit();

    /// Called when Role ARN or External ID has changed and lost focus.
    void onTextChange();
}
