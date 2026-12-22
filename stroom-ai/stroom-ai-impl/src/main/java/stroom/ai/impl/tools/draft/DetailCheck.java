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

import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.EventSchema.Child;

import java.util.List;
import java.util.function.Function;

/// The schema's checks the draft makes of a catalogued event's elements: why an `event_detail` can't be an action
/// element ([SourceNotes#detailProblem]), as a function giving the reason or null; and whether an element takes Data
/// ([#takesData(String)]). A plain function (a test's) knows no element taking Data.
@FunctionalInterface
public interface DetailCheck extends Function<String, String> {

    /// Whether the element at a path below Event may hold Data, as the schema says (in event-logging 4.1.0 a View's
    /// Folder may; a Search's Query/Advanced/Term may not). Where it may, the generator writes the Data in its place
    /// in the element's content, as it puts every element in schema order.
    ///
    /// @param path A plain path below Event to an element, e.g. `EventDetail/Move/Source/Object`.
    /// @return True if the schema lets it hold Data; false for a path it doesn't know, or where nothing is known.
    default boolean takesData(final String path) {
        return false;
    }

    /// Whether the schema has an element at a path below Event (event-logging 3.5.2 has no EventSource/SessionId,
    /// 4.1.0 has), for the draft to place a field by its name only where the build's version can hold it.
    ///
    /// @param path A plain path below Event to an element, e.g. `EventSource/SessionId`.
    /// @return True if the schema has it, or where nothing is known.
    default boolean hasElement(final String path) {
        return true;
    }

    /// @param schema The event-logging schema of the build's version.
    /// @return Its checks.
    static DetailCheck of(final EventSchema schema) {
        return new DetailCheck() {
            @Override
            public String apply(final String detail) {
                return SourceNotes.detailProblem(schema, detail);
            }

            @Override
            public boolean hasElement(final String path) {
                return resolves(schema, path);
            }

            @Override
            public boolean takesData(final String path) {
                final List<Child> chain;
                try {
                    chain = schema.resolve(path);
                } catch (final IllegalArgumentException e) {
                    return false;
                }
                return !chain.isEmpty() && !schema.isLeaf(chain.getLast().decl())
                       && schema.children(chain.getLast().decl()).stream()
                               .anyMatch(child -> "Data".equals(child.name()));
            }
        };
    }

    /// The schema's elements alone, for a draft with no catalogue: no event_detail is checked ([#apply] gives null)
    /// and no element is known to take Data, as with no check at all.
    ///
    /// @param schema The event-logging schema of the build's version.
    /// @return Its check of which elements it has ([#hasElement(String)]).
    static DetailCheck elementsOf(final EventSchema schema) {
        return new DetailCheck() {
            @Override
            public String apply(final String detail) {
                return null;
            }

            @Override
            public boolean hasElement(final String path) {
                return resolves(schema, path);
            }
        };
    }

    // Whether the schema has the element at the path below Event.
    private static boolean resolves(final EventSchema schema, final String path) {
        try {
            schema.resolve(path);
            return true;
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }
}
