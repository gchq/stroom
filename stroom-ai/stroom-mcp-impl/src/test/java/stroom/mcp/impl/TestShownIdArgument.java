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

import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.UserQuestions;
import stroom.mcp.impl.tools.Consent;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/// Every tool whose calls can ask the user's consent declares `shown_id` in its input schema. Seen in the Haiku eval
/// (2026-12-12): create_processor_filter's refusal asked for the call again with `shown_id`, which no schema listed,
/// and the model made the call seven times without it.
class TestShownIdArgument {

    private static final List<String> OWN_PACKAGES = List.of("stroom.ai.impl", "stroom.mcp.impl");

    @Test
    void everyToolThatCanAskConsentDeclaresShownId() {
        final Set<String> asking = new TreeSet<>();
        final Set<String> declaring = new TreeSet<>();
        for (final StroomTool tool : new EveryTool().tools()) {
            final String name = tool.definition().name();
            if (reachesConsent(tool.getClass())) {
                asking.add(name);
            }
            final Map<String, Object> schema = McpToolSchemas.inputSchema(tool.offeredDefinition().general()
                    .parameters());
            if (((Map<?, ?>) schema.get("properties")).containsKey(UserQuestions.SHOWN_ARG)) {
                declaring.add(name);
            }
        }
        assertThat(declaring).as("tools offering shown_id").isEqualTo(asking);
        // The tool the eval saw, and one that can't ask (it only reads).
        assertThat(declaring).contains("create_processor_filter").doesNotContain("describe_feed");
    }

    // True if the class, or any class of these packages it holds (fields, followed), holds a Consent.
    private static boolean reachesConsent(final Class<?> start) {
        final Set<Class<?>> seen = new HashSet<>();
        final Deque<Class<?>> todo = new ArrayDeque<>(List.of(start));
        while (!todo.isEmpty()) {
            final Class<?> type = todo.pop();
            if (!seen.add(type)) {
                continue;
            }
            if (Consent.class.equals(type)) {
                return true;
            }
            for (Class<?> c = type; c != null && own(c); c = c.getSuperclass()) {
                for (final Field field : c.getDeclaredFields()) {
                    types(field.getGenericType(), todo);
                }
            }
        }
        return false;
    }

    private static void types(final Type type, final Deque<Class<?>> todo) {
        if (type instanceof final ParameterizedType parameterized) {
            types(parameterized.getRawType(), todo);
            for (final Type argument : parameterized.getActualTypeArguments()) {
                types(argument, todo);
            }
        } else if (type instanceof final Class<?> c && own(c)) {
            todo.push(c);
        }
    }

    private static boolean own(final Class<?> c) {
        return OWN_PACKAGES.stream().anyMatch(prefix -> c.getName().startsWith(prefix));
    }
}
