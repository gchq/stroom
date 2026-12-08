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

package stroom.query.impl;

import stroom.docref.DocRef;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Severity;
import stroom.security.api.SecurityContext;
import stroom.util.shared.UserRef;
import stroom.util.sysinfo.SystemInfoResult;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomQLCheckerSystemInfo {

    /// An administrator is shown the counts and each finding.
    @Test
    void testAdministrator() {
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        Mockito.when(checker.check()).thenReturn(List.of(
                new Finding(new DocRef("Query", "u1", "Q"), "time range", Severity.ERROR, "bad"),
                new Finding(new DocRef("Query", "u2", "R"), null, Severity.WARNING, "maybe"),
                new Finding(null, "SomeProvider", Severity.ERROR, "broken")));
        final SystemInfoResult result = new StroomQLCheckerSystemInfo(() -> checker, securityContext(true))
                .getSystemInfo(Map.of("check", "true"));

        assertThat(result.getName()).isEqualTo(StroomQLCheckerSystemInfo.NAME);
        assertThat(result.getDetails()).containsEntry("errors", 2L).containsEntry("warnings", 1L);
        @SuppressWarnings("unchecked") final List<Map<String, Object>> findings =
                (List<Map<String, Object>>) result.getDetails().get("findings");
        assertThat(findings).hasSize(3);
        assertThat(findings.getFirst())
                .containsEntry("severity", "ERROR")
                .containsEntry("type", "Query")
                .containsEntry("name", "Q")
                .containsEntry("uuid", "u1")
                .containsEntry("part", "time range")
                .containsEntry("message", "bad");
        assertThat(findings.get(2)).containsEntry("type", null).containsEntry("part", "SomeProvider");
    }

    /// Anyone else is refused, and nothing is checked.
    @Test
    void testNotAdministrator() {
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        final SystemInfoResult result = new StroomQLCheckerSystemInfo(() -> checker, securityContext(false))
                .getSystemInfo(Map.of("check", "true"));
        assertThat(result.getDetails()).containsKey("error");
        Mockito.verifyNoInteractions(checker);
    }

    /// Without `check=true`, as when all system info is asked for, nothing is checked, and it says how to run it.
    @Test
    void testNotAskedToCheck() {
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        final StroomQLCheckerSystemInfo systemInfo = new StroomQLCheckerSystemInfo(() -> checker,
                securityContext(true));
        assertThat(systemInfo.getSystemInfo().getDescription()).contains("check=true");
        assertThat(systemInfo.getSystemInfo(Map.of()).getDetails()).isEmpty();
        assertThat(systemInfo.getSystemInfo(Map.of("check", "false")).getDetails()).isEmpty();
        assertThat(systemInfo.getParamInfo()).singleElement()
                .satisfies(param -> assertThat(param.getName()).isEqualTo("check"));
        Mockito.verifyNoInteractions(checker);
    }

    private static SecurityContext securityContext(final boolean admin) {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.getUserRef()).thenReturn(UserRef.builder().uuid("user").build());
        Mockito.when(securityContext.isAdmin()).thenReturn(admin);
        return securityContext;
    }
}
