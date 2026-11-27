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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.timeline.EventChains.Entry;
import stroom.ai.impl.tools.timeline.EventChains.Parsed;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// A timeline skill's Event chains section: read, and added to without repeating a line.
class TestEventChains {

    private static final String SKILL = """
            # User activity timeline

            Builds a timeline.

            ## Steps

            1. Build it.

            ## Output

            A timeline.
            """;

    @Test
    void pairsAndRolesAreReadAndOtherBulletsAreSaid() {
        final Parsed parsed = EventChains.parse("""
                - Proxy: pair Tun-Ascend -> Tun-Recede by Tunnel/Id
                - `Endpoint`: pair Process/Execute -> Process/Terminate by ProcessId label Command
                - Windows: Lock-Workstation is idle
                - any: Heartbeat is ignore (not the user's)
                - Windows: lock and unlock are a pair
                Some prose, not a bullet.
                """);

        assertThat(parsed.entries()).containsExactly(
                Entry.pair("Proxy", "Tun-Ascend", "Tun-Recede", "Tunnel/Id", null),
                Entry.pair("Endpoint", "Process/Execute", "Process/Terminate", "ProcessId", "Command"),
                Entry.role("Windows", "Lock-Workstation", "idle"),
                Entry.role("any", "Heartbeat", "ignore"));
        assertThat(parsed.unread()).containsExactly("- Windows: lock and unlock are a pair");
        assertThat(parsed.entries().get(3).appliesTo("Anything")).isTrue();
        assertThat(parsed.entries().get(0).appliesTo("proxy")).isTrue();
        assertThat(parsed.bySource()).containsOnlyKeys("Proxy", "Endpoint", "Windows", "any");
    }

    @Test
    void aPeriodRoleLineKeepsItsKindAndKeyAndOneWithNoKindIsUnread() {
        final Parsed parsed = EventChains.parse("""
                - Doors: Badge-In is period_start on_site by Location/Building
                - VPN: Tun-Down is PERIOD_END remote_session
                - Doors: Badge-Out is period_end
                """);

        assertThat(parsed.entries()).containsExactly(
                Entry.role("Doors", "Badge-In", "period_start on_site by Location/Building"),
                Entry.role("VPN", "Tun-Down", "period_end remote_session"));
        assertThat(parsed.unread()).containsExactly("- Doors: Badge-Out is period_end");
    }

    @Test
    void aSkillWithoutTheSectionGetsItBeforeItsOutput() {
        final String changed = EventChains.withEntries(SKILL, List.of(Entry.pair("Proxy", "Tun-Ascend",
                "Tun-Recede", "Tunnel/Id", null)));

        assertThat(changed).contains("""
                1. Build it.

                ## Event chains

                - Proxy: pair Tun-Ascend -> Tun-Recede by Tunnel/Id

                ## Output
                """);
        assertThat(EventChains.parse(changed.substring(changed.indexOf("## Event chains") + 15))
                .entries()).hasSize(1);
    }

    @Test
    void aLineTheSectionHasIsntAddedAgain() {
        final String once = EventChains.withEntries(SKILL, List.of(Entry.role("Windows", "Lock-Workstation",
                "idle")));
        final String twice = EventChains.withEntries(once, List.of(Entry.role("Windows", "Lock-Workstation",
                "idle"), Entry.pair("Proxy", "A", "B", null, null)));

        assertThat(twice.split("Lock-Workstation", -1)).hasSize(2);
        assertThat(twice).contains("- Windows: Lock-Workstation is idle\n- Proxy: pair A -> B\n\n## Output");
    }

    @Test
    void aSkillWithNoOutputGetsTheSectionAtItsEnd() {
        final String changed = EventChains.withEntries("# A skill\n\nDoes it.\n\n## Steps\n\n1. Go.\n",
                List.of(Entry.role("Proxy", "Ping", "ignore")));

        assertThat(changed).endsWith("1. Go.\n\n## Event chains\n\n- Proxy: Ping is ignore\n");
    }

    @Test
    void aChainLineIsReadAsTheScreensAndOneThatCantBeIsSaid() {
        final Parsed parsed = EventChains.parse("""
                - Endpoint: chain File/Read -> Archive/Create -> `Upload` within 1 hour
                - any: chain usb_mount -> file_copy within 30m
                - Endpoint: chain Upload within 1h
                - Endpoint: chain A -> B -> C -> D -> E -> F within 1h
                - Endpoint: chain A -> -> B within 1h
                - Endpoint: chain A -> B within 2d
                - Endpoint: chain A -> B within soon
                - Proxy: pair Tun-Up -> Tun-Down by Tunnel/Id
                """);

        assertThat(parsed.chains()).hasSize(2);
        final EventChains.Chain chain = parsed.chains().getFirst();
        assertThat(chain.source()).isEqualTo("Endpoint");
        assertThat(chain.steps()).containsExactly("File/Read", "Archive/Create", "Upload");
        assertThat(chain.within()).isEqualTo(java.time.Duration.ofHours(1));
        assertThat(chain.line()).isEqualTo("- Endpoint: chain File/Read -> Archive/Create -> Upload within 1h");
        assertThat(chain.feature()).isEqualTo("chain:File/Read -> Archive/Create -> Upload within 1h");
        assertThat(chain.appliesTo("endpoint")).isTrue();
        assertThat(chain.appliesTo("Proxy")).isFalse();
        assertThat(parsed.chains().get(1).appliesTo("Proxy")).isTrue();
        // One step, six, an empty step, a window over a day or not a window: said, not read.
        assertThat(parsed.unread()).containsExactly("- Endpoint: chain Upload within 1h",
                "- Endpoint: chain A -> B -> C -> D -> E -> F within 1h", "- Endpoint: chain A -> -> B within 1h",
                "- Endpoint: chain A -> B within 2d", "- Endpoint: chain A -> B within soon");
        // A chain isn't the timeline's: its entries are the pair alone.
        assertThat(parsed.entries()).containsExactly(Entry.pair("Proxy", "Tun-Up", "Tun-Down", "Tunnel/Id", null));
        assertThat(EventChains.parse(null).chains()).isEmpty();
    }

    @Test
    void aChainsStepsMayNameTheirIndexesAcrossSeveral() {
        final Parsed parsed = EventChains.parse("""
                - any: chain Endpoint:File/Read -> Endpoint:Archive/Create -> Proxy:Upload within 1h
                - Endpoint: chain File/Read -> Proxy:Upload within 30m
                - any: chain Endpoint:File/Read -> Upload within 1h
                - Endpoint: chain :File/Read -> Upload within 1h
                - Endpoint: chain File/Read -> Proxy: within 1h
                """);

        assertThat(parsed.chains()).hasSize(2);
        final EventChains.Chain across = parsed.chains().getFirst();
        assertThat(across.acrossIndexes()).isTrue();
        assertThat(across.indexes()).containsExactly("Endpoint", "Proxy");
        assertThat(across.stepSource(2)).isEqualTo("Proxy");
        assertThat(across.stepType(2)).isEqualTo("Upload");
        assertThat(across.stepTypes()).containsExactly("File/Read", "Archive/Create", "Upload");
        // Counted across its indexes, never as one index's chain.
        assertThat(across.appliesTo("Endpoint")).isFalse();
        assertThat(across.appliesTo("Proxy")).isFalse();
        // A step without an index is the line's.
        final EventChains.Chain mixed = parsed.chains().get(1);
        assertThat(mixed.stepSource(0)).isEqualTo("Endpoint");
        assertThat(mixed.indexes()).containsExactly("Endpoint", "Proxy");
        // A step of no index on an any line beside steps naming theirs, an empty index or an empty type: unread.
        assertThat(parsed.unread()).containsExactly("- any: chain Endpoint:File/Read -> Upload within 1h",
                "- Endpoint: chain :File/Read -> Upload within 1h", "- Endpoint: chain File/Read -> Proxy: within 1h");
        // A chain of one index is still one.
        assertThat(EventChains.parse("- Endpoint: chain A -> B within 1h").chains().getFirst().acrossIndexes())
                .isFalse();
    }
}
