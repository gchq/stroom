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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ModelSideCalls;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class TestPlacementVetting {

    @Test
    void aVerdictIsReadWhateverItsCaseAndAnUnknownOneIsNone() {
        assertThat(PlacementVetting.Kind.of(" Reject ")).isEqualTo(PlacementVetting.Kind.REJECT);
        assertThat(PlacementVetting.Kind.of("CHECK")).isEqualTo(PlacementVetting.Kind.CHECK);
        assertThat(PlacementVetting.Kind.of("unsure")).isNull();
        assertThat(PlacementVetting.Kind.of(null)).isNull();
    }

    @Test
    void aFixedValueIsAskedAsOneAndATypeNotInTheCatalogueByItsTypeIdAlone() {
        final String question = PlacementVetting.question(List.of(
                new PlacementVetting.Asked(1, "Gone-Type", Map.of("path", "Outcome/Success", "value", "false")),
                new PlacementVetting.Asked(2, "Gone-Type", Map.of("path", "User/Id", "field", "Who"))), null, null);

        assertThat(question).isEqualTo("""
                Event type Gone-Type:
                id 1: fixed value false -> Outcome/Success
                id 2: field Who -> User/Id""");
    }

    @Test
    void nothingIsAskedWhereThereIsNothingToVetOrNoSideCalls() {
        final AtomicInteger asked = new AtomicInteger();
        final ModelSideCalls sideCalls = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "the test model";
            }

            @Override
            public Answer ask(final Question question) {
                asked.incrementAndGet();
                return new Answer("[]", 0, 0);
            }
        };

        assertThat(PlacementVetting.vetted(sideCalls, "build-none", null, null, Map.of())).isEmpty();
        assertThat(PlacementVetting.vetted(null, "build-none", null, null,
                Map.of("T", List.of(Map.of("path", "User/Id", "field", "Who"))))).isEmpty();
        assertThat(asked).hasValue(0);
    }
}
