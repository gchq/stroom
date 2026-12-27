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

package stroom.ai.impl.tools.draft;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestUnreadExamples {

    private static final List<String> LOGIN = List.of("default SSLVPN LOGIN 1 0");
    private static final List<String> TCP = List.of("default SSLVPN TCPCONNSTAT 2 0", "Access Allowed");
    private static final List<String> GROUPS = List.of("default SSLVPN LOGIN 3 0", "Browser_type \"Receiver\"",
            "SSLVPN_client_type ClientlessAccess", "Group(s) \"N/A\"");
    private static final List<String> FAILED = List.of("default AAA LOGIN_FAILED 4 0",
            "Failure_reason \"User does not exist\"", "Browser Mozilla/5.0");
    private static final List<String> TRACE = List.of("default SSLVPN Message 5 0", "\"ns_vpn_csg.c:2214",
            "{sta-server=sta1.corp.example.org,type=ica}");

    @Test
    void aPartEveryRecordLeavesDoesNotHideTheRarerKinds() {
        final List<List<String>> parts = List.of(LOGIN, LOGIN, TCP, LOGIN, GROUPS, FAILED, TRACE);

        assertThat(UnreadExamples.chosen(parts, 5, Set.of())).containsExactly("default SSLVPN LOGIN 1 0",
                "Access Allowed", "Browser_type \"Receiver\"", "Failure_reason \"User does not exist\"",
                "\"ns_vpn_csg.c:2214");
    }

    @Test
    void partsLedByAKeyNamedElsewhereGiveWayToTheRest() {
        final List<List<String>> parts = List.of(LOGIN, TCP, GROUPS, FAILED, TRACE);
        final Set<String> named = Set.of("Browser_type", "SSLVPN_client_type", "Group(s)", "Failure_reason", "Browser");

        assertThat(UnreadExamples.chosen(parts, 5, named)).containsExactly("default SSLVPN LOGIN 1 0",
                "default SSLVPN TCPCONNSTAT 2 0", "Access Allowed", "\"ns_vpn_csg.c:2214",
                "{sta-server=sta1.corp.example.org,type=ica}");
    }

    @Test
    void roomLeftIsFilledInTheOrderMet() {
        // One kind of text alone: as many of its parts as fit, as before.
        final List<List<String>> parts = List.of(List.of("Sep 27 2026 23:48:10"), List.of("Sep 27 2026 23:49:47"),
                List.of("Sep 27 2026 23:51:24"), List.of("Sep 27 2026 23:53:01"));

        assertThat(UnreadExamples.chosen(parts, 3, Set.of())).containsExactly("Sep 27 2026 23:48:10",
                "Sep 27 2026 23:49:47", "Sep 27 2026 23:51:24");
    }

    @Test
    void keyNamedPartsOnlyFillRoomLeft() {
        final List<List<String>> parts = List.of(List.of("Browser Mozilla/5.0", "Access Allowed"));

        assertThat(UnreadExamples.chosen(parts, 5, Set.of("Browser"))).containsExactly("Browser Mozilla/5.0",
                "Access Allowed");
        assertThat(UnreadExamples.chosen(parts, 1, Set.of("Browser"))).containsExactly("Access Allowed");
    }

    @Test
    void eachPartIsGivenOnceAndNothingForNoParts() {
        assertThat(UnreadExamples.chosen(List.of(List.of("a b", "a b"), List.of("a b")), 5, Set.of()))
                .containsExactly("a b");
        assertThat(UnreadExamples.chosen(List.of(), 5, Set.of())).isEmpty();
        assertThat(UnreadExamples.chosen(List.of(List.of("12:00", "- 1")), 5, Set.of())).containsExactly("12:00",
                "- 1");
    }

    @Test
    void marksAloneFillRoomLeftLast() {
        final List<List<String>> parts = List.of(List.of("\"ns_vpn_csg.c:2214", "\"", "TECHSUPPORT"));

        assertThat(UnreadExamples.chosen(parts, 2, Set.of())).containsExactly("\"ns_vpn_csg.c:2214", "TECHSUPPORT");
        assertThat(UnreadExamples.chosen(parts, 5, Set.of())).containsExactly("\"ns_vpn_csg.c:2214", "\"",
                "TECHSUPPORT");
    }
}
