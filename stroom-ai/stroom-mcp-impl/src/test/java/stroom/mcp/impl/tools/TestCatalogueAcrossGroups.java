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

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A source type group's catalogue beside the feed's other groups': their event types offered and adopted, and what
/// is worth a look (never refused).
class TestCatalogueAcrossGroups {

    private static final String SECURITY = "Security";
    private static final List<Map<String, Object>> USER_PLACED = List.of(Map.of("path", "User/Id", "field",
            "user"));

    @Test
    void theOtherGroupsEventTypesAreCandidatesUnlessTheGroupHasTheirTypeId() {
        final Catalogue own = catalogue(type("Authenticate-Logon", "Authenticate", USER_PLACED));
        final List<GroupCatalogues.Other> others = List.of(new GroupCatalogues.Other(SECURITY, catalogue(
                type("Authenticate-Logon", "Authenticate", USER_PLACED),
                type("Authenticate-Logoff", "Authenticate", USER_PLACED),
                dropped("Drop-Heartbeat"))));

        final List<Map<String, Object>> candidates = CatalogueAcrossGroups.candidates(own, others);

        assertThat(candidates).singleElement().satisfies(candidate -> assertThat(candidate)
                .containsEntry("group", SECURITY).containsEntry("type_id", "Authenticate-Logoff")
                .containsEntry("places", List.of("EventDetail/Authenticate/User/Id")));
        assertThat(CatalogueAcrossGroups.candidates(own, List.of())).isEmpty();
    }

    @Test
    void anAdoptTakesTheOtherGroupsEventTypeWithThisGroupsConditions() {
        final List<GroupCatalogues.Other> others = List.of(new GroupCatalogues.Other(SECURITY, catalogue(
                type("Authenticate-Logoff", "Authenticate", USER_PLACED))));
        final Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("op", "adopt");
        proposal.put("type_id", "Authenticate-Logoff");
        proposal.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "event", "equals",
                "signout")))));

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(catalogue(), List.of(proposal),
                Set.of(), others);

        assertThat(applied.refused()).isEmpty();
        final EventType adopted = applied.catalogue().eventType("Authenticate-Logoff");
        assertThat(adopted.eventDetail()).isEqualTo("Authenticate");
        assertThat(adopted.description()).isEqualTo("Authenticate-Logoff happened");
        assertThat(adopted.placements()).singleElement().satisfies(placement -> assertThat(placement.path())
                .isEqualTo("User/Id"));
        assertThat(adopted.recognisedBy().getFirst().when().getFirst().field()).isEqualTo("event");
        // The other group's confirmation isn't this group's: proposed, the agent's until the user confirms it.
        assertThat(adopted.status()).isEqualTo(EventType.PROPOSED);
        assertThat(adopted.basis()).isEqualTo(EventType.AGENT_KNOWLEDGE);
        assertThat(applied.typeIds()).containsEntry(0, "Authenticate-Logoff");
    }

    @Test
    void anAdoptIsRefusedWithWhyWhereItCantBeTaken() {
        final List<GroupCatalogues.Other> others = List.of(
                new GroupCatalogues.Other(SECURITY, catalogue(type("Authenticate-Logoff", "Authenticate",
                        USER_PLACED))),
                new GroupCatalogues.Other("Admin", catalogue(type("Authenticate-Logoff", "Authenticate",
                        List.of()))));
        final List<Map<String, Object>> conditions = List.of(Map.of("when", List.of(Map.of("field", "event",
                "equals", "signout"))));

        assertThat(why(Map.of("op", "adopt"), others)).contains("give type_id");
        assertThat(why(Map.of("op", "adopt", "type_id", "Update-Password", "recognised_by", conditions), others))
                .contains("has event type 'Update-Password' to adopt", "Authenticate-Logoff ('Security')");
        assertThat(why(Map.of("op", "adopt", "type_id", "Authenticate-Logoff", "recognised_by", conditions),
                others)).contains("described otherwise: give from_group");
        assertThat(why(Map.of("op", "adopt", "type_id", "Authenticate-Logoff", "from_group", SECURITY), others))
                .contains("give recognised_by: this group's own conditions");
        assertThat(why(Map.of("op", "adopt", "type_id", "Authenticate-Logoff", "from_group", "admin",
                "recognised_by", conditions), others)).isNull();
        assertThat(why(Map.of("op", "adopt", "type_id", "Authenticate-Logoff", "recognised_by", conditions),
                List.of())).contains("the feed's other groups have no catalogue yet");
    }

    @Test
    void theSameTypeIdPlacedOtherwiseIsWorthALook() {
        final Catalogue own = catalogue(type("Authenticate-Logon", "Authenticate", List.of(Map.of("path",
                "User/Name", "field", "login"))));
        final List<GroupCatalogues.Other> others = List.of(new GroupCatalogues.Other(SECURITY, catalogue(
                type("Authenticate-Logon", "Authenticate", USER_PLACED))));

        assertThat(CatalogueAcrossGroups.notes(own, others)).singleElement().asString().contains(
                "Authenticate-Logon: group 'Security' has this TypeId as Authenticate placing "
                + "EventDetail/Authenticate/User/Id; here as Authenticate placing EventDetail/Authenticate/User/Name");
        // Placed alike: nothing said.
        assertThat(CatalogueAcrossGroups.notes(catalogue(type("Authenticate-Logon", "Authenticate",
                USER_PLACED)), others)).isEmpty();
    }

    @Test
    void aFieldPlacedInAnotherElementOrKeptAsDataIsWorthALook() {
        final Map<String, Object> keeping = type("Send-Message", "Send", List.of());
        keeping.put("kept_as_data", Map.of("user", "the sender's login"));
        final Catalogue own = catalogue(keeping, type("Update-Password", "Update", List.of(Map.of("path",
                "User/Name", "field", "host"))));
        final List<GroupCatalogues.Other> others = List.of(new GroupCatalogues.Other(SECURITY, catalogue(
                type("Authenticate-Logon", "Authenticate", List.of(Map.of("path", "User/Id", "field", "user"),
                        Map.of("path", "EventSource/Device/HostName", "field", "host"))))));

        assertThat(CatalogueAcrossGroups.notes(own, others))
                .anySatisfy(note -> assertThat(note).contains("Field user: kept as Data here, placed at "
                                                              + "EventDetail/Authenticate/User/Id in group "
                                                              + "'Security'"))
                .anySatisfy(note -> assertThat(note).contains("Field host: placed at "
                                                              + "EventDetail/Update/User/Name here, placed at "
                                                              + "EventSource/Device/HostName"));
    }

    @Test
    void anEventTypeLikeAnotherGroupsUnderAnotherNameSuggestsAdoptingIt() {
        final Catalogue own = catalogue(type("Authenticate-SignIn", "Authenticate", USER_PLACED));
        final List<GroupCatalogues.Other> others = List.of(new GroupCatalogues.Other(SECURITY, catalogue(
                type("Authenticate-Logon", "Authenticate", USER_PLACED))));

        assertThat(CatalogueAcrossGroups.notes(own, others)).singleElement().asString()
                .contains("Authenticate-SignIn looks like Authenticate-Logon of group 'Security'",
                        "op: adopt, type_id: 'Authenticate-Logon', from_group: 'Security'");
        // Another action element, or nothing placed: not alike.
        assertThat(CatalogueAcrossGroups.notes(catalogue(type("Update-SignIn", "Update", USER_PLACED)), others))
                .noneSatisfy(note -> assertThat(note).contains("looks like"));
        assertThat(CatalogueAcrossGroups.notes(catalogue(type("Authenticate-SignIn", "Authenticate", List.of())),
                List.of(new GroupCatalogues.Other(SECURITY, catalogue(type("Authenticate-Logon", "Authenticate",
                        List.of())))))).isEmpty();
    }

    private static String why(final Map<String, Object> proposal, final List<GroupCatalogues.Other> others) {
        final CatalogueProposals.Applied applied = CatalogueProposals.apply(catalogue(), List.of(proposal),
                Set.of(), others);
        return applied.refused().isEmpty()
                ? null
                : applied.refused().getFirst().why();
    }

    @SafeVarargs
    private static Catalogue catalogue(final Map<String, Object>... types) {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put(SourceNotes.EVENT_TYPES, List.of(types));
        notes.put(SourceNotes.CATCH_ALL, Map.of("status", "confirmed"));
        return SourceNotes.catalogue(notes);
    }

    private static Map<String, Object> type(final String typeId,
                                            final String detail,
                                            final List<Map<String, Object>> placements) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("title", typeId);
        type.put("description", typeId + " happened");
        type.put("event_detail", detail);
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", typeId)))));
        type.put("basis", "user_confirmed");
        type.put("status", "confirmed");
        type.put("placements", placements);
        return type;
    }

    private static Map<String, Object> dropped(final String typeId) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("drop", true);
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", "hb")))));
        type.put("status", "confirmed");
        return type;
    }
}
