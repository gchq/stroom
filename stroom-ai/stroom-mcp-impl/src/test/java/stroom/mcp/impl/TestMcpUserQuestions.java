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

package stroom.mcp.impl;

import stroom.ai.impl.tools.UserQuestions;
import stroom.util.shared.UserRef;

import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema.ClientCapabilities;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import io.modelcontextprotocol.spec.McpSchema.ElicitResult.Action;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestMcpUserQuestions {

    private static final UserRef ALICE = UserRef.builder().uuid("alice").subjectId("alice").build();

    @Test
    void aFormsTitleIsStroomAiChatsAloneSoAnMcpClientIsSentTheFormWithoutIt() {
        final McpForms forms = Mockito.mock(McpForms.class);
        final McpAsyncServerExchange exchange = Mockito.mock(McpAsyncServerExchange.class);
        final McpSession session = new McpSession("s-alice", ALICE, new Implementation("client", "1"),
                ClientCapabilities.builder().elicitation().build(), McpSession.TransportKeeper.NONE);
        final Map<String, Object> form = Map.of("type", "object", "properties", Map.of());
        final ElicitResult answer = new ElicitResult(Action.ACCEPT, Map.of());
        Mockito.when(forms.ask(session, exchange, "Promote build 'b'", form)).thenReturn(answer);
        final UserQuestions questions = new McpUserQuestions(session, exchange, forms, McpCallSlot.none());

        final ElicitResult result = questions.ask("promote_build", "c1", "Promote build 'b'",
                UserQuestions.titled(form, "Promote the build"));

        assertThat(result).isSameAs(answer);
        Mockito.verify(forms).ask(session, exchange, "Promote build 'b'", form);
    }
}
