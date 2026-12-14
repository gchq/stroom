/*
 * Copyright 2020 Crown Copyright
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

package stroom.aws.s3.impl;

import stroom.aws.s3.shared.S3ConfigDoc;
import stroom.docstore.api.DocumentStoreBinder;
import stroom.util.guice.RestResourcesBinder;

import com.google.inject.AbstractModule;

public class S3ConfigHandlerModule extends AbstractModule {

    @Override
    protected void configure() {
        DocumentStoreBinder.create(binder())
                .bindHandlers(S3ConfigDoc.TYPE, S3ConfigStoreImpl.class);

        RestResourcesBinder.create(binder())
                .bind(S3ConfigResourceImpl.class)
                .bind(AwsResourceImpl.class);
    }
}
