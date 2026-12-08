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

package stroom.dataconnection.impl;

import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValNull;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class TestRowValueFunctionFactory {

    @Test
    void conditionIsGivenTheValueAsTheRowHoldsIt() {
        final Val date = ValDate.create(LocalDate.of(2024, 1, 2));
        final RowValueFunctionFactory factory = new RowValueFunctionFactory(1, FieldType.DATE);

        assertThat(factory.createValExtractor().apply(new Val[]{ValNull.INSTANCE, date})).isSameAs(date);
        assertThat(factory.createValExtractor().apply(new Val[]{ValNull.INSTANCE})).isEqualTo(ValNull.INSTANCE);
    }

    // A day is matched by a term of a date as its midnight in UTC, as a date column was before it was a day.
    @Test
    void dayIsItsMidnightInUtc() {
        final RowValueFunctionFactory factory = new RowValueFunctionFactory(0, FieldType.DAY);

        assertThat(factory.createDateExtractor().apply(new Val[]{ValDate.create(LocalDate.of(2024, 2, 29))}))
                .isEqualTo(1_709_164_800_000L);
    }
}
