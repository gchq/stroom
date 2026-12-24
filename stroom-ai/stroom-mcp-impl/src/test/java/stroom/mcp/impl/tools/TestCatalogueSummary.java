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

import stroom.ai.impl.tools.catalogue.CatalogueCheck;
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
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// A set's summary, for every confidence: a table by action, a few TypeIds each with their records, then those worth a
/// look by a generic rule, the amended and the doubtful among them.
class TestCatalogueSummary {

    private static final String DOC = "'acme source notes'";
    private static final String WHERE = "Each event type, row by row, is in the source notes 'acme source notes'; "
                                        + "ask about any of them in the chat.";
    private static final String HIGH_HEADER = "#### High-confidence event types";
    private static final String DOUBTED_HEADER = "#### Event types the agent isn't sure of";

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
                .startsWith(WHERE + "\n\n" + HIGH_HEADER + "\n\n")
                .contains(CatalogueSummary.BY_ACTION_HEADER + "\n| --- | --- | --- | --- |\n"
                          + "| Authenticate | `Authenticate-Logoff` Authenticate Logoff | 5 | every record |\n"
                          + "|  | `Authenticate-Logon` Authenticate Logon | 8 | every record |\n"
                          + "| Process | `Process-Request` Process Request | 3 | every record |")
                .doesNotContain("Translated as")
                .contains("Worth a look: none.")
                .doesNotContain(CatalogueTables.SET_HEADER);
    }

    @Test
    void anEventTypeWorthALookIsOnlyInItsTableNotInTheTableByActionToo() {
        // An event type worth a look is in the table of those worth a look only, not again in the list by what happened
        // above it.
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                withoutDescription(type("Authenticate-Logoff", "Authenticate", "Logoff")),
                type("Process-Request", "Process", null));
        final CatalogueCheckResult check = check(set, Map.of("Authenticate-Logon", 8, "Authenticate-Logoff", 5,
                "Process-Request", 3));

        final String summary = CatalogueSummary.summary(set, check, DOC);

        assertThat(summary)
                .startsWith(WHERE + "\n\n" + HIGH_HEADER)
                .contains("| Authenticate | `Authenticate-Logon` Authenticate Logon | 8 |")
                .contains("| Process | `Process-Request` Process Request | 3 |")
                .contains("| Authenticate | `Authenticate-Logoff` Authenticate Logoff | 5 | every record | no "
                          + "description of its own |");
        assertThat(actionRows(summary)).hasSize(2).noneMatch(line -> line.contains("`Authenticate-Logoff`"));
    }

    @Test
    void whenEveryEventTypeIsWorthALookTheyAreOnlyInTheTable() {
        final List<EventType> set = List.of(withoutDescription(type("Authenticate-Logon", "Authenticate", "Logon")),
                withoutDescription(type("Process-Request", "Process", null)));

        final String summary = CatalogueSummary.summary(set, check(set, Map.of("Authenticate-Logon", 8,
                "Process-Request", 3)), DOC);

        // The confidence header still, but no table by action: every one is in the table worth a look (otherwise the
        // set's confidence goes unsaid).
        assertThat(summary).startsWith(WHERE + "\n\n" + HIGH_HEADER + "\n\n#### Worth a look (2 high-confidence "
                                       + "event types)")
                .doesNotContain(CatalogueSummary.BY_ACTION_HEADER + "\n");
        assertThat(worthALookRows(summary)).hasSize(2);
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
                .contains("| Process | `Process-Code00` Process Code00 | 2 | every record |\n"
                          + "|  | `Process-Code01` Process Code01 | 2 | every record |")
                .contains("|  | and 35 more | 118 |  |");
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
        assertThat(summary).contains("#### Worth a look (5 high-confidence event types)",
                CatalogueSummary.UNUSUAL_HEADER,
                "| Delete | `Delete-Records` Delete Records | 0 (not in the sample) | every record | no record of it "
                + "in the sample; the only one under Delete |");
    }

    @Test
    void dataFieldsToAccountForAreTheAgentsNeverTheUsersNorARefusal() {
        // The agent accounts for each Data field; the user's form isn't told of them, and nothing is refused (rather
        // than a note in the user's form that "most of its fields are kept as Data").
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
    void theEventTypesConfirmedAlreadyAreSaidInOneLine() {
        // The user knows the form doesn't ask about them again.
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"));
        final CatalogueCheckResult check = check(set, Map.of("Authenticate-Logon", 8));

        assertThat(CatalogueSummary.summary(set, check, DOC, CatalogueSummary.Amendments.NONE,
                List.of("Send-Mail", "View-Mail")))
                .contains("\n\nAlready confirmed, not asked again: 2 (Send-Mail, View-Mail).\n\n");
        assertThat(CatalogueSummary.summary(set, check, DOC)).doesNotContain("Already confirmed");
        final List<String> many = IntStream.rangeClosed(1, 12).mapToObj(n -> "Type-" + n).toList();
        assertThat(CatalogueSummary.alreadyConfirmed(many)).isEqualTo("Already confirmed, not asked again: 12 "
                                                                      + "(Type-1, Type-2, Type-3, Type-4, Type-5, "
                                                                      + "Type-6, Type-7, Type-8, Type-9, Type-10 "
                                                                      + "and 2 more).");
    }

    @Test
    void whatTheCheckFindsWorthALookIsListedNeverARefusal() {
        // A TypeId whose verb is an action element of its own (Move-MailToDeletedItems) written as Update.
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

    // A drop rule isn't listed as an event type (it would read as "How is Drop-PEGAOperational an event type, sounds
    // like a rule").
    @Test
    void dropRulesAreCountedApartAndListedInTheirOwnSectionNotAsEventTypes() {
        final List<EventType> set = List.of(type("Authenticate-Logon", "Authenticate", "Logon"),
                type("Authenticate-Logoff", "Authenticate", "Logoff"),
                dropped(type("Operational logging", "Process", null)));
        final CatalogueCheckResult check = check(set, Map.of("Authenticate-Logon", 2, "Authenticate-Logoff", 1,
                "Operational logging", 4_380));

        final String summary = CatalogueSummary.summary(set, check, DOC);

        assertThat(summary)
                .startsWith(WHERE + "\n\n" + HIGH_HEADER)
                .contains("| Authenticate | `Authenticate-Logoff` Authenticate Logoff | 1 | every record |")
                .contains("#### Drop rules (not translated) (1)\n\nTheir records are left untranslated, no event "
                          + "written.")
                .contains("- `Operational logging` Operational logging: recognised by every record; 4380 records")
                .contains("Worth a look: none.");
        assertThat(summary).doesNotContain(CatalogueTables.SET_HEADER);
        assertThat(actionRows(summary)).hasSize(2).noneMatch(line -> line.contains("Operational logging"));
        // A set of drop rules alone: no table of event types.
        assertThat(CatalogueSummary.summary(List.of(set.getLast()), check, DOC))
                .startsWith(WHERE + "\n\n#### Drop rules (not translated) (1)")
                .doesNotContain("Worth a look", HIGH_HEADER);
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

        assertThat(worthALookRows(summary)).hasSize(CatalogueSummary.MOST_LISTED)
                .allMatch(line -> line.contains("| `Authenticate-Doc"));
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

        // Six actions, each five rows and one counting the rest, whatever the set's size.
        assertThat(actionRows(summary)).hasSize(6 * (CatalogueSummary.MOST_A_ACTION + 1));
        assertThat(summary.length()).as("well under the 40,000 characters a client takes: %s", summary)
                .isLessThan(3_000);
        assertThat(summary).contains("| Authenticate | `Authenticate-Code000` Authenticate Code000 | 2 |",
                "|  | and 45 more | 90 |  |");
    }

    @Test
    void aMediumSetIsASummaryTooEveryOneWorthALookSayingWhyItIsDoubtful() {
        // Medium and low sets are summaries as the high one is.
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

        // Said as the agent's doubt, each with why.
        assertThat(summary).startsWith(WHERE + "\n\n" + DOUBTED_HEADER)
                .doesNotContain(HIGH_HEADER, "Medium-confidence")
                // The ten in the table aren't in the table by action too: the other six are.
                .contains("| Process | `Process-Code08` Process Code08 | 3 |")
                .contains("#### Worth a look (16 medium-confidence event types)")
                .doesNotContain(CatalogueTables.SET_HEADER + "\n")
                .endsWith("And 6 more worth a look, in the source notes 'acme source notes'.");
        assertThat(worthALookRows(summary)).hasSize(CatalogueSummary.MOST_LISTED);
        // Five rows, then one more counted.
        assertThat(actionRows(summary)).hasSize(CatalogueSummary.MOST_A_ACTION + 1)
                .noneMatch(line -> line.contains("`Process-Code00`") || line.contains("`Update-Password`"));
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
        // Not "medium confidence; one event type because Operation Send" beside a row recognised by Operation = Send.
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

        // Both worth a look, so no table by action, but the agent's doubt heads the set.
        assertThat(summary).startsWith(WHERE + "\n\n" + DOUBTED_HEADER + "\n\n#### Worth a look (2 medium-confidence "
                                       + "event types)")
                .doesNotContain(CatalogueSummary.BY_ACTION_HEADER + "\n")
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
                "#### Worth a look (1 high-confidence event type)",
                "| Authenticate | `Authenticate-Logoff` Authenticate Logoff | 2 | every record | changed since "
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

    @Test
    void theReviewsQuestionOfAnActionElementIsWorthALookWhileTheTypeIsStillWrittenSo() {
        // The agent may note the review's question and not act on it: the user is asked at confirmation all the same.
        final List<EventType> set = List.of(type("Add-TeamMember", "Update", null),
                type("Authenticate-Logon", "Authenticate", "Logon"), type("Send-Mail", "Send", null));
        final CatalogueCheckResult check = check(set, Map.of("Add-TeamMember", 3, "Authenticate-Logon", 2,
                "Send-Mail", 2));
        final Map<String, CatalogueSummary.ReviewQuestion> questions = Map.of(
                "Add-TeamMember", new CatalogueSummary.ReviewQuestion("Update", "Authorise",
                        "Adding a member grants access."),
                // Written under another element since: not asked.
                "Authenticate-Logon", new CatalogueSummary.ReviewQuestion("Process", "Authenticate", "A logon"));

        final List<CatalogueSummary.Unusual> worth = CatalogueSummary.worthALook(set, check,
                CatalogueSummary.Amendments.NONE, questions);

        assertThat(worth).extracting(one -> one.type().typeId()).containsExactly("Add-TeamMember");
        assertThat(whyOf(worth, "Add-TeamMember")).containsExactly("the review asks whether Authorise fits better "
                                                                   + "than Update (Adding a member grants access): "
                                                                   + "accept, or type 'Add-TeamMember as "
                                                                   + "Authorise'");
        assertThat(CatalogueSummary.summary(set, check, DOC, CatalogueSummary.Amendments.NONE, List.of(),
                questions)).contains("#### Worth a look (1 high-confidence event type)",
                "| Update | `Add-TeamMember` Add TeamMember | 3 | every record | the review asks whether Authorise");
        // Kept in the confirmation's marks between calls.
        assertThat(CatalogueSummary.ReviewQuestion.allFromJson(Map.of("Add-TeamMember",
                questions.get("Add-TeamMember").toJson()))).containsExactly(Map.entry("Add-TeamMember",
                questions.get("Add-TeamMember")));
        assertThat(CatalogueSummary.ReviewQuestion.allFromJson(null)).isEmpty();
    }

    @Test
    void theReviewsQuestionIsNotSaidAgainWhereARuleOrTheAgentsDoubtNamesTheSameElement() {
        // One row an event type, each reason once: a rule naming the same element keeps its own reason; the agent's
        // doubt naming it gets how to answer instead of a second reason.
        final List<EventType> set = List.of(type("Authorise-TeamMember", "Update", null),
                doubted(type("Add-Owner", "Update", null), "Could be Authorise rather than Update."),
                doubted(type("Add-Guest", "Update", null), "Unsure of the guest's role"));
        final CatalogueCheckResult plain = check(set, Map.of("Authorise-TeamMember", 3, "Add-Owner", 3,
                "Add-Guest", 3));
        final String rule = "named Authorise, written as Update: accept, or type 'Authorise-TeamMember as Authorise'";
        final CatalogueCheckResult check = new CatalogueCheckResult(plain.counts(), List.of(), plain.uncatalogued(),
                plain.unparsed(), List.of(), List.of(), List.of(), plain.order(), List.of(), Map.of(),
                List.of(new Problem("Authorise-TeamMember", -1, rule)));
        final Map<String, CatalogueSummary.ReviewQuestion> questions = new LinkedHashMap<>();
        set.forEach(type -> questions.put(type.typeId(), new CatalogueSummary.ReviewQuestion("Update", "Authorise",
                "it grants access")));

        final List<CatalogueSummary.Unusual> worth = CatalogueSummary.worthALook(set, check,
                CatalogueSummary.Amendments.NONE, questions);

        assertThat(whyOf(worth, "Authorise-TeamMember")).containsExactly(rule);
        assertThat(whyOf(worth, "Add-Owner")).containsExactly("doubtful: Could be Authorise rather than Update: "
                                                              + "accept, or type 'Add-Owner as Authorise'");
        // A doubt about something else: the review's question said beside it.
        assertThat(whyOf(worth, "Add-Guest")).containsExactly("doubtful: Unsure of the guest's role",
                "the review asks whether Authorise fits better than Update (it grants access): accept, or type "
                + "'Add-Guest as Authorise'");
    }

    @Test
    void theUsersTableSaysAnUpdateWrittenOtherwiseShortWhileTheAgentsCheckSaysWhatItsAfterHolds() {
        // The sentence on Update's After is for the agent: in the user's table it is too technical.
        final List<EventType> set = List.of(type("Update-Tenant", "Authorise", null));
        final CatalogueCheckResult plain = check(set, Map.of("Update-Tenant", 3));
        final String rule = CatalogueCheck.namedOtherwise("Update-Tenant", "named Update", "Authorise", "Update");
        final CatalogueCheckResult check = new CatalogueCheckResult(plain.counts(), List.of(), plain.uncatalogued(),
                plain.unparsed(), List.of(), List.of(), List.of(), plain.order(), List.of(), Map.of(),
                List.of(new Problem("Update-Tenant", -1, rule)));

        final List<CatalogueSummary.Unusual> worth = CatalogueSummary.worthALook(set, check,
                CatalogueSummary.Amendments.NONE, Map.of());

        assertThat(check.worthALookOf("Update-Tenant")).singleElement().asString().contains("Update's After holds");
        assertThat(whyOf(worth, "Update-Tenant")).containsExactly(
                "named Update, written as Authorise: accept, or type 'Update-Tenant as Update'");
        assertThat(CatalogueSummary.summary(set, check, DOC, CatalogueSummary.Amendments.NONE, List.of(), Map.of()))
                .contains("named Update, written as Authorise: accept").doesNotContain("After holds");
    }

    // The rows of the table by action, its header aside.
    private static List<String> actionRows(final String summary) {
        return rowsUnder(summary, CatalogueSummary.BY_ACTION_HEADER);
    }

    // The rows of the table of event types worth a look, its header aside.
    private static List<String> worthALookRows(final String summary) {
        return rowsUnder(summary, CatalogueSummary.UNUSUAL_HEADER);
    }

    // A table's rows: the lines after its header and divider, up to the first that isn't a row.
    private static List<String> rowsUnder(final String summary, final String header) {
        final List<String> lines = summary.lines().toList();
        final int at = lines.indexOf(header);
        if (at < 0) {
            return List.of();
        }
        return lines.subList(at + 2, lines.size()).stream()
                .takeWhile(line -> line.startsWith("| "))
                .toList();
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
