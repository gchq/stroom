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

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.sample.SampleProfiler;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/// Whether a field's values read as EventSource/Generator's: the event-logging schema's "thing that generated the
/// event", the application, service or OS entity whose name is a namespace for the event's type ids, which may
/// differ per record (decided by the user 2026-12-02). Judged by the values' shape alone, never by a list of
/// products: names (words, not numbers, ids, addresses, times or paths), few of them for the records, and not
/// classes' paths, components inside an application (a logger's Java class). Dotted names of any other kind (a
/// service's address, a package) are unclear, for the agent and the user to settle.
public final class GeneratorValues {

    /// The most characters of a name.
    static final int MAX_LENGTH = 64;
    /// The most words of a name.
    static final int MAX_WORDS = 5;
    // The share of the values that must read as names.
    private static final double NAME_SHARE = 0.9;
    // The fewest distinct values always few enough; past them, at most one for every two records.
    private static final int FEW_VALUES = 3;
    // A dotted name of three parts or more, each starting with a letter (signin.amazonaws.com,
    // com.example.ledger.AuditLogger).
    private static final Pattern DOTTED_NAME = Pattern.compile("[A-Za-z_$][\\w$-]*(\\.[A-Za-z_$][\\w$-]*){2,}");
    // A class's path: package parts in lower case, then the class's name, capitalised (com.example.ledger.AuditLogger).
    private static final Pattern CLASS_PATH = Pattern.compile("([a-z_$][\\w$]*\\.){2,}[A-Z][\\w$]*");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Set<String> NOT_NAMES = Set.of("ip", "integer", "decimal", "boolean");

    private GeneratorValues() {
        // Static only.
    }

    /// @param values A field's values, one per record holding it (null or blank ones aside).
    /// @return What they read as.
    public static Verdict of(final List<String> values) {
        if (values == null) {
            return Verdict.NO_VALUES;
        }
        final List<String> given = values.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::strip)
                .toList();
        if (given.isEmpty()) {
            return Verdict.NO_VALUES;
        }
        final long classes = given.stream().filter(value -> CLASS_PATH.matcher(value).matches()).count();
        if (classes * 2 > given.size()) {
            return Verdict.COMPONENT_PATHS;
        }
        final long dotted = given.stream().filter(value -> DOTTED_NAME.matcher(value).matches()).count();
        if (dotted * 2 > given.size()) {
            return Verdict.DOTTED_NAMES;
        }
        final long names = given.stream().filter(GeneratorValues::readsAsName).count();
        if (names < NAME_SHARE * given.size()) {
            return Verdict.NOT_NAMES;
        }
        final int distinct = new HashSet<>(given).size();
        if (distinct > FEW_VALUES && distinct * 2 > given.size()) {
            return Verdict.TOO_MANY;
        }
        return Verdict.NAMES;
    }

    // A name: short, a few words, more letters than digits, not a time, an address, a number or a path.
    private static boolean readsAsName(final String value) {
        if (value.length() > MAX_LENGTH || WHITESPACE.split(value).length > MAX_WORDS
            || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0) {
            return false;
        }
        final String type = SampleProfiler.valueType(value);
        if (NOT_NAMES.contains(type) || type.startsWith("timestamp")) {
            return false;
        }
        final long letters = value.chars().filter(Character::isLetter).count();
        final long digits = value.chars().filter(Character::isDigit).count();
        return letters > 0 && letters > digits && !ToolText.isBlank(value);
    }


    // --------------------------------------------------------------------------------


    /// What a field's values read as.
    public enum Verdict {
        /// The names of what emitted the events: Generator's.
        NAMES("their values name what emitted each event"),
        /// Classes' paths: a component inside the application (a logger's class).
        COMPONENT_PATHS("its values are classes' paths, components inside the application (such as a logger's "
                        + "class), not what emitted the event"),
        /// Other dotted names: a service's address or a package, which may or may not be what emitted the event.
        DOTTED_NAMES("its values are dotted names (a service's address, a package): unclear whether they name what "
                     + "emitted the event"),
        /// Not names: numbers, ids, addresses, times, paths or sentences.
        NOT_NAMES("its values don't read as names (numbers, ids, addresses, times, paths or sentences)"),
        /// Names, but nearly one per record: no namespace of event types.
        TOO_MANY("it has nearly as many values as records, more than the applications or services emitting "
                 + "them would be"),
        /// No values to judge.
        NO_VALUES("it holds no values in the sample");

        private final String why;

        Verdict(final String why) {
            this.why = why;
        }

        /// @return Why a field so judged is, or isn't, Generator, for a note.
        public String why() {
            return why;
        }
    }
}
