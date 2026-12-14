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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestKindKeys {

    @Test
    void aStructuredSignatureIsKeyedByItsKindPairsSorted() {
        assertThat(KindKeys.kindKey("fields:Operation,UserId,Workload | Workload=Exchange, Operation=Send"))
                .isEqualTo("Operation=Send, Workload=Exchange");
    }

    @Test
    void aHeldKindIsNamedByItsFieldAndKey() {
        assertThat(KindKeys.kindKey("fields:event,host > event: json:level,logger_name | logger_name=x"))
                .isEqualTo("event.logger_name=x");
    }

    @Test
    void aSignatureWithNoKindPairHasNoKindKey() {
        assertThat(KindKeys.kindKey("fields:a,b")).isNull();
        assertThat(KindKeys.kindKey("text:sshd|Accepted <*> for <*>")).isNull();
    }

    @Test
    void aKindKeysPairsAreReadBackAndOtherKeysHaveNone() {
        assertThat(KindKeys.pairs("Operation=Send, Workload=Exchange"))
                .isEqualTo(List.of("Operation=Send", "Workload=Exchange"));
        assertThat(KindKeys.pairs("fields:a,b")).isEmpty();
        assertThat(KindKeys.pairs("row:action=x")).isEmpty();
        assertThat(KindKeys.pairs("no pairs here")).isEmpty();
    }

    @Test
    void aLongFieldSignatureIsDigestedAndAShortOneKeptWhole() {
        final String wide = "fields:" + String.join(",", java.util.Collections.nCopies(60, "SomeLongFieldName"));

        assertThat(KindKeys.fieldsKey("fields:a,b")).isEqualTo("fields:a,b");
        assertThat(KindKeys.fieldsKey(wide)).contains("...#").hasSizeLessThan(KindKeys.LONGEST_KEY);
    }

    @Test
    void aKeptKindKeyCoversACoarserOneNotAFinerOne() {
        assertThat(KindKeys.covers("Operation=Send, Workload=Exchange", "Workload=Exchange")).isTrue();
        assertThat(KindKeys.covers("Workload=Exchange", "Operation=Send, Workload=Exchange")).isFalse();
        assertThat(KindKeys.covers("fields:a,b", "fields:a,b")).isTrue();
    }
}
