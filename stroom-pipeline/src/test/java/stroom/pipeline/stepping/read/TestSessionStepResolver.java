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

package stroom.pipeline.stepping.read;

import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.util.shared.ElementId;
import stroom.util.shared.Indicators;
import stroom.util.shared.Severity;
import stroom.util.shared.StoredError;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestSessionStepResolver {

    private static final String PRODUCED = "produced";
    private static final String NOT_PRODUCED = "notProduced";
    private static final String MISSING = "missing";

    @Test
    void testStartupIndicatorsForAnElementWithNoEntryAreMarkedNotProduced() {
        final SharedStepData stepData = new SharedStepData(null, Map.of());

        final SharedStepData merged = SessionStepResolver.mergeStartProcessIndicators(
                stepData, Map.of(new ElementId(MISSING), indicators(MISSING)));

        final SharedElementData data = merged.getElementData(MISSING);
        assertThat(data.getIndicators().getMaxSeverity()).isEqualTo(Severity.ERROR);
        assertThat(data.isProduced())
                .as("an entry made only to carry startup errors is not an element that produced nothing")
                .isFalse();
    }

    @Test
    void testStartupIndicatorsWithNoRecordAreNotMarkedNotProduced() {
        final SharedStepData stepData = SessionStepResolver.startProcessStepData(
                Map.of(new ElementId(MISSING), indicators(MISSING)));

        final SharedElementData data = stepData.getElementData(MISSING);
        assertThat(data.getIndicators().getMaxSeverity()).isEqualTo(Severity.ERROR);
        assertThat(data.isProduced())
                .as("with no record there is nothing to produce, so stepping again will not fill the gap")
                .isTrue();
        assertThat(data.getInput()).isNull();
        assertThat(data.getOutput()).isNull();
    }

    @Test
    void testNoStartupIndicatorsAndNoRecordHasNoStepData() {
        assertThat(SessionStepResolver.startProcessStepData(Map.of())).isNull();
    }

    @Test
    void testStartupIndicatorsKeepWhetherAnElementWasProduced() {
        final SharedStepData stepData = new SharedStepData(null, Map.of(
                PRODUCED, new SharedElementData("in", "out", null, false, false, true),
                NOT_PRODUCED, SharedElementData.notProduced(null)));

        final SharedStepData merged = SessionStepResolver.mergeStartProcessIndicators(stepData, Map.of(
                new ElementId(PRODUCED), indicators(PRODUCED),
                new ElementId(NOT_PRODUCED), indicators(NOT_PRODUCED)));

        final SharedElementData produced = merged.getElementData(PRODUCED);
        assertThat(produced.isProduced()).isTrue();
        assertThat(produced.getOutput()).isEqualTo("out");
        assertThat(produced.getIndicators().getMaxSeverity()).isEqualTo(Severity.ERROR);

        final SharedElementData notProduced = merged.getElementData(NOT_PRODUCED);
        assertThat(notProduced.isProduced()).isFalse();
        assertThat(notProduced.getIndicators().getMaxSeverity()).isEqualTo(Severity.ERROR);
    }

    private Indicators indicators(final String elementId) {
        final Indicators indicators = new Indicators();
        indicators.add(new StoredError(Severity.ERROR, null, new ElementId(elementId), "failed to start"));
        return indicators;
    }
}
