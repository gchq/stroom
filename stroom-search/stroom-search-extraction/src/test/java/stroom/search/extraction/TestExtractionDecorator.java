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

package stroom.search.extraction;

import stroom.index.shared.IndexConstants;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.ExtractionDecorator.CheckedField;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestExtractionDecorator {

    private static final FieldIndex FIELD_INDEX = new FieldIndex();
    private static final int EVENT_ID = FIELD_INDEX.create(IndexConstants.EVENT_ID);
    private static final int COUNT = FIELD_INDEX.create("Count");
    private static final int USER = FIELD_INDEX.create("UserId");
    // Count is stored in the index, UserId isn't.
    private static final List<CheckedField> CHECKED = List.of(
            new CheckedField("Count", COUNT, true),
            new CheckedField("UserId", USER, false));

    // A field the pipeline doesn't give is taken from the values the index stored for the row's event.
    @Test
    void anExtractedRowIsGivenTheStoredValueOfItsEvent() {
        final Val[] row = row(ValLong.create(7));
        final Val[] stored = storedOf(row, Map.of(7L, stored(ValLong.create(5))));

        assertThat(ExtractionDecorator.withStored(row, stored, CHECKED)[COUNT]).isEqualTo(ValLong.create(5));
    }

    // A stored field that the event has no value of is null, so the check reads it as null.
    @Test
    void aStoredFieldWithNoValueIsNull() {
        final Val[] row = row(ValLong.create(7));
        final Val[] stored = storedOf(row, Map.of(7L, stored(null)));

        final Val[] checked = ExtractionDecorator.withStored(row, stored, CHECKED);

        assertThat(checked[COUNT]).isEqualTo(ValNull.INSTANCE);
        assertThat(checked[USER]).isNull();
    }

    // Where the pipeline doesn't give the event id, the stored values can't be found, so a field that the row has
    // no value of stays missing and the row is kept unchecked, rather than being checked as null and left out.
    @Test
    void anExtractedRowWithNoEventIdKeepsItsMissingFieldsMissing() {
        final Val[] row = row(null);
        final Val[] stored = storedOf(row, Map.of(7L, stored(ValLong.create(5))));

        assertThat(stored).isNull();
        assertThat(ExtractionDecorator.withStored(row, stored, CHECKED)[COUNT]).isNull();
    }

    // A value that the pipeline gives is kept.
    @Test
    void anExtractedValueIsKept() {
        final Val[] row = row(ValLong.create(7));
        row[USER] = ValString.create("bob");
        final Val[] stored = storedOf(row, Map.of(7L, stored(ValLong.create(5))));

        assertThat(ExtractionDecorator.withStored(row, stored, CHECKED)[USER]).isEqualTo(ValString.create("bob"));
    }

    private static Val[] row(final Val eventId) {
        final Val[] row = new Val[FIELD_INDEX.size()];
        row[EVENT_ID] = eventId;
        return row;
    }

    private static Val[] stored(final Val count) {
        final Val[] stored = new Val[FIELD_INDEX.size()];
        stored[COUNT] = count;
        return stored;
    }

    private static Val[] storedOf(final Val[] row, final Map<Long, Val[]> storedValues) {
        return ExtractionDecorator.storedOf(row, storedValues, FIELD_INDEX);
    }
}
