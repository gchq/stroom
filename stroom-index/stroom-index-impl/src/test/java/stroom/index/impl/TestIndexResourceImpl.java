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

package stroom.index.impl;

import stroom.docref.DocRef;
import stroom.event.logging.api.StroomEventLoggingService;
import stroom.index.shared.AddField;
import stroom.index.shared.DeleteField;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.UpdateField;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;

import event.logging.BaseObject;
import event.logging.BaseObjectOutcome;
import event.logging.CreateEventAction;
import event.logging.DeleteEventAction;
import event.logging.Event;
import event.logging.OtherObject;
import event.logging.UpdateEventAction;
import event.logging.impl.DefaultEventLoggingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

class TestIndexResourceImpl {

    private static final DocRef INDEX = new DocRef(LuceneIndexDoc.TYPE, "index-uuid", "My index");
    private static final String FIELD_NAME = "text";

    private final List<Event> events = new ArrayList<>();
    private final IndexFieldService indexFieldService = Mockito.mock(IndexFieldService.class);
    private IndexResourceImpl indexResource;

    @BeforeEach
    void setUp() {
        // The real builder, so the events are made as in Stroom, logged here.
        final DefaultEventLoggingService capturingService = new DefaultEventLoggingService() {
            @Override
            public void log(final Event event) {
                events.add(event);
            }
        };
        final StroomEventLoggingService eventLoggingService = Mockito.mock(
                StroomEventLoggingService.class,
                Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
        doAnswer(invocation -> capturingService.loggedWorkBuilder())
                .when(eventLoggingService).loggedWorkBuilder();
        doAnswer(invocation -> describe(invocation.getArgument(0)))
                .when(eventLoggingService).convert(any(Object.class), anyBoolean());

        indexResource = new IndexResourceImpl(
                null,
                null,
                null,
                () -> indexFieldService,
                null,
                null,
                null,
                () -> eventLoggingService);
    }

    @Test
    void testUpdatingAFieldLogsItBeforeAndAfter() {
        when(indexFieldService.getIndexField(INDEX, FIELD_NAME)).thenReturn(field(0.5F));
        final UpdateField updateField = new UpdateField(INDEX, FIELD_NAME, field(0.8F));
        when(indexFieldService.updateField(updateField)).thenReturn(Boolean.TRUE);

        assertThat(indexResource.updateField(updateField))
                .isTrue();

        final UpdateEventAction update = (UpdateEventAction) singleEventAction();
        assertThat(update.getBefore().getObjects())
                .extracting(BaseObject::getName)
                .containsExactly("text threshold 0.5");
        assertThat(update.getAfter().getObjects())
                .extracting(BaseObject::getName)
                .containsExactly("text threshold 0.8");
        // An event that succeeded has no outcome.
        assertThat(update.getOutcome())
                .isNull();
    }

    @Test
    void testUpdateRefusedForWantOfPermissionIsLoggedAsAFailure() {
        final UpdateField updateField = new UpdateField(INDEX, FIELD_NAME, field(0.8F));
        doReturn(Boolean.FALSE).when(indexFieldService).updateField(updateField);

        assertThat(indexResource.updateField(updateField))
                .isFalse();

        final UpdateEventAction update = (UpdateEventAction) singleEventAction();
        assertThat(update.getOutcome().isSuccess())
                .isFalse();
        assertThat(update.getOutcome().getDescription())
                .isEqualTo("No index given, or no permission to edit it");
    }

    @Test
    void testAddingAFieldIsLogged() {
        final AddField addField = new AddField(INDEX, field(0.8F));
        when(indexFieldService.addField(addField)).thenReturn(Boolean.TRUE);

        assertThat(indexResource.addField(addField))
                .isTrue();

        assertThat(((BaseObjectOutcome) singleEventAction()))
                .isInstanceOf(CreateEventAction.class)
                .satisfies(create -> assertThat(create.getObjects())
                        .extracting(BaseObject::getName)
                        .containsExactly("text threshold 0.8"));
    }

    @Test
    void testAddingWithNoFieldIsLoggedAsAFailure() {
        final AddField addField = new AddField(INDEX, null);

        assertThat(indexResource.addField(addField))
                .isFalse();

        assertThat(((CreateEventAction) singleEventAction()).getOutcome().isSuccess())
                .isFalse();
    }

    @Test
    void testDeletingAFieldIsLogged() {
        final DeleteField deleteField = new DeleteField(INDEX, FIELD_NAME);
        when(indexFieldService.deleteField(deleteField)).thenReturn(Boolean.TRUE);

        assertThat(indexResource.deleteField(deleteField))
                .isTrue();

        assertThat(((BaseObjectOutcome) singleEventAction()))
                .isInstanceOf(DeleteEventAction.class)
                .satisfies(delete -> assertThat(delete.getObjects())
                        .extracting(BaseObject::getName)
                        .containsExactly("delete text"));
    }

    private Object singleEventAction() {
        assertThat(events)
                .hasSize(1);
        return events.getFirst().getEventDetail().getEventAction();
    }

    private static IndexFieldImpl field(final float threshold) {
        return IndexFieldImpl.builder()
                .fldName(FIELD_NAME)
                .fldType(FieldType.DENSE_VECTOR)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .similarityThreshold(threshold)
                        .build())
                .build();
    }

    private static BaseObject describe(final Object object) {
        final String name = switch (object) {
            case final AddField addField -> describeField(addField.getIndexField());
            case final UpdateField updateField -> describeField(updateField.getIndexField());
            case final DeleteField deleteField -> "delete " + deleteField.getFieldName();
            default -> String.valueOf(object);
        };
        return OtherObject.builder()
                .withName(name)
                .build();
    }

    private static String describeField(final IndexFieldImpl field) {
        if (field == null) {
            return "none";
        }
        return field.getFldName() + " threshold " + field.getDenseVectorFieldConfig().getSimilarityThreshold();
    }
}
