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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The errors a build's records accept for its pipelines, as triage reads them.
class TestBuildProgressImpl {

    private static final String BUILD = "acme-v1";

    private final BuildWorld world = new BuildWorld();
    private final BuildPlan plan = new BuildPlan(new FakeBuildFacts(), world.guard(),
            new Consent(() -> Mockito.mock(AiAuditLog.class)), new BuildMemory());
    private final BuildProgressImpl progress = new BuildProgressImpl(() -> plan, world::records);

    @Test
    void warningsTheUserAcceptedForTheBuildAreBenignForItsPipelinesAndANewKindIsStillRaised() {
        world.inBuild(BUILD, PipelineDoc.TYPE, "Acme-Events", "p1");
        world.records().rememberAcceptedWarnings(BUILD, List.of(AcceptedErrors.entry("decorationFilter",
                "Lookup - Key not found (map 'Logins', key 'system')", "service accounts have no HR record",
                "2026-12-09", null)));

        final List<AcceptedErrors.Entry> accepted = progress.acceptedErrors("p1");
        final Map<String, Object> triaged = ErrorTriage.bundled().triage(List.of(
                        ErrorTriage.marker("WARN", "decorationFilter",
                                "Lookup - Key not found (map 'Logins', key 'svc-backup')", Map.of()),
                        ErrorTriage.marker("WARN", "decorationFilter", "Lookup - Map 'Roles' not found", Map.of())),
                Set.of(), null, 3, accepted);

        assertThat(accepted).hasSize(1);
        final List<Object> acceptedFlags = ((List<?>) triaged.get("groups")).stream()
                .map(group -> ((Map<?, ?>) group).get("accepted"))
                .map(Object.class::cast)
                .toList();
        assertThat(acceptedFlags).hasSize(2).containsOnlyOnce(true);
        assertThat(progress.acceptedErrors("not-in-a-build")).isEmpty();
    }
}
