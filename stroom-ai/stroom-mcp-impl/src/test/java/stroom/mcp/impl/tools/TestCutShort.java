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

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A sample stream a call's time cut short: still to read while calls make progress on it (decided by the user,
/// 2026-12-04).
class TestCutShort {

    @Test
    void aStreamFirstCutIsStillToRead() {
        final CutShort.Judged judged = CutShort.judge(null, CutShort.depth(1, 100, 0));

        assertThat(judged.asFarAsCan()).isFalse();
        assertThat(judged.entry()).containsEntry(CutShort.STALLS, 0).containsEntry(CutShort.RECORDS, 100L);
    }

    @Test
    void moreOfAnyOfItsPartsRecordsOrWindowsIsProgress() {
        final Map<String, Object> before = CutShort.judge(CutShort.judge(null, CutShort.depth(1, 100, 0)).entry(),
                CutShort.depth(1, 100, 0)).entry();
        assertThat(before).containsEntry(CutShort.STALLS, 1);

        assertThat(CutShort.judge(before, CutShort.depth(2, 100, 0)).entry()).containsEntry(CutShort.STALLS, 0);
        assertThat(CutShort.judge(before, CutShort.depth(1, 101, 0)).entry()).containsEntry(CutShort.STALLS, 0);
        assertThat(CutShort.judge(before, CutShort.depth(1, 100, 1)).entry()).containsEntry(CutShort.STALLS, 0);
    }

    @Test
    void twoCallsInARowWithNoProgressReadItAsFarAsACallCan() {
        final CutShort.Judged first = CutShort.judge(null, CutShort.depth(1, 100, 2));
        final CutShort.Judged second = CutShort.judge(first.entry(), CutShort.depth(1, 100, 2));
        // Less read than before is no progress either.
        final CutShort.Judged third = CutShort.judge(second.entry(), CutShort.depth(1, 90, 1));

        assertThat(second.asFarAsCan()).isFalse();
        assertThat(third.asFarAsCan()).isTrue();
        assertThat(third.entry()).doesNotContainKey(CutShort.STALLS).containsEntry(CutShort.RECORDS, 90L);
        assertThat(CutShort.said(third.entry())).isEqualTo("1 part(s), 90 record(s), 1 window(s)");
    }

    @Test
    void anEntryThatIsNoMapIsNone() {
        assertThat(CutShort.entry("5")).isNull();
        assertThat(CutShort.entry(null)).isNull();
    }
}
