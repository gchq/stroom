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

package stroom.query.impl;

import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.quickfilter.shared.QuickFilterRowsRequest;
import stroom.quickfilter.shared.QuickFilterRowsResult;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestQuickFilterResourceImpl {

    // The members of a floor map's cluster, as the browser has them: a name, a type and the areas they are in.
    private static final List<Map<String, List<String>>> ROWS = List.of(
            Map.of("name", List.of("Door 1"), "type", List.of("door"), "area", List.of("Lobby", "East wing")),
            Map.of("name", List.of("Camera 2"), "type", List.of("camera"), "area", List.of("Lobby")),
            Map.of("name", List.of("Door 3"), "type", List.of("door"), "area", List.of()),
            Map.of("name", List.of("Lift"), "type", List.of("lift")));

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // Nothing typed is every row.
            "|0,1,2,3",
            "door|0,2",
            "DOOR|0,2",
            "type:camera|1",
            "area:lobby|0,1",
            // A space separates terms, so this is two, and the second is of the name.
            "area:=east wing|",
            "area:=\"east wing\"|0",
            "door or lift|0,2,3",
            "door not 3|0",
            // Not any of the areas is lobby
            "area:!lobby|2,3",
            "not area:lobby|2,3",
            "^cam|1",
            "=door*|0,2",
            "type:/^l|3"})
    void rowsThatMatch(final String filter, final String expected) {
        final QuickFilterRowsResult result = filter(filter);
        assertThat(result.getFilterError()).isNull();
        assertThat(result.getMatches()).isEqualTo(expected == null
                ? List.of()
                : Arrays.stream(expected.split(",")).map(Integer::valueOf).toList());
    }

    // A mistake is said, and no row matches.
    @Test
    void mistakeIsSaid() {
        final QuickFilterRowsResult result = filter("door and");
        assertThat(result.getMatches()).isEmpty();
        assertThat(result.getFilterError()).isNotNull();
        assertThat(result.getFilterError().getText()).isNotBlank();
    }

    private static QuickFilterRowsResult filter(final String filter) {
        return QuickFilterResourceImpl.filter(
                new QuickFilterRowsRequest(filter, List.of("name"), List.of("name", "type", "area"), ROWS),
                new ExpressionPredicateFactory());
    }
}
