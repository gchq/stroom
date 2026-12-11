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

package stroom.data.store.impl;

import stroom.meta.shared.Meta;

import event.logging.BaseObject;
import event.logging.ImportEventAction;
import event.logging.MultiObject;
import event.logging.OtherObject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestDataResourceImpl {

    private static final Function<Object, BaseObject> CONVERTER = object -> {
        final Meta meta = (Meta) object;
        return OtherObject.builder()
                .withType("Data")
                .withId(String.valueOf(meta.getId()))
                .withName(meta.getFeedName())
                .build();
    };

    @Test
    void testWithDestinationStreams() {
        final ImportEventAction importEventAction = createImportEventAction();
        final List<Meta> streams = List.of(
                Meta.builder().id(1).feedName("FEED_A").build(),
                Meta.builder().id(2).feedName("FEED_B").build());

        final ImportEventAction result = DataResourceImpl.withDestinationStreams(
                importEventAction,
                streams,
                CONVERTER);

        assertThat(result.getDestination().getObjects())
                .extracting(object -> ((OtherObject) object).getId(),
                        object -> ((OtherObject) object).getName())
                .containsExactly(
                        tuple("1", "FEED_A"),
                        tuple("2", "FEED_B"));
        // The request is still recorded as the source.
        assertThat(result.getSource().getObjects())
                .extracting(object -> ((OtherObject) object).getName())
                .containsExactly("test.zip");
        // The original is left alone.
        assertThat(importEventAction.getDestination())
                .isNull();
    }

    @Test
    void testWithDestinationStreams_noStreams() {
        final ImportEventAction importEventAction = createImportEventAction();

        final ImportEventAction result = DataResourceImpl.withDestinationStreams(
                importEventAction,
                List.of(),
                CONVERTER);

        assertThat(result.getDestination().getObjects())
                .isEmpty();
    }

    private static ImportEventAction createImportEventAction() {
        return ImportEventAction.builder()
                .withSource(MultiObject.builder()
                        .addObject(OtherObject.builder()
                                .withType("UploadDataRequest")
                                .withName("test.zip")
                                .build())
                        .build())
                .build();
    }
}
