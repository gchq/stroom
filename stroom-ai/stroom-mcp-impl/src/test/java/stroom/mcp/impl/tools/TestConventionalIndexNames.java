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

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestConventionalIndexNames {

    @Test
    void theBuildsNameIsGivenTheConventionsIndexName() {
        // The agent passed the build's name, and the form offered it as the index name.
        assertThat(ConventionalIndexNames.proposal("azure-audit-v1.0", "ecs")).hasValueSatisfying(proposal -> {
            assertThat(proposal.name()).isEqualTo("stroom-ecs-azure-audit-v1");
            assertThat(proposal.why()).isEqualTo("'azure-audit-v1.0' isn't named as the ecs convention names "
                                                 + "indexes (stroom-ecs-<source>-v<n>, e.g. "
                                                 + "'stroom-ecs-azure-audit-v1')");
        });
        assertThat(ConventionalIndexNames.proposal("Azure_Audit V1", "stroom-flat"))
                .hasValueSatisfying(proposal -> assertThat(proposal.name()).isEqualTo("stroom-azure-audit-v1"));
        // The convention's own words aren't repeated.
        assertThat(ConventionalIndexNames.proposal("stroom-ecs-netskope", "ecs"))
                .hasValueSatisfying(proposal -> assertThat(proposal.name()).isEqualTo("stroom-ecs-netskope-v1"));
    }

    @Test
    void aVersionedNameAVariableNameOrAnotherConventionIsLeftAsItIs() {
        assertThat(ConventionalIndexNames.proposal("stroom-ecs-azure-messaging-v1", "ecs")).isEmpty();
        assertThat(ConventionalIndexNames.proposal("ecs-fortios-v2", "ecs")).isEmpty();
        assertThat(ConventionalIndexNames.proposal("{feed}-events", "ecs")).isEmpty();
        assertThat(ConventionalIndexNames.proposal("azure-audit-v1.0", "custom")).isEmpty();
        assertThat(ConventionalIndexNames.proposal("azure-audit-v1.0", null)).isEmpty();
        assertThat(ConventionalIndexNames.proposal(" ", "ecs")).isEmpty();
        assertThat(ConventionalIndexNames.proposal("v1.0", "ecs")).isEmpty();
    }
}
