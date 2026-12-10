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

package stroom.ai.impl.tools.sample;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// Where a document's records sit as its parser writes it, for a SplitFilter, and how big the one document is.
class TestRecordDepth {

    @Test
    void anXmlDocumentsEventElementsAreItsRecords() {
        final String xml = "<Events><Header><a>1</a><b>2</b></Header><Event><x/></Event><Event><x/></Event></Events>";

        assertThat(RecordDepth.ofXml(xml)).hasValueSatisfying(found -> {
            assertThat(found.depth()).isEqualTo(2);
            assertThat(found.elements()).isEqualTo(8);
        });
    }

    @Test
    void recordsDeeperInAnXmlDocumentAreFound() {
        final String xml = "<root><batch><meta/><items><item/><item/><item/></items></batch></root>";

        assertThat(RecordDepth.ofXml(xml)).hasValueSatisfying(found -> assertThat(found.depth()).isEqualTo(4));
    }

    @Test
    void aJsonArraysItemsAreItsRecordsWithOrWithoutTheRootMap() {
        final String json = "[{\"a\": 1, \"b\": \"x\"}, {\"a\": 2, \"b\": \"y\"}]";

        // addRootObject false, as create_pipeline sets it for an array: /array/map.
        assertThat(RecordDepth.ofJson(json, false)).hasValueSatisfying(found -> {
            assertThat(found.depth()).isEqualTo(2);
            assertThat(found.elements()).isEqualTo(7);
        });
        // With the root map: /map/array/map.
        assertThat(RecordDepth.ofJson(json, true)).hasValueSatisfying(found -> assertThat(found.depth())
                .isEqualTo(3));
    }

    @Test
    void aWrappedArraysItemsAndJsonLinesAreFound() {
        // An object's fields differ by key, so they are no records: the array under "Records" holds them.
        final String wrapped = "{\"Version\": 1, \"Records\": [{\"a\": 1}, {\"a\": 2}]}";
        final String lines = "{\"a\": 1, \"b\": 2}\n{\"a\": 3, \"b\": 4}\n";

        assertThat(RecordDepth.ofJson(wrapped, true)).hasValueSatisfying(found -> assertThat(found.depth())
                .isEqualTo(4));
        assertThat(RecordDepth.ofJson(lines, true)).hasValueSatisfying(found -> assertThat(found.depth())
                .isEqualTo(2));
    }

    @Test
    void textThatIsNeitherIsNothing() {
        assertThat(RecordDepth.ofXml("a,b,c")).isEmpty();
        assertThat(RecordDepth.ofJson("a,b,c", false)).isEmpty();
    }

    @Test
    void oneDocumentPastTheXsltLimitIsWarnedOfWithTheDepthToSplitAt() {
        final StringBuilder json = new StringBuilder("{\"Records\": [");
        // Each item is a map and two values: 3 elements, so past 1,000,000 in all.
        for (int i = 0; i < 340_000; i++) {
            json.append(i == 0
                    ? ""
                    : ",").append("{\"a\":").append(i).append(",\"b\":\"x\"}");
        }
        json.append("]}");

        final Map<String, Object> profile = SampleProfiler.withSplit(Map.of("format", SampleProfiler.JSON_OBJECT),
                json.toString());

        assertThat(profile).containsEntry("split_depth", 4);
        assertThat(String.valueOf(profile.get("split_warning"))).contains("maxElements", "splitDepth 4",
                "split={depth: 4}");
        // A small one has the depth only.
        assertThat(SampleProfiler.withSplit(Map.of("format", SampleProfiler.JSON_ARRAY), "[{\"a\":1},{\"a\":2}]"))
                .containsEntry("split_depth", 2).doesNotContainKey("split_warning");
    }
}
