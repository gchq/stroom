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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/// A text's signature ([TextSignature]): near duplicates alike, distinct texts apart.
class TestTextSignature {

    @Test
    void numbersAreMasked() {
        assertThat(TextSignature.of("ping failed after 3 tries")).isEqualTo(TextSignature.of("ping failed after 12 "
                                                                                             + "tries"))
                .isEqualTo("ping failed after <n> tries");
    }

    @Test
    void guidsAndHexValuesAreMasked() {
        assertThat(TextSignature.of("Opened 3F2504E0-4F89-11D3-9A0C-0305E82C3301 at offset 0x1f"))
                .isEqualTo("opened <guid> at offset <hex>");
        assertThat(TextSignature.of("commit 9fceb02d0ae598e95dc970b74767f19372d61af8"))
                .isEqualTo(TextSignature.of("commit 1b2e1d63ff0d7a27e6c3b3c1f8e9a0d4c5b6a7f8"));
    }

    @Test
    void ipAddressesAreMasked() {
        assertThat(TextSignature.of("ssh admin@10.20.30.40:22")).isEqualTo("ssh admin@<ip>");
        assertThat(TextSignature.of("ping fe80::1ff:fe23:4567:890a")).isEqualTo("ping <ip>");
        assertThat(TextSignature.of("ping 2001:0db8:85a3:0000:0000:8a2e:0370:7334")).isEqualTo("ping <ip>");
        // A scope's '::' isn't an address.
        assertThat(TextSignature.of("std::vector")).isEqualTo("std::vector");
    }

    @Test
    void datesAndTimesAreMasked() {
        assertThat(TextSignature.of("Backup 2026-11-28T09:15:02Z done")).isEqualTo("backup <time> done");
        assertThat(TextSignature.of("Meeting on 28/11/2026 at 9:15")).isEqualTo("meeting on <date> at <time>");
        assertThat(TextSignature.of("report for 2026-11-28")).isEqualTo(TextSignature.of("report for 2025-01-03"));
    }

    @Test
    void aPathsFoldersHoldingADigitAreMaskedItsOtherPartsKept() {
        assertThat(TextSignature.of("C:\\Users\\jsmith\\AppData\\Local\\Temp\\tmp4F2A\\setup.exe"))
                .isEqualTo(TextSignature.of("C:\\Users\\jsmith\\AppData\\Local\\Temp\\tmp9B1C\\setup.exe"))
                .isEqualTo("c:\\users\\jsmith\\appdata\\local\\temp\\<var>\\setup.exe");
        assertThat(TextSignature.of("/home/jsmith/build-17/out/report.pdf")).isEqualTo("/home/jsmith/<var>/out/"
                                                                                      + "report.pdf");
        // Folders without a digit say where the work was: kept apart.
        assertThat(TextSignature.of("/home/jsmith/projects/alpha/report.pdf"))
                .isNotEqualTo(TextSignature.of("/home/jsmith/projects/beta/report.pdf"));
    }

    @Test
    void distinctTextsStayDistinctAndCaseAndSpacingDontCount() {
        assertThat(TextSignature.of("git status")).isNotEqualTo(TextSignature.of("git push"));
        assertThat(TextSignature.of("Get-ADUser -Filter *")).isNotEqualTo(TextSignature.of("Get-ADGroup -Filter *"));
        assertThat(TextSignature.of("Q3 budget for travel")).isNotEqualTo(TextSignature.of("Q3 budget for rent"));
        assertThat(TextSignature.of("  Git   STATUS ")).isEqualTo(TextSignature.of("git status"));
        assertThat(TextSignature.of(null)).isEmpty();
    }
}
