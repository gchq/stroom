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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/// The EventSource forms a test world was shown: one a group (System, Generator, Device), then the optional values'
/// (decided by the user 2026-12-14).
final class EventSourceForms {

    /// How each EventSource form's message starts.
    static final String FORM = "EventSource ";
    /// A sequence's first form: one asking of the EventSource values.
    static final Predicate<String> FIRST = intro -> intro.startsWith(FORM) && intro.contains("(1 of ");
    /// Any EventSource form.
    static final Predicate<String> ANY = intro -> intro.startsWith(FORM);

    private EventSourceForms() {
        // Static only.
    }

    /// @param world The world.
    /// @return Every EventSource form shown, its message and fields, one after another.
    static String shown(final TranslationWorld world) {
        final List<String> out = new ArrayList<>();
        for (int i = 0; i < world.asked.size(); i++) {
            if (world.asked.get(i).startsWith(FORM)) {
                out.add(world.asked.get(i) + " " + world.formsShown.get(i));
            }
        }
        return String.join("\n", out);
    }

    /// @param world The world.
    /// @return The messages of the EventSource forms shown, in order.
    static List<String> intros(final TranslationWorld world) {
        return world.asked.stream().filter(ANY).toList();
    }
}
