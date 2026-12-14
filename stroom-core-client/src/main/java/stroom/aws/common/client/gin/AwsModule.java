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

package stroom.aws.common.client.gin;

import stroom.aws.common.client.presenter.AwsIdentityPresenter;
import stroom.aws.common.client.presenter.AwsIdentityPresenter.AwsIdentityView;
import stroom.aws.common.client.view.AwsIdentityViewImpl;

import com.gwtplatform.mvp.client.gin.AbstractPresenterModule;

/// GIN bindings for the parts shared by every screen that edits an AWS identity.
public class AwsModule extends AbstractPresenterModule {

    @Override
    protected void configure() {
        bindPresenterWidget(AwsIdentityPresenter.class, AwsIdentityView.class, AwsIdentityViewImpl.class);
    }
}
