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

import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueDiff;
import stroom.ai.impl.tools.catalogue.CatalogueValidation.Problem;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.Condition;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A set's summary (decided by the user 2026-11-20, for every confidence): grouped by what happened, a few TypeIds
/// each with their records, then those worth a look by a generic rule, the amended and the doubtful among them.
class TestCatalogueSummary {

    private static final String DOC = "'acme source notes'";

    @Test
    void eventTypesAreGroupedByTheirActionElementWithTheirRecords() {
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                type("Process-Request", "Process", null),
                type("Authenticate-Logoff", "Authenticate", "Logoff"));
        final CatalogueCheckResult check = check(set, Map.of("Authenticate-Logon", 8, "Process-Request", 3,
                "Authenticate-Logoff", 5));

        final List<CatalogueSummary.Group> groups = CatalogueSummary.groups(set, check);

        assertThat(groups).extracting(CatalogueSummary.Group::whatHappened).containsExactly("Authenticate",
                "Process");
        assertThat(groups.getFirst().types()).extracting(EventType::typeId).containsExactly("Authenticate-Logon",
                "Authenticate-Logoff");
        assertThat(groups.getFirst().records()).isEqualTo(13);
        assertThat(CatalogueSummary.summary(set, check, DOC))
                .startsWith("**3 high-confidence event types**, by what happened. Each one, row by row, is in the "
                            + "source notes 'acme source notes'; ask about any of them in the chat.")
                .contains("- Authenticate: 2 event types, 13 records; Authenticate-Logon (8), Authenticate-Logoff (5)")
                .contains("- Process: 1 event type, 3 records; Process-Request (3)")
                .contains("Worth a look: none.")
                .doesNotContain(CatalogueTables.SET_HEADER);
    }

    @Test
    void anEventTypeWorthALookIsOnlyInTheTableNotInTheListByWhatHappenedToo() {
        // Chat 192: four of seven high-confidence event types were in the list by what happened and again in the
        // table of those worth a look below it.
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                withoutDescription(type("Authenticate-Logoff", "Authenticate", "Logoff")),
                type("Process-Request", "Process", null));
        final CatalogueCheckResult check = check(set, Map.of("Authenticate-Logon", 8, "Authenticate-Logoff", 5,
                "Process-Request", 3));

        final String summary = CatalogueSummary.summary(set, check, DOC);

        assertThat(summary)
                .startsWith("**3 high-confidence event types**, by what happened; the 1 worth a look is in the "
                            + "table below, not in this list.")
                .contains("- Authenticate: 1 event type, 8 records; Authenticate-Logon (8)")
                .contains("- Process: 1 event type, 3 records; Process-Request (3)")
                .contains("| `Authenticate-Logoff`");
        assertThat(summary.lines().filter(line -> line.startsWith("- ")))
                .noneMatch(line -> line.contains("Authenticate-Logoff"));
    }

    @Test
    void whenEveryEventTypeIsWorthALookTheyAreOnlyInTheTable() {
        final List<EventType> set = List.of(withoutDescription(type("Authenticate-Logon", "Authenticate", "Logon")),
                withoutDescription(type("Process-Request", "Process", null)));

        final String summary = CatalogueSummary.summary(set, check(set, Map.of("Authenticate-Logon", 8,
                "Process-Request", 3)), DOC);

        assertThat(summary).startsWith("**2 high-confidence event types**, by what happened; all 2 are worth a "
                                       + "look, in the table below.");
        assertThat(summary.lines()).noneMatch(line -> line.startsWith("- "));
    }

    @Test
    void aLargeGroupNamesItsCommonestTypeIdsAndCountsTheRest() {
        final List<EventType> set = new ArrayList<>();
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (int k = 0; k < 40; k++) {
            final String typeId = "Process-Code%02d".formatted(k);
            set.add(type(typeId, "Process", null));
            counts.put(typeId, k == 7
                    ? 50
                    : 2);
        }

        assertThat(CatalogueSummary.summary(set, check(set, counts), DOC))
                .contains("- Process: 40 event types, 128 records; e.g. Process-Code07 (50), Process-Code00 (2), "
                          + "Process-Code01 (2) and 37 more");
    }

    @Test
    void eventTypesWorthALookAreListedRowByRowSayingWhy() {
        final List<EventType> set = new ArrayList<>();
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (int k = 0; k < 8; k++) {
            set.add(type("Authenticate-Logon%d".formatted(k), "Authenticate", "Logon"));
            counts.put("Authenticate-Logon%d".formatted(k), 4);
        }
        set.add(type("Authenticate-Reset", "Authenticate", "Other"));
        counts.put("Authenticate-Reset", 4);
        set.add(type("Export-Report", "Export", null));
        counts.put("Export-Report", 1);
        set.add(type("Delete-Records", "Delete", null));
        // From documentation: not in the sample.
        counts.put("Delete-Records", 0);
        set.add(withoutDescription(type("Unknown-Thing", "Process", null)));
        counts.put("Unknown-Thing", 2);
        set.add(type("Process-Nothing", null, null));
        counts.put("Process-Nothing", 1);

        final List<CatalogueSummary.Unusual> unusual = CatalogueSummary.unusual(set, check(set, counts));

        assertThat(unusual).extracting(one -> one.type().typeId()).containsExactly("Authenticate-Reset",
                "Export-Report", "Delete-Records", "Unknown-Thing", "Process-Nothing");
        assertThat(whyOf(unusual, "Authenticate-Reset")).containsExactly("its action is Other");
        assertThat(whyOf(unusual, "Export-Report")).containsExactly("the only one under Export");
        assertThat(whyOf(unusual, "Delete-Records")).containsExactly("no record of it in the sample",
                "the only one under Delete");
        assertThat(whyOf(unusual, "Unknown-Thing")).containsExactly("its TypeId's verb is Unknown",
                "the only one under Process", "no description of its own");
        assertThat(whyOf(unusual, "Process-Nothing")).containsExactly(
                "no action element: its records are written as Unknown");

        final String summary = CatalogueSummary.summary(set, check(set, counts), DOC);
        assertThat(summary).contains("**Worth a look** (5 event types):", CatalogueSummary.UNUSUAL_HEADER,
                "| `Delete-Records` Delete Records | every record | 0 (not in the sample) | Delete | no record of it "
                + "in the sample; the only one under Delete |");
    }

    @Test
    void dataFieldsToAccountForAreTheAgentsNeverTheUsersNorARefusal() {
        // Decision 6 (2026-12-01): the agent accounts for each Data field; the user's form isn't told of them, and
        // nothing is refused (before: "most of its fields are kept as Data" was a note in the user's form).
        final List<EventType> set = List.of(type("View-MailItems", "View", null), type("Send-Mail", "Send", null));
        final CatalogueCheckResult plain = check(set, Map.of("View-MailItems", 3, "Send-Mail", 3));
        final CatalogueCheckResult check = new CatalogueCheckResult(plain.counts(), List.of(), plain.uncatalogued(),
                plain.unparsed(), List.of(), List.of(), List.of(), plain.order(), List.of(), Map.of(
                "View-MailItems", new CatalogueCheckResult.Typing(2, 17, Map.of(), 0,
                        new CatalogueCheckResult.DataToAccount(List.of("event.ClientIP (3/3, e.g. '10.0.0.1')"),
                                List.of(), List.of())),
                "Send-Mail", new CatalogueCheckResult.Typing(6, 3, Map.of(), 3, null)));

        assertThat(check.refused()).isFalse();
        assertThat(CatalogueSummary.unusual(set, check)).isEmpty();
    }

    @Test
    void whatTheCheckFindsWorthALookIsListedNeverARefusal() {
        // Chat 182: Move-MailToDeletedItems written as Update.
        final List<EventType> set = List.of(type("Move-MailToDeletedItems", "Update", null),
                type("Send-Mail", "Send", null));
        final CatalogueCheckResult plain = check(set, Map.of("Move-MailToDeletedItems", 3, "Send-Mail", 3));
        final String said = "its TypeId's verb Move is an action element of its own, but its records are written as "
                            + "Update";
        final CatalogueCheckResult check = new CatalogueCheckResult(plain.counts(), List.of(), plain.uncatalogued(),
                plain.unparsed(), List.of(), List.of(), List.of(), plain.order(), List.of(), Map.of(),
                List.of(new Problem("Move-MailToDeletedItems", -1, said)));

        assertThat(check.refused()).isFalse();
        assertThat(CatalogueSummary.unusual(set, check)).singleElement().satisfies(one -> {
            assertThat(one.type().typeId()).isEqualTo("Move-MailToDeletedItems");
            assertThat(one.why()).containsExactly(said);
        });
    }

    @Test
    void aLoneActionElementIsWorthALookOnlyInALargeSet() {
        // In a small set every element is lone, and the summary names each type already.
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                type("Authenticate-Logoff", "Authenticate", "Logoff"), type("Export-Report", "Export", null));

        assertThat(CatalogueSummary.unusual(set, check(set, Map.of("Authenticate-Logon", 1, "Authenticate-Logoff",
                1, "Export-Report", 1)))).isEmpty();
    }

    @Test
    void aDropRuleIsGroupedApart() {
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                dropped(type("Heartbeats", "Process", null)));
        final CatalogueCheckResult check = check(set, Map.of("Authenticate-Logon", 2, "Heartbeats", 9));

        assertThat(CatalogueSummary.groups(set, check)).extracting(CatalogueSummary.Group::whatHappened)
                .containsExactly("Authenticate", "drop rules (not translated)");
        assertThat(CatalogueSummary.unusual(set, check)).singleElement().satisfies(one -> assertThat(one.why())
                .containsExactly("a drop rule: its records are left untranslated"));
    }

    // Seen in testing: "How is Drop-PEGAOperational an event type, sounds like a rule".
    @Test
    void dropRulesAreCountedApartAndListedInTheirOwnSectionNotAsEventTypes() {
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                type("Authenticate-Logoff", "Authenticate", "Logoff"),
                dropped(type("Operational logging", "Process", null)));
        final CatalogueCheckResult check = check(set, Map.of("Authenticate-Logon", 2, "Authenticate-Logoff", 1,
                "Operational logging", 4_380));

        final String summary = CatalogueSummary.summary(set, check, DOC);

        assertThat(summary)
                .startsWith("**2 high-confidence event types and 1 drop rule**, by what happened. Each one, row by "
                            + "row, is in the source notes 'acme source notes'")
                .contains("- Authenticate: 2 event types, 3 records")
                .contains("**Drop rules (not translated)** (1): their records are left untranslated, no event "
                          + "written.")
                .contains("- `Operational logging` Operational logging: recognised by every record; 4380 records")
                .contains("Worth a look: none.");
        assertThat(summary.lines().filter(line -> line.startsWith("|"))).isEmpty();
        assertThat(CatalogueSummary.summary(List.of(set.getLast()), check, DOC))
                .startsWith("**1 high-confidence drop rule**. Each one")
                .doesNotContain("Worth a look");
        assertThat(CatalogueSummary.counted(set)).isEqualTo("2 event types and 1 drop rule");
        assertThat(CatalogueSummary.counted(1, 2)).isEqualTo("1 event type and 2 drop rules");
        assertThat(CatalogueSummary.counted(0, 1)).isEqualTo("1 drop rule");
        assertThat(CatalogueSummary.counted(3, 0)).isEqualTo("3 event types");
    }

    @Test
    void manyWorthALookAreListedUpToALimitAndTheRestCounted() {
        final List<EventType> set = new ArrayList<>();
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (int k = 0; k < 40; k++) {
            set.add(type("Authenticate-Doc%02d".formatted(k), "Authenticate", "Logon"));
            counts.put("Authenticate-Doc%02d".formatted(k), 0);
        }

        final String summary = CatalogueSummary.summary(set, check(set, counts), DOC);

        assertThat(summary.lines().filter(line -> line.startsWith("| `Authenticate-Doc"))).hasSize(
                CatalogueSummary.MOST_LISTED);
        assertThat(summary).endsWith("And 30 more worth a look, in the source notes 'acme source notes'.");
    }

    @Test
    void threeHundredEventTypesAreSummarisedShort() {
        final List<EventType> set = new ArrayList<>();
        final Map<String, Integer> counts = new LinkedHashMap<>();
        final List<String> elements = List.of("Authenticate", "Process", "Update", "Create", "Delete", "View");
        for (int k = 0; k < 300; k++) {
            final String typeId = "%s-Code%03d".formatted(elements.get(k % elements.size()), k);
            set.add(type(typeId, elements.get(k % elements.size()), null));
            counts.put(typeId, 2);
        }

        final String summary = CatalogueSummary.summary(set, check(set, counts), DOC);

        assertThat(summary.length()).as("well under the 40,000 characters a client takes: %s", summary)
                .isLessThan(2_000);
        assertThat(summary).contains("- Authenticate: 50 event types, 100 records; e.g. Authenticate-Code000 (2)");
    }

    @Test
    void aMediumSetIsASummaryTooEveryOneWorthALookSayingWhyItIsDoubtful() {
        // Decided by the user 2026-11-20: medium and low sets are summaries as the high one is.
        final List<EventType> set = new ArrayList<>();
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (int k = 0; k < 14; k++) {
            final String typeId = "Process-Code%02d".formatted(k);
            set.add(confident(type(typeId, "Process", null), "medium"));
            counts.put(typeId, 3);
        }
        set.add(doubted(confident(type("Update-Password", "Update", null), "medium"), "only in the vendor's docs"));
        counts.put("Update-Password", 0);
        set.add(saidOne(confident(type("Process-Batch", "Process", null), "medium"),
                "every batch is translated alike"));
        counts.put("Process-Batch", 5);

        final String summary = CatalogueSummary.summary(set, check(set, counts), DOC);
        final List<CatalogueSummary.Unusual> worth = CatalogueSummary.worthALook(set, check(set, counts),
                CatalogueSummary.Amendments.NONE);

        // Said as the agent's doubt, each with why (decided by the user 2026-12-07).
        assertThat(summary).startsWith("**16 event types the agent isn't sure of**, by what happened: each is worth a "
                                       + "look below, with why.")
                // The ten in the table aren't in the list too: the other six are.
                .contains("- Process: 6 event types, 18 records")
                .contains("**Worth a look** (16 event types):")
                .doesNotContain(CatalogueTables.SET_HEADER + "\n")
                .endsWith("And 6 more worth a look, in the source notes 'acme source notes'.");
        assertThat(summary.lines().filter(line -> line.startsWith("| `"))).hasSize(CatalogueSummary.MOST_LISTED);
        // Those the agent's doubt or a rule picks out first, then those doubtful by their confidence alone.
        assertThat(worth).extracting(one -> one.type().typeId()).startsWith("Update-Password", "Process-Batch",
                "Process-Code00");
        assertThat(whyOf(worth, "Update-Password")).containsExactly("only in the vendor's docs",
                "no record of it in the sample", "the only one under Update");
        assertThat(whyOf(worth, "Process-Batch")).containsExactly("medium confidence",
                "one event type because every batch is translated alike");
        // One recorded before a doubt was needed: its confidence alone.
        assertThat(whyOf(worth, "Process-Code03")).containsExactly("medium confidence");
    }

    @Test
    void aDoubtedRowShowsItsDoubtAndWhyItIsOneOnlyWhereThatAddsToHowItIsRecognised() {
        // Decided by the user 2026-12-07 (chats 214 and 216: "medium confidence; one event type because Operation
        // Send" beside a row recognised by Operation = Send).
        final EventType plain = saidOne(doubted(confident(recognised(type("View-MailItems", "View", null),
                        List.of(new Way(List.of(equalTo("Operation", "MailItemsAccessed")), List.of()))), "medium"),
                "the vendor's docs don't say whether it covers sync"), "Operation MailItemsAccessed");
        final EventType twoWays = saidOne(doubted(confident(recognised(type("Send-Mail", "Send", null),
                        List.of(new Way(List.of(equalTo("Operation", "Send")), List.of()),
                                new Way(List.of(equalTo("Operation", "SendAs")), List.of()))), "medium"),
                "SendAs may be a delegate's"), "both send a message");
        final List<EventType> set = List.of(plain, twoWays);
        final Map<String, Integer> counts = Map.of("View-MailItems", 4, "Send-Mail", 3);

        final String summary = CatalogueSummary.summary(set, check(set, counts), DOC);
        final List<CatalogueSummary.Unusual> worth = CatalogueSummary.worthALook(set, check(set, counts),
                CatalogueSummary.Amendments.NONE);

        assertThat(summary).startsWith("**2 event types the agent isn't sure of**")
                .contains(" | the vendor's docs don't say whether it covers sync |")
                .doesNotContain("medium confidence", "doubtful");
        assertThat(whyOf(worth, "View-MailItems"))
                .containsExactly("the vendor's docs don't say whether it covers sync");
        assertThat(whyOf(worth, "Send-Mail")).containsExactly("SendAs may be a delegate's",
                "one event type because both send a message");
    }

    @Test
    void theEventTypesAmendedSinceTheSetWasShownAreListedFirstSayingWhatChanged() {
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                type("Authenticate-Logoff", "Authenticate", "Logoff"));
        final CatalogueSummary.Amendments amendments = CatalogueSummary.Amendments.NONE
                .with(new CatalogueDiff.Diff(List.of(), List.of(new CatalogueDiff.Changed("Authenticate-Logoff",
                        List.of("title"))), List.of("Authenticate-Timeout"), false))
                .with(new CatalogueDiff.Diff(List.of(), List.of(new CatalogueDiff.Changed("Authenticate-Logoff",
                        List.of("recognised by", "title"))), List.of(), false));

        final String summary = CatalogueSummary.summary(set, check(set, Map.of("Authenticate-Logon", 2,
                "Authenticate-Logoff", 2)), DOC, amendments);

        assertThat(summary).contains("Removed since shown: Authenticate-Timeout.",
                "**Worth a look** (1 event type):",
                "| `Authenticate-Logoff` Authenticate Logoff | every record | 2 | Authenticate Logoff | changed since "
                + "shown: title, recognised by |");
        // Kept in the confirmation's marks between calls.
        assertThat(CatalogueSummary.Amendments.fromJson(amendments.toJson())).isEqualTo(amendments);
    }

    @Test
    void anEventTypeAddedThenRemovedByAmendmentsWasNeverThere() {
        final CatalogueSummary.Amendments amendments = CatalogueSummary.Amendments.NONE
                .with(new CatalogueDiff.Diff(List.of("Update-Password"), List.of(), List.of(), false))
                .with(new CatalogueDiff.Diff(List.of(), List.of(), List.of("Update-Password"), false));

        assertThat(amendments.none()).isTrue();
        assertThat(CatalogueSummary.Amendments.NONE.with(new CatalogueDiff.Diff(List.of("Update-Password"),
                List.of(), List.of(), false)).of("update-password")).containsExactly("added");
    }

    private static List<String> whyOf(final List<CatalogueSummary.Unusual> unusual, final String typeId) {
        return unusual.stream()
                .filter(one -> typeId.equals(one.type().typeId()))
                .findFirst()
                .orElseThrow()
                .why();
    }

    // A high-confidence event type recognised by every record (the summary reads its meaning, not its conditions).
    private static EventType type(final String typeId, final String eventDetail, final String action) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId.replace('-', ' '))
                .description("Test: " + typeId)
                .eventDetail(eventDetail)
                .action(action)
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
    }

    private static EventType confident(final EventType type, final String confidence) {
        return type.copy()
                .confidence(confidence)
                .build();
    }

    private static EventType recognised(final EventType type, final List<Way> ways) {
        return type.copy()
                .recognisedBy(ways)
                .build();
    }

    private static Condition equalTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }

    private static EventType doubted(final EventType type, final String doubt) {
        return type.copy()
                .doubt(doubt)
                .build();
    }

    private static EventType saidOne(final EventType type, final String because) {
        return type.copy()
                .oneTypeBecause(because)
                .build();
    }

    private static EventType withoutDescription(final EventType type) {
        return type.copy()
                .description(null)
                .build();
    }

    private static EventType dropped(final EventType type) {
        return type.copy()
                .drop(true)
                .build();
    }

    private static CatalogueCheckResult check(final List<EventType> set, final Map<String, Integer> records) {
        final Map<String, CatalogueCheckResult.Count> counts = new LinkedHashMap<>();
        records.forEach((typeId, count) -> counts.put(typeId, new CatalogueCheckResult.Count(count, List.of(count))));
        return new CatalogueCheckResult(counts, List.of(), CatalogueCheckResult.Uncatalogued.NONE,
                CatalogueCheckResult.Unparsed.NONE, List.of(), List.of(), List.of(),
                set.stream().map(EventType::typeId).toList());
    }
}
