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

import stroom.ai.impl.tools.draft.GeneratorValues.Verdict;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TestGeneratorValues {

    @Test
    void namesOfWhatEmittedTheEventsAreGenerators() {
        assertThat(GeneratorValues.of(List.of("sshd", "sshd", "sshd"))).isEqualTo(Verdict.NAMES);
        assertThat(GeneratorValues.of(repeat("Service Control Manager", "MSSQLSERVER", "Application Error",
                "Microsoft-Windows-DNS-Client"))).isEqualTo(Verdict.NAMES);
        assertThat(GeneratorValues.of(repeat("Microsoft-Windows-Sysmon", "Microsoft-Windows-Security-Auditing")))
                .isEqualTo(Verdict.NAMES);
        // One value is enough.
        assertThat(GeneratorValues.of(List.of("nginx"))).isEqualTo(Verdict.NAMES);
        // A dot or two of a version is still a name.
        assertThat(GeneratorValues.of(List.of("php-fpm7.4", "php-fpm7.4"))).isEqualTo(Verdict.NAMES);
    }

    @Test
    void dottedPathsAreComponentsInsideAnApplication() {
        assertThat(GeneratorValues.of(repeat("com.example.ledger.audit.AuditLogger",
                "com.example.ledger.pay.GatewayClient"))).isEqualTo(Verdict.COMPONENT_PATHS);
        assertThat(GeneratorValues.of(List.of("org.apache.catalina.core.StandardService")))
                .isEqualTo(Verdict.COMPONENT_PATHS);
    }

    @Test
    void otherDottedNamesAreUnclear() {
        // A service's address (CloudTrail's eventSource) or a package: may or may not be what emitted the event.
        assertThat(GeneratorValues.of(repeat("signin.amazonaws.com", "s3.amazonaws.com")))
                .isEqualTo(Verdict.DOTTED_NAMES);
        assertThat(GeneratorValues.of(List.of("com.example.ledger"))).isEqualTo(Verdict.DOTTED_NAMES);
    }

    @Test
    void numbersAddressesTimesAndPathsAreNotNames() {
        assertThat(GeneratorValues.of(List.of("1234", "5678"))).isEqualTo(Verdict.NOT_NAMES);
        assertThat(GeneratorValues.of(List.of("10.1.2.3", "10.1.2.4"))).isEqualTo(Verdict.NOT_NAMES);
        assertThat(GeneratorValues.of(List.of("2026-11-20T08:00:00Z"))).isEqualTo(Verdict.NOT_NAMES);
        assertThat(GeneratorValues.of(List.of("C:\\Windows\\explorer.exe"))).isEqualTo(Verdict.NOT_NAMES);
        assertThat(GeneratorValues.of(List.of("/usr/sbin/sshd"))).isEqualTo(Verdict.NOT_NAMES);
        assertThat(GeneratorValues.of(List.of("0x1f4a9c3"))).isEqualTo(Verdict.NOT_NAMES);
        // A sentence.
        assertThat(GeneratorValues.of(List.of("The service entered the running state as asked"))).isEqualTo(
                Verdict.NOT_NAMES);
        // Too long for a name.
        assertThat(GeneratorValues.of(List.of("x".repeat(GeneratorValues.MAX_LENGTH + 1))))
                .isEqualTo(Verdict.NOT_NAMES);
    }

    @Test
    void nearlyOneValuePerRecordIsTooMany() {
        final List<String> values = IntStream.range(0, 12).mapToObj(i -> "Report " + (char) ('A' + i)).toList();
        assertThat(GeneratorValues.of(values)).isEqualTo(Verdict.TOO_MANY);
        // A few different ones in a small sample are not.
        assertThat(GeneratorValues.of(List.of("alpha", "beta", "gamma"))).isEqualTo(Verdict.NAMES);
    }

    @Test
    void aFewOddValuesAmongNamesAreTolerated() {
        final List<String> values = new ArrayList<>(repeat("sshd", "sshd", "sshd", "sshd", "sshd"));
        values.add("12345");
        assertThat(values).hasSize(10 + 1);
        assertThat(GeneratorValues.of(values)).isEqualTo(Verdict.NAMES);
    }

    @Test
    void noValuesAreNoVerdict() {
        assertThat(GeneratorValues.of(null)).isEqualTo(Verdict.NO_VALUES);
        assertThat(GeneratorValues.of(List.of())).isEqualTo(Verdict.NO_VALUES);
        assertThat(GeneratorValues.of(Arrays.asList(null, " ", ""))).isEqualTo(Verdict.NO_VALUES);
        assertThat(Verdict.NO_VALUES.why()).isNotBlank();
    }

    // Each value twice.
    private static List<String> repeat(final String... values) {
        final List<String> out = new ArrayList<>(List.of(values));
        out.addAll(List.of(values));
        return out;
    }
}
