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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemasWorld;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/// An event's outcome and Action checked against its action element.
class TestEventMeaning {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);

    @Test
    void anActionTheElementTakesIsGivenAsTheSchemaSpellsIt() {
        final EventMeaning.Parts parts = EventMeaning.parts(SCHEMA, "event type Grant", "Authorise", null, "modify");

        assertThat(parts.problems()).isEmpty();
        assertThat(parts.action()).isEqualTo("Modify");
    }

    @Test
    void aRefusedActionNamingAnActionElementOfItsOwnSaysSo() {
        // Eval cases 133 and 135 (Haiku, 2026-12-01): an account created written as Authorise with the Action
        // Create, refused without saying Create is an action element of its own.
        final EventMeaning.Parts parts = EventMeaning.parts(SCHEMA, "event type Account-Create", "Authorise",
                null, "Create");

        assertThat(parts.action()).isNull();
        assertThat(parts.problems()).singleElement().asString()
                .contains("EventDetail/Authorise/Action takes only Request, Modify", "not 'Create'")
                .contains("Create is an action element of its own (EventDetail/Create): worth a look");
        // Whatever its case.
        assertThat(EventMeaning.parts(SCHEMA, "event type Account-Create", "Authorise", null, "create").problems())
                .singleElement().asString().contains("(EventDetail/Create): worth a look");
    }

    @Test
    void aRefusedActionNamingNoActionElementSaysNothingMore() {
        final EventMeaning.Parts parts = EventMeaning.parts(SCHEMA, "event type Role-Grant", "Authorise", null,
                "Grant");

        assertThat(parts.problems()).singleElement().asString()
                .contains("Action takes only")
                .doesNotContain("action element of its own");
        // Nor the action element it is written as.
        assertThat(EventMeaning.parts(SCHEMA, "event type Self", "Authorise", null, "Authorise").problems())
                .singleElement().asString().doesNotContain("action element of its own");
    }

    @Test
    void anActionWhereTheElementHasNoneStillNamesTheElementItIs() {
        final EventMeaning.Parts parts = EventMeaning.parts(SCHEMA, "event type Moved", "Update", null, "Move");

        assertThat(parts.problems()).singleElement().asString()
                .contains("has no Action, so leave action out", "Move is an action element of its own");
    }
}
