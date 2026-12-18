/*
 * Copyright 2019 Crown Copyright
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

package stroom.pipeline.refdata.store;

import stroom.pipeline.refdata.RefDataValueSegmentConsumer;

import com.google.inject.Binder;
import com.google.inject.multibindings.MapBinder;

public class SegmentConsumerBinder {

    private final MapBinder<SegmentConsumerId, RefDataValueSegmentConsumer.Factory> mapBinder;

    private SegmentConsumerBinder(final Binder binder) {
        mapBinder = MapBinder.newMapBinder(binder,
                SegmentConsumerId.class,
                RefDataValueSegmentConsumer.Factory.class);
    }

    public static SegmentConsumerBinder create(final Binder binder) {
        return new SegmentConsumerBinder(binder);
    }

    public <F extends RefDataValueSegmentConsumer.Factory> SegmentConsumerBinder bind(final byte id,
                                                                                            final Class<F> handler) {
        mapBinder.addBinding(new SegmentConsumerId(id)).to(handler);
        return this;
    }
}
