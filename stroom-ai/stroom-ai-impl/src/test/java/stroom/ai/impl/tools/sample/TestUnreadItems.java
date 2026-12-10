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
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestUnreadItems {

    private static final String PEGA = "Case is Viewed: ViewedBy:test.user@example.com.au, CaseID:T-3366123, "
                                       + "CaseType:TestEvent, Author's ID:ABC123";

    @Test
    void aFieldListingItemsIsSaidWithHowManyValuesAndAnExample() {
        final List<String> values = Arrays.asList(PEGA, "Case is Closed", null, "Heartbeat at 12:30:05, ok");

        assertThat(UnreadItems.note("message", values)).hasValue("'message' holds items written word:value, no "
                                                                 + "space after the colon, in 1 of 3 values (e.g. "
                                                                 + "'ViewedBy:test.user@example.com.au, "
                                                                 + "CaseID:T-3366123, CaseType:TestEvent, Author's "
                                                                 + "ID:ABC123'): no pairs reading reads such an item "
                                                                 + "(a time or an address is written so too), so they "
                                                                 + "stay in its text.");
    }

    @Test
    void valuesListingNoItemsSayNothing() {
        assertThat(UnreadItems.note("message", List.of("12:30:05, 2026-12-09T12:30:05Z", "fe80::1:2, fe80::3",
                "https://x.example/a", "C:\\Windows\\x", "ns:tag", "host:8443", "a=1, b=2", "User: x, Src: y")))
                .isEmpty();
        assertThat(UnreadItems.note("message", List.of())).isEmpty();
    }

    @Test
    void aHeldTextIsSaidByItsHeldNameAndHeldJsonNotAsText() {
        final String event = "{\"logger_name\": \"Audit\", \"message\": \"" + PEGA + "\"}";

        final List<String> notes = UnreadItems.notesOfTexts(List.of("{\"time\": \"t\", \"event\": "
                                                                    + "\"" + event.replace("\"", "\\\"") + "\"}"));

        assertThat(notes).singleElement().satisfies(note -> assertThat(note).startsWith("'event>message' holds"));
    }

    @Test
    void aRecordOfTextIsSaidAsTheRecordsText() {
        assertThat(UnreadItems.notesOfTexts(List.of("a:1, b:2", "plain words"))).singleElement()
                .satisfies(note -> assertThat(note).startsWith("'" + UnreadItems.RECORD_TEXT + "' holds")
                        .contains("in 1 of 2 values"));
    }

    @Test
    void recordsChosenAsLikelyListsSayHowManyListItemsAndNoShare() {
        assertThat(UnreadItems.notesOfChosenTexts(List.of("a:1, b:2", "c:x, d:y", "plain:x, words:y at 12:30")))
                .singleElement().satisfies(note -> assertThat(note)
                        .startsWith("'" + UnreadItems.RECORD_TEXT + "' holds items written word:value, no space after "
                                    + "the colon, in at least 3 values read (e.g. 'a:1, b:2'): ")
                        .doesNotContain(" of "));
        assertThat(UnreadItems.notesOfChosenTexts(List.of("plain words", "at 12:30:05, ok"))).isEmpty();
    }

    @Test
    void recordsAlreadyFlattenedAreSaidByTheirFieldsNames() {
        assertThat(UnreadItems.notes(List.of(Map.of("event.message", PEGA, "n", 1)))).singleElement()
                .satisfies(note -> assertThat(note).startsWith("'event.message' holds"));
    }

    @Test
    void aRecordMayListItemsWhereTwoColonsFollowALetterWithAValueAfter() {
        assertThat(UnreadItems.mayListItems(PEGA)).isTrue();
        assertThat(UnreadItems.mayListItems("{\"event\": \"{\\\"message\\\": \\\"ViewedBy:u, CaseID:T\\\"}\"}"))
                .isTrue();
        assertThat(UnreadItems.mayListItems("{\"a\":\"b\",\"c\":1}")).isFalse();
        assertThat(UnreadItems.mayListItems("at 12:30:05, https://x.example/a, C:\\Windows")).isFalse();
        assertThat(UnreadItems.mayListItems("User: x, Src: y")).isFalse();
        assertThat(UnreadItems.mayListItems("ViewedBy:u CaseID:T")).isFalse();
        assertThat(UnreadItems.mayListItems(null)).isFalse();
    }

    @Test
    void textsAreTakenAGroupAtATimeUpToTheMost() {
        assertThat(UnreadItems.takeInTurn(List.of(List.of("a1", "a2", "a3"), List.of("b1"), List.of())))
                .containsExactly("a1", "b1", "a2", "a3");
        assertThat(UnreadItems.takeInTurn(List.of())).isEmpty();

        final List<String> big = IntStream.range(0, 700).mapToObj(i -> "a" + i).toList();
        final List<String> taken = UnreadItems.takeInTurn(List.of(big, List.of("rare")));
        assertThat(taken).hasSize(UnreadItems.MAX_VALUES).contains("rare");
        assertThat(taken.subList(0, 2)).containsExactly("a0", "rare");
    }

    @Test
    @Timeout(10)
    void hostileValuesAreLookedAtInLinearTime() {
        final List<String> values = new ArrayList<>(List.of("a:1, ".repeat(40_000), "a:b".repeat(60_000) + ",",
                ", ".repeat(100_000) + "a:1", "x:" + "y".repeat(200_000) + ", z:1"));
        assertThat(UnreadItems.note("message", values)).isPresent();
    }
}
