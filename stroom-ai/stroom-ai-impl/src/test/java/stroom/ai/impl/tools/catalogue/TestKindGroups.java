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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/// The catalogue's check groups the records no event type recognises by kind value, not by every field they have
/// (decided by the user, 2026-12-14): records of one kind with different optional fields are one group, and the
/// catch-all confirmed for a kind stays confirmed when another combination of its fields turns up.
class TestKindGroups {

    // A JSON input read as it is.
    private static final TranslationMapping JSON_READING = TranslationMapping.parse(Map.of("input", "json", "events",
            List.of(Map.of("name", "r", "fields", List.of()))));

    private int serial;

    @Test
    void uncataloguedRecordsWithOptionalFieldsAreGroupedByKindValue() {
        final CatalogueCheckResult check = check(fileAccessed(), audit());

        assertThat(check.uncatalogued().records()).isEqualTo(8);
        assertThat(check.uncatalogued().common()).containsExactly("CreationTime", "Id", "Operation", "UserId");
        assertThat(check.uncatalogued().shapes()).extracting(CatalogueCheckResult.Shape::signature)
                .containsExactly("Operation=Set-Mailbox", "Operation=MailboxLogin", "Operation=TenantHeartbeat");
        assertThat(check.uncatalogued().shapes()).extracting(CatalogueCheckResult.Shape::said).containsExactly(
                "4 with Operation=Set-Mailbox; sometimes ClientIP (3), ResultStatus (3)",
                "3 with Operation=MailboxLogin; always MailboxGuid; sometimes ClientIP (2), Folder (1)",
                "1 with Operation=TenantHeartbeat");
        @SuppressWarnings("unchecked") final Map<String, Object> compact =
                (Map<String, Object>) check.toJson().get("uncatalogued");
        assertThat(compact.get("in_every_record")).isEqualTo("CreationTime, Id, Operation, UserId");
        @SuppressWarnings("unchecked") final Map<String, Object> login =
                ((List<Map<String, Object>>) compact.get("shapes")).get(1);
        assertThat(login).containsEntry("signature", "Operation=MailboxLogin")
                .containsEntry("records", 3)
                .containsEntry("always", "MailboxGuid")
                .containsEntry("sometimes", "ClientIP (2), Folder (1)");
    }

    @Test
    void theSurveysKindFieldsGroupRecordsWhenTheirNamesDontSayKind() {
        // `Verb` isn't named like a kind field: only the survey's choice makes it one.
        final List<String> lines = List.of(
                record(Map.of("Verb", "Create", "Extra1", "x")),
                record(Map.of("Verb", "Create", "Extra2", "y")),
                record(Map.of("Verb", "Delete")));
        final Catalogue none = new Catalogue(List.of(), Catalogue.CatchAll.PROPOSED, null);

        final CatalogueCheckResult byName = check(none, lines);
        final CatalogueCheckResult bySurvey = CatalogueCheck.check(none, sample(lines), null,
                CatalogueCheck.Drafted.NONE, Set.of(), List.of("Verb"));

        assertThat(byName.uncatalogued().shapes()).hasSize(3);
        assertThat(bySurvey.uncatalogued().shapes()).extracting(CatalogueCheckResult.Shape::said).containsExactly(
                "2 with Verb=Create; sometimes Extra1 (1), Extra2 (1)",
                "1 with Verb=Delete");
    }

    @Test
    void recordsWithNoKindValueAreGroupedByTheirFields() {
        final List<String> lines = List.of(
                record(Map.of("a", "1", "b", "2")),
                record(Map.of("a", "3", "b", "4")),
                record(Map.of("a", "5", "c", "6")));
        final Catalogue none = new Catalogue(List.of(), Catalogue.CatchAll.PROPOSED, null);

        final CatalogueCheckResult check = check(none, lines);

        assertThat(check.uncatalogued().shapes()).extracting(CatalogueCheckResult.Shape::byKind)
                .containsOnly(false);
        assertThat(check.uncatalogued().shapes()).extracting(CatalogueCheckResult.Shape::said).containsExactly(
                "2 with no kind value; always b",
                "1 with no kind value; always c");
        assertThat(check.uncatalogued().shapes()).extracting(CatalogueCheckResult.Shape::signature)
                .allSatisfy(signature -> assertThat(signature).startsWith("fields:"));
    }

    @Test
    void longListsOfFieldsAreCutAndALongSignatureIsDigested() {
        final List<String> lines = new ArrayList<>();
        final Map<String, Object> wide = new LinkedHashMap<>();
        for (int f = 0; f < 40; f++) {
            wide.put(String.format("WideFieldNumber%02d", f), "v");
        }
        lines.add(record(wide));
        lines.add(record(Map.of("Operation", "Send")));
        final Map<String, Object> many = new LinkedHashMap<>();
        many.put("Operation", "Send");
        for (int f = 0; f < 14; f++) {
            many.put(String.format("Optional%02d", f), "v");
        }
        lines.add(record(many));
        final Catalogue none = new Catalogue(List.of(), Catalogue.CatchAll.PROPOSED, null);

        final CatalogueCheckResult check = check(none, lines);

        final CatalogueCheckResult.Shape send = check.uncatalogued().shapes().stream()
                .filter(CatalogueCheckResult.Shape::byKind).findFirst().orElseThrow();
        assertThat(send.said()).isEqualTo("2 with Operation=Send; sometimes Optional00 (1), Optional01 (1), "
                                          + "Optional02 (1), Optional03 (1), Optional04 (1), Optional05 (1), "
                                          + "Optional06 (1), Optional07 (1), Optional08 (1), Optional09 (1) and 4 "
                                          + "others");
        final CatalogueCheckResult.Shape wideShape = check.uncatalogued().shapes().stream()
                .filter(shape -> !shape.byKind()).findFirst().orElseThrow();
        assertThat(wideShape.signature()).hasSizeLessThanOrEqualTo(KindGroups.LONGEST_KEY).contains("...#");
        assertThat(wideShape.said()).startsWith("1 with no kind value; always WideFieldNumber00, ")
                .endsWith(" and 30 others");
        // The full listing lists every field.
        @SuppressWarnings("unchecked") final List<Map<String, Object>> full = (List<Map<String, Object>>)
                ((Map<String, Object>) check.toFullJson().get("uncatalogued")).get("shapes");
        assertThat(full).anySatisfy(shape -> assertThat((List<?>) shape.get("always")).hasSize(40));
    }

    @Test
    void aConfirmedCatchAllCoversAKnownKindWithAnotherCombinationOfFields() {
        final CatalogueCheckResult confirmedOver = check(fileAccessed(), audit());
        final Catalogue.CatchAll caught = Catalogue.CatchAll.CONFIRMED.caughtFor(keys(confirmedOver));

        assertThat(caught.caught()).containsExactly(Map.entry("Operation=Set-Mailbox", 4),
                Map.entry("Operation=MailboxLogin", 3), Map.entry("Operation=TenantHeartbeat", 1));

        // A Set-Mailbox record with a field none had before: the same kind.
        final List<String> more = new ArrayList<>(audit());
        more.set(0, record(Map.of("Operation", "Set-Mailbox", "Folder", "Inbox", "Workload", "Exchange")));
        final CatalogueCheckResult now = check(fileAccessed(), more);
        assertThat(caught.coversKinds(keys(now))).isTrue();
        assertThat(caught.covers(keys(now))).isTrue();

        // A kind of event the catch-all wasn't confirmed for.
        more.add(record(Map.of("Operation", "New-InboxRule")));
        assertThat(caught.coversKinds(keys(check(fileAccessed(), more)))).isFalse();
    }

    @Test
    void aKeptKeyCoversAKeyNowOnlyWhereItsPairsHoldAllOfTheKeyNowsPairs() {
        // The same key.
        assertThat(KindGroups.covers("Operation=Send", "Operation=Send")).isTrue();
        // A kind field taken away: the key now is coarser, still covered.
        assertThat(KindGroups.covers("Operation=Send, Workload=Exchange", "Operation=Send")).isTrue();
        // A finer key now is not covered: its extra pair is a value the user wasn't asked about.
        assertThat(KindGroups.covers("Workload=Exchange", "Operation=New-InboxRule, Workload=Exchange")).isFalse();
        // A kind field added: the keys now have an extra pair, so they are asked again.
        assertThat(KindGroups.covers("Operation=Send", "Operation=Send, Workload=Exchange")).isFalse();
        assertThat(KindGroups.covers("Operation=Send", "Operation=Receive")).isFalse();
        assertThat(KindGroups.covers("Operation=Send, Workload=Exchange", "Operation=Send, Workload=SharePoint"))
                .isFalse();
        // Signatures of fields cover only themselves.
        assertThat(KindGroups.covers("fields:a,b", "fields:a,b,c")).isFalse();
        assertThat(KindGroups.covers("fields:a,b,c", "fields:a,b")).isFalse();
        assertThat(KindGroups.covers("fields:a,b", "fields:a,b")).isTrue();
    }

    @Test
    void aKindKeyNamesAHeldObjectsKindPairsByTheirField() {
        assertThat(KindGroups.kindKey("fields:event,host > event: json:level,logger_name | logger_name=x"))
                .isEqualTo("event.logger_name=x");
        assertThat(KindGroups.kindKey("fields:Operation,UserId | Operation=Send")).isEqualTo("Operation=Send");
        assertThat(KindGroups.kindKey("fields:host,message > message: kv:a,b,c | action=login"))
                .isEqualTo("message.action=login");
        assertThat(KindGroups.kindKey("fields:a,b")).isNull();
        assertThat(KindGroups.kindKey("text:sshd|Accepted <*>")).isNull();
    }

    // Records of an audit log, every one with CreationTime, Id, Operation and UserId, the rest optional.
    private List<String> audit() {
        return List.of(
                record(Map.of("Operation", "Set-Mailbox", "ClientIP", "10.0.0.1", "ResultStatus", "Succeeded")),
                record(Map.of("Operation", "Set-Mailbox", "ClientIP", "10.0.0.2")),
                record(Map.of("Operation", "Set-Mailbox", "ResultStatus", "Succeeded")),
                record(Map.of("Operation", "Set-Mailbox", "ClientIP", "10.0.0.3", "ResultStatus", "Failed")),
                record(Map.of("Operation", "MailboxLogin", "MailboxGuid", "g1", "ClientIP", "10.0.0.4")),
                record(Map.of("Operation", "MailboxLogin", "MailboxGuid", "g2", "Folder", "Inbox")),
                record(Map.of("Operation", "MailboxLogin", "MailboxGuid", "g3", "ClientIP", "10.0.0.5")),
                record(Map.of("Operation", "TenantHeartbeat")),
                record(Map.of("Operation", "FileAccessed", "ObjectId", "o1")));
    }

    private String record(final Map<String, Object> fields) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("CreationTime", "2026-12-01T00:00:" + String.format("%02d", serial % 60));
        out.put("Id", "id-" + serial++);
        out.put("UserId", "user" + serial + "@example.org");
        out.putAll(new TreeMap<>(fields));
        return ToolJson.dumps(out);
    }

    private static Map<String, Integer> keys(final CatalogueCheckResult check) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        check.uncatalogued().shapes().forEach(shape -> out.merge(shape.signature(), shape.records(), Integer::sum));
        return out;
    }

    private static Catalogue fileAccessed() {
        final EventType type = EventType.builder()
                .typeId("View-File")
                .title("File accessed")
                .eventDetail("View")
                .recognisedBy(List.of(new Way(List.of(Condition.fromJson(Map.of("field", "Operation", "equals",
                        "FileAccessed"))), List.of())))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        return new Catalogue(List.of(type), Catalogue.CatchAll.PROPOSED, null);
    }

    private static CatalogueCheckResult check(final Catalogue catalogue, final List<String> lines) {
        return CatalogueCheck.check(catalogue, sample(lines), null);
    }

    private static CatalogueSample sample(final List<String> lines) {
        return CatalogueSample.read(JSON_READING, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }
}
