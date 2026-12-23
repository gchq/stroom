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

package stroom.mcp.impl.tools.manual;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestParsedCacheKey {

    @Test
    void theKeyIsTheDocsUuidItsTextsHashAndTheCurrentRules() {
        final ParsedCacheKey key = ParsedCacheKey.of("uuid-1", "abc");

        assertThat(key.textSha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(key.extractionVersion()).isEqualTo(ManualExtraction.VERSION);
        assertThat(key.isCurrentVersion()).isTrue();
        assertThat(ParsedCacheKey.fromJson(key.toJson())).isEqualTo(key);
    }

    @Test
    void aChangedTextOrOlderRulesMakeAnotherKey() {
        final ParsedCacheKey key = ParsedCacheKey.of("uuid-1", "abc");

        assertThat(ParsedCacheKey.of("uuid-1", "abd")).isNotEqualTo(key);
        final ParsedCacheKey older = new ParsedCacheKey("uuid-1", key.textSha256(), ManualExtraction.VERSION - 1);
        assertThat(older).isNotEqualTo(key);
        assertThat(older.isCurrentVersion()).isFalse();
    }

    @Test
    void aKeyWithoutItsDocOrHashIsRefused() {
        assertThatThrownBy(() -> new ParsedCacheKey("", "ab", 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ParsedCacheKey("u", null, 1)).isInstanceOf(IllegalArgumentException.class);
    }
}
