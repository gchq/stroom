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

package stroom.ai.impl.tools.indexing;

import stroom.ai.impl.tools.indexing.ExampleNames.Named;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The user's example index template as a suggestion: the prefixes its paired names reveal name the paths it has no
/// field for.
class TestExampleNames {

    private static final String SEND = "EventDetail/Send/";
    private static final String SENDER = SEND + "Source/User/";
    private static final String RECIPIENT = SEND + "Destination/User/";
    // A sibling mail source's template in Stroom's flat style, its emails objects.
    private static final String MAIL_EXAMPLE = """
            {"template": {"mappings": {"properties": {
             "StreamId": {"type": "long"}, "EventId": {"type": "long"}, "EventTime": {"type": "date"},
             "HostName": {"type": "keyword"}, "UserId": {"type": "keyword"}, "SourceIp": {"type": "ip"},
             "Action": {"type": "keyword"},
             "Email": {"type": "object", "properties": {
              "Sender": {"type": "object", "properties": {"Id": {"type": "keyword"}}},
              "Recipient": {"type": "object", "properties": {"Id": {"type": "keyword"},
                                                              "Domain": {"type": "keyword"}}},
              "Subject": {"type": "keyword"}}}}}}}""";
    private static final Map<String, Set<String>> CONVENTION_NAMES = Map.of(
            "EventSource/User/Id", Set.of("UserId"),
            "EventSource/Client/IPAddress", Set.of("ClientIPAddress"),
            "EventTime/TimeCreated", Set.of("@timestamp", "EventTime"));

    @Test
    void aPairedNameGivesItsPathsLeadingElementsTheNamesLeadingParts() {
        final Map<String, String> prefixes = ExampleNames.namePrefixes(Map.of(
                "Email.Recipient.Domain", RECIPIENT + "Domain",
                "Email.Sender.Id", SENDER + "Id",
                // One name whole: no prefix to learn.
                "SourceIp", "EventSource/Client/IPAddress"));

        assertThat(prefixes).containsExactlyInAnyOrderEntriesOf(Map.of(
                "EventDetail/Send/Destination/User", "Email.Recipient",
                "EventDetail/Send/Source/User", "Email.Sender"));
    }

    @Test
    void theLongestLeadingPartWhoseRestIsTheNamesEndIsTaken() {
        // UserId is User/Id run together: the rest is two elements, the leading part shorter.
        assertThat(ExampleNames.namePrefixes(Map.of("Actor.UserId", "EventDetail/Authenticate/Target/User/Id")))
                .containsExactlyEntriesOf(Map.of("EventDetail/Authenticate/Target", "Actor"));
        // Id alone is the name's end too: the path's longest leading part is taken.
        assertThat(ExampleNames.namePrefixes(Map.of("Actor.User.Id", "EventDetail/Authenticate/Target/User/Id")))
                .containsExactlyEntriesOf(Map.of("EventDetail/Authenticate/Target/User", "Actor.User"));
    }

    @Test
    void prefixesThePairsDisagreeOnAreNotLearned() {
        // One path, two names' prefixes.
        assertThat(ExampleNames.namePrefixes(Map.of(
                "Email.Recipient.Domain", RECIPIENT + "Domain",
                "Mail.To.Id", RECIPIENT + "Id"))).isEmpty();
        // One name's prefix, two paths.
        assertThat(ExampleNames.namePrefixes(Map.of(
                "Email.Party.Domain", RECIPIENT + "Domain",
                "Email.Party.Id", SENDER + "Id"))).isEmpty();
        // Pairs that agree.
        assertThat(ExampleNames.namePrefixes(Map.of(
                "Email.Recipient.Domain", RECIPIENT + "Domain",
                "Email.Recipient.Id", RECIPIENT + "Id")))
                .containsExactlyEntriesOf(Map.of("EventDetail/Send/Destination/User", "Email.Recipient"));
    }

    @Test
    void namesWhoseEndIsNotThePathsOrThatOnlyRenameTheRootLearnNothing() {
        // Paired by meaning, its end another element: nothing corresponds.
        assertThat(ExampleNames.namePrefixes(Map.of("Email.Recipient.Id", RECIPIENT + "EmailAddress"))).isEmpty();
        // The root alone is too broad a prefix, as is the root and one element below it.
        assertThat(ExampleNames.namePrefixes(Map.of("Event.TypeId", "EventDetail/TypeId"))).isEmpty();
        // Names exempt from any style.
        assertThat(ExampleNames.namePrefixes(Map.of("@timestamp", "EventTime/TimeCreated"))).isEmpty();
    }

    @Test
    void aPathTheExampleHasNoFieldForIsNamedUnderThePrefixItsPairedNamesReveal() {
        final Named named = mail(fields("StreamId id @StreamId", "EventId id @EventId",
                "@timestamp date EventTime/TimeCreated", "UserId keyword EventSource/User/Id",
                "ClientIPAddress ip EventSource/Client/IPAddress", "TypeId keyword EventDetail/TypeId",
                "SendSourceUserId keyword " + SENDER + "Id",
                "SendSourceUserEmailAddress keyword " + SENDER + "EmailAddress",
                "SendDestinationUserEmailAddress keyword " + RECIPIENT + "EmailAddress",
                "SendDestinationUserDomain keyword " + RECIPIENT + "Domain",
                "SendOutcomeSuccess boolean " + SEND + "Outcome/Success"));

        final Map<String, Object> names = bySource(named.fields());
        assertThat(names).containsEntry(RECIPIENT + "Domain", "Email.Recipient.Domain")
                .containsEntry(SENDER + "Id", "Email.Sender.Id")
                .containsEntry(RECIPIENT + "EmailAddress", "Email.Recipient.EmailAddress")
                .containsEntry(SENDER + "EmailAddress", "Email.Sender.EmailAddress")
                // No prefix learned for the Send's outcome: named as before.
                .containsEntry(SEND + "Outcome/Success", "Send.Outcome.Success");
        assertThat(named.notes())
                .anyMatch(n -> n.startsWith("not in the example, named under the prefix the example's paired "
                                            + "names give their paths")
                               && n.contains("SendDestinationUserEmailAddress -> Email.Recipient.EmailAddress")
                               && n.contains("SendSourceUserEmailAddress -> Email.Sender.EmailAddress")
                               && n.contains("EventDetail/Send/Destination/User as Email.Recipient"))
                .noneMatch(n -> n.contains("-> Send.Destination.User.EmailAddress")
                                || n.contains("-> Send.Source.User.EmailAddress"))
                .noneMatch(n -> n.startsWith("named unlike the example"))
                // The example's names with no data in the source are still said, unpaired.
                .anyMatch(n -> n.startsWith("the example's names not paired with a path")
                               && n.contains("Email.Recipient.Id") && n.contains("Email.Subject"));
    }

    @Test
    void aNameUnderAPrefixAlreadyTakenKeepsTodaysNaming() {
        // The agent's own field already has the name the prefix would give.
        final Named named = mail(fields("StreamId id @StreamId", "UserId keyword EventSource/User/Id",
                "Email.Recipient.EmailAddress keyword EventSource/User/EmailAddress",
                "SendDestinationUserDomain keyword " + RECIPIENT + "Domain",
                "SendDestinationUserEmailAddress keyword " + RECIPIENT + "EmailAddress",
                "SendOutcomeSuccess boolean " + SEND + "Outcome/Success"));

        final Map<String, Object> names = bySource(named.fields());
        assertThat(names).containsEntry(RECIPIENT + "EmailAddress", "Send.Destination.User.EmailAddress");
        assertThat(named.fields().stream().map(f -> f.get("name")).toList()).doesNotHaveDuplicates();
    }

    @Test
    void theLongestLearnedPrefixOfAPathNamesIt() {
        // Email.Subject would give the Send itself the name Email, but the action element alone teaches no prefix:
        // only the recipient's, below it, names a path.
        final Named named = mail(fields("StreamId id @StreamId",
                "SendSubject keyword " + SEND + "Subject",
                "SendDestinationUserDomain keyword " + RECIPIENT + "Domain",
                "SendDestinationUserEmailAddress keyword " + RECIPIENT + "EmailAddress",
                "SendOutcomeSuccess boolean " + SEND + "Outcome/Success"));

        assertThat(bySource(named.fields())).containsEntry(SEND + "Subject", "Email.Subject")
                .containsEntry(RECIPIENT + "EmailAddress", "Email.Recipient.EmailAddress")
                .containsEntry(SEND + "Outcome/Success", "Send.Outcome.Success");
    }

    @Test
    void aPairOneLevelBelowTheRootTeachesNoPrefix() {
        // EventDetail/Send is the action element alone: too broad a prefix to name the Send's other paths by.
        assertThat(ExampleNames.namePrefixes(Map.of("Email.Subject", SEND + "Subject"))).isEmpty();
        assertThat(ExampleNames.namePrefixes(Map.of("Actor.Id", "EventSource/User/Id"))).isEmpty();

        final Named named = mail(fields("StreamId id @StreamId",
                "SendSubject keyword " + SEND + "Subject",
                "SendOutcomeSuccess boolean " + SEND + "Outcome/Success",
                "SendOutcomeDescription keyword " + SEND + "Outcome/Description"));

        assertThat(bySource(named.fields())).containsEntry(SEND + "Subject", "Email.Subject")
                .containsEntry(SEND + "Outcome/Success", "Send.Outcome.Success")
                .containsEntry(SEND + "Outcome/Description", "Send.Outcome.Description");
        assertThat(named.notes()).noneMatch(n -> n.contains("named under the prefix"));
    }

    @Test
    void anExampleThatPairsNothingNamesAsBefore() {
        final Map<String, Object> example = IndexingFixtures.json("""
                {"template": {"mappings": {"properties": {"Alpha": {"type": "object", "properties": {
                 "Beta": {"type": "keyword"}}}, "Gamma": {"type": "keyword"}}}}}""");
        final Named named = ExampleNames.namesFromExample(fields("StreamId id @StreamId",
                "SendDestinationUserEmailAddress keyword " + RECIPIENT + "EmailAddress",
                "SendOutcomeSuccess boolean " + SEND + "Outcome/Success"),
                TemplateMappings.readMappingFields(example), CONVENTION_NAMES, List.of());

        assertThat(bySource(named.fields())).containsEntry(RECIPIENT + "EmailAddress",
                "Send.Destination.User.EmailAddress");
        assertThat(named.notes()).noneMatch(n -> n.contains("named under the prefix"));
    }

    @Test
    void aNameUnderOneOfTheExamplesObjectsIsNestedAsTheExampleNestsIt() {
        final List<String> example = List.of("EventTime", "HostName", "UserId", "SourceIp", "Action",
                "Email.Sender.Id", "Email.Recipient.Id", "Email.Recipient.Domain", "Email.Subject");

        assertThat(ExampleNames.underExampleObject("Email.Recipient.EmailAddress", example)).isTrue();
        assertThat(ExampleNames.underExampleObject("Email.Priority", example)).isTrue();
        assertThat(ExampleNames.underExampleObject("Send.Outcome.Success", example)).isFalse();
        assertThat(ExampleNames.underExampleObject("Email.Recipient", example)).isFalse();
        assertThat(ExampleNames.underExampleObject("Email", example)).isFalse();
    }

    private static Named mail(final List<Map<String, Object>> fields) {
        final List<String> populated = fields.stream()
                .map(f -> (String) f.get("source"))
                .filter(s -> !s.startsWith("@"))
                .toList();
        return ExampleNames.namesFromExample(fields,
                TemplateMappings.readMappingFields(IndexingFixtures.json(MAIL_EXAMPLE)), CONVENTION_NAMES, populated);
    }

    private static Map<String, Object> bySource(final List<Map<String, Object>> fields) {
        final Map<String, Object> out = new LinkedHashMap<>();
        fields.forEach(field -> out.put((String) field.get("source"), field.get("name")));
        return out;
    }

    // Fields as "name type source".
    private static List<Map<String, Object>> fields(final String... specs) {
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final String spec : specs) {
            final String[] parts = spec.split(" ", 3);
            final Map<String, Object> field = new LinkedHashMap<>();
            field.put("name", parts[0]);
            field.put("type", parts[1]);
            field.put("source", parts[2]);
            out.add(field);
        }
        return out;
    }
}
