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

package stroom.pipeline.shared;

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestSharedElementData {

    @Test
    void testElementDataIsProducedByDefault() {
        final SharedElementData data = new SharedElementData("in", "", null, false, false, false);

        assertThat(data.isProduced()).isTrue();
    }

    @Test
    void testNotProducedHasNoInputOrOutput() {
        final SharedElementData data = SharedElementData.notProduced(null);

        assertThat(data.isProduced()).isFalse();
        assertThat(data.getInput()).isNull();
        assertThat(data.getOutput()).isNull();
        assertThat(data.isHasOutput()).isFalse();
        assertThat(data.getIndicators()).isNull();
    }

    @Test
    void testNotProducedSurvivesSerialisation() {
        final String json = JsonUtil.writeValueAsString(SharedElementData.notProduced(null));

        assertThat(JsonUtil.readValue(json, SharedElementData.class).isProduced()).isFalse();
    }

    @Test
    void testProducedSurvivesSerialisation() {
        final String json = JsonUtil.writeValueAsString(
                new SharedElementData("in", "out", null, false, false, true));

        assertThat(JsonUtil.readValue(json, SharedElementData.class).isProduced()).isTrue();
    }

    @Test
    void testJsonWithoutTheFlagIsProduced() {
        // A response from a server that predates the flag only ever held elements that were produced.
        final String json = "{\"input\":\"in\",\"output\":\"out\",\"hasOutput\":true}";

        assertThat(JsonUtil.readValue(json, SharedElementData.class).isProduced()).isTrue();
    }
}
