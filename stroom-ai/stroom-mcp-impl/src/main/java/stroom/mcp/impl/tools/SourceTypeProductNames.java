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

import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolText;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The names a reader knows each source type's product by, asked of a side call for the per-source-type System/Name
/// form, as the agent may name none (for ExchangeOnline and MicrosoftTeams, say) though asked to, leaving the form only
/// the records' own values and the user to type "Exchange Online" and "Microsoft Teams". Only for the source types the
/// agent named none for: its own names come first.
final class SourceTypeProductNames {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SourceTypeProductNames.class);

    static final String SYSTEM = "You name software products for an audit log's EventSource/System/Name. Given the "
                                 + "source types of one log feed (the names its records give them), give for each "
                                 + "the product's name as its users know it, in its vendor's usual spelling and "
                                 + "spacing (e.g. ExchangeOnline: Exchange Online). Leave out any source type you "
                                 + "don't recognise as a product rather than guess. Answer with one JSON object and "
                                 + "nothing else: {\"names\": [{\"source_type\": <source type>, \"name\": <product "
                                 + "name>}, ...]}, the list empty if none.";
    /// The JSON schema of the answer [#SYSTEM] asks for.
    static final String SCHEMA = "{\"type\": \"object\", \"properties\": {\"names\": "
                                 + SideCallJson.rowsSchema("source_type", "name")
                                 + "}, \"required\": [\"names\"], \"additionalProperties\": false}";
    // The longest name kept: a product's name, not a sentence.
    private static final int LONGEST = 60;
    private static final int MOST_TOKENS = 400;
    private static final SideCallCache<Map<String, String>> ASKED = new SideCallCache<>();

    private SourceTypeProductNames() {
    }

    /// @param sideCalls The session's side calls, or null.
    /// @param build     The build, scoping the answers kept.
    /// @param types     The group's source types, or null.
    /// @param named     The names the agent gave already, by source type.
    /// @return A name for each source type the agent gave none for, where the side call knows it: none where there are
    ///         no side calls, no source type is left, or the names couldn't be had.
    static Map<String, String> missing(final ModelSideCalls sideCalls,
                                       final String build,
                                       final Collection<String> types,
                                       final Map<String, String> named) {
        return missing(sideCalls, build, types, named, new SideCallRun());
    }

    /// As [#missing(ModelSideCalls, String, Collection, Map)], saying in the run where the names couldn't be had.
    ///
    /// @param sideCalls The session's side calls, or null.
    /// @param build     The build, scoping the answers kept.
    /// @param types     The group's source types, or null.
    /// @param named     The names the agent gave already, by source type.
    /// @param run       Where names that couldn't be had (no answer, or one that couldn't be read twice) are said.
    /// @return As the other.
    static Map<String, String> missing(final ModelSideCalls sideCalls,
                                       final String build,
                                       final Collection<String> types,
                                       final Map<String, String> named,
                                       final SideCallRun run) {
        if (sideCalls == null || !sideCalls.available() || NullSafe.isEmptyCollection(types)) {
            return Map.of();
        }
        final List<String> left = types.stream()
                .filter(type -> NullSafe.isBlankString(NullSafe.get(named, map -> map.get(type))))
                .sorted(ToolText::compare)
                .toList();
        if (left.isEmpty()) {
            return Map.of();
        }
        final String question = "Source types: " + String.join(", ", left);
        final Map<String, String> answer;
        try {
            answer = ASKED.get(sideCalls.via() + "\n" + build + "\n" + question, key -> ask(sideCalls, question));
        } catch (final RuntimeException e) {
            // A stopped run stops; a name that couldn't be had is left for the user to type, said, and asked again
            // next time (never kept as none).
            SideCallRun.stopping(e);
            LOGGER.debug("No product names: {}", e.getMessage());
            run.note("The product names of " + String.join(", ", left) + " couldn't be had (" + SideCallRun.why(e)
                     + "): none is suggested in the System/Name form; the next draft asks again.");
            return Map.of();
        }
        final Map<String, String> out = new LinkedHashMap<>();
        left.forEach(type -> NullSafe.consume(answer.get(type), name -> out.put(type, name)));
        return out;
    }

    /// @param text The side call's answer.
    /// @param types The source types asked.
    /// @return Each asked source type's name: one line, not blank and at most [#LONGEST] characters; others dropped.
    ///         Null where the answer can't be read (no JSON object, or one with no list of names but not empty), so
    ///         that it is asked again rather than kept as naming none.
    static Map<String, String> read(final String text, final Collection<String> types) {
        final Map<String, Object> answer = SideCallJson.object(text);
        if (answer == null || !(answer.isEmpty() || answer.get("names") instanceof List)) {
            return null;
        }
        final Map<String, String> json = Objects.requireNonNullElse(SideCallJson.rows(answer.get("names"),
                "source_type", "name"), Map.of());
        final Map<String, String> out = new LinkedHashMap<>();
        json.forEach((type, name) -> {
            final String said = name == null || "null".equals(name)
                    ? ""
                    : name.strip();
            if (types.contains(String.valueOf(type)) && !said.isEmpty() && said.length() <= LONGEST
                && said.lines().count() == 1) {
                out.put(String.valueOf(type), said);
            }
        });
        return out;
    }

    // The names: an answer that can't be read is asked once more, then a SideCallException (never kept).
    private static Map<String, String> ask(final ModelSideCalls sideCalls, final String question) {
        final List<String> types = List.of(question.substring(question.indexOf(':') + 1).strip().split(", "));
        return sideCalls.askReadable(new ModelSideCalls.Question(SYSTEM, question, MOST_TOKENS, SCHEMA),
                text -> read(text, types));
    }
}
