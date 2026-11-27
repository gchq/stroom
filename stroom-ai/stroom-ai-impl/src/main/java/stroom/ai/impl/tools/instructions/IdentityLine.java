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

package stroom.ai.impl.tools.instructions;

import stroom.index.shared.LuceneIndexDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// An `## Accounts` section's `- identity:` line (decided by the user 2026-11-27): the index that ties a person id to
/// the accounts the person holds, written as
///
/// `- identity: <type> <name> {<uuid>}, person <field>, accounts <field>[, privileged <field>[ = <value>]]
/// [, status <field>[ left <value>|<value>]][, people <array>][, time <field>]`
///
/// The index is referred to by its type (Stroom's `ElasticIndex` or `Index`, or as shown, "Elastic Index" or "Lucene
/// Index", any case), then its name, its uuid (in braces), or both: the type settles how it is read and tells indexes
/// of one name apart; left out, the line still works where one index has the name. The fields are the site's own
/// paths:
///
/// - `person`: the person's id; `accounts`: an account they hold (in a nested field or array of the person's
///   document, or one document an account);
/// - `privileged`: whether an account is privileged (true, yes, y or 1; or, with `= <value>`, that value);
/// - `status`: the person's status, saying they have left by one of the words [#LEFT_WORDS] (or, with
///   `left <value>|<value>`, those values);
/// - `people`: for a periodic dump, the array holding its people (e.g. `Persona`), the person's and accounts' fields
///   then written under it (`Persona.Id`) or relative to it (`Id`);
/// - `time`: a periodic dump's time field: the latest dump at or before a period's end is the one read, earlier
///   dumps saying when a person or an account first and last appeared.
///
/// A skill's line overrides the AGENTS doc's for its runs, and a call's for itself. No field name is built in.
///
/// @param type             The index's type as Stroom names it ([#ELASTIC] or [#LUCENE]), or null if left out.
/// @param name             Its name, or null if only its uuid is written.
/// @param uuid             Its uuid, or null if only its name is written.
/// @param personField      The person id's field.
/// @param accountsField    The accounts' field.
/// @param privilegedField  The privileged field, or null.
/// @param privilegedValue  The privileged field's value that says so, or null for a true value.
/// @param statusField      The status field, or null.
/// @param leftValues       The status values saying the person has left; empty for [#LEFT_WORDS].
/// @param peopleArray      A dump's people array, or null for a document a person (or an account).
/// @param timeField        A dump's time field, or null for none (no dumps).
/// @param text             The line as written, stripped.
/// @param from             Where it is written, e.g. "the AGENTS doc in /Indexes"; null if not known.
public record IdentityLine(String type,
                           String name,
                           String uuid,
                           String personField,
                           String accountsField,
                           String privilegedField,
                           String privilegedValue,
                           String statusField,
                           List<String> leftValues,
                           String peopleArray,
                           String timeField,
                           String text,
                           String from) {

    /// The line's key.
    public static final String KEY = "identity";
    /// Stroom's type of an Elastic Index.
    public static final String ELASTIC = ElasticIndexDoc.TYPE;
    /// Stroom's type of a Lucene index.
    public static final String LUCENE = LuceneIndexDoc.TYPE;
    /// The status words saying a person has left, whatever the case, where the line gives none of its own.
    public static final Set<String> LEFT_WORDS = Set.of("left", "leaver", "terminated", "inactive", "disabled",
            "departed", "former", "ended");

    private static final String PERSON = "person";
    private static final String ACCOUNTS = "accounts";
    private static final String PRIVILEGED = "privileged";
    private static final String STATUS = "status";
    private static final String PEOPLE = "people";
    private static final String TIME = "time";
    private static final Pattern UUID_IN_BRACES = Pattern.compile("\\{\\s*([0-9A-Za-z-]+)\\s*}");
    private static final Pattern BARE_UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    // The ways a type is written, longest first, so 'Elastic Index' is read before a name starting 'Index'.
    private static final Map<String, String> TYPES = types();

    /// Copies the list.
    public IdentityLine {
        leftValues = List.copyOf(NullSafe.list(leftValues));
    }

    /// @param line A line of an `## Accounts` section.
    /// @return True if it is an `- identity:` line (well written or not).
    public static boolean isIdentity(final String line) {
        final Matcher bullet = InstructionRules.BULLET.matcher(NullSafe.string(line));
        return bullet.matches() && KEY.equalsIgnoreCase(InstructionRules.stripChars(bullet.group(1).strip(), "`*")
                .strip());
    }

    /// @param lines A section's lines, below its heading.
    /// @param from  Where they are written, as a result names it.
    /// @return Its first identity line the tools read, if any.
    public static Optional<IdentityLine> first(final String lines, final String from) {
        for (final String line : NullSafe.string(lines).split("\\R")) {
            final Optional<IdentityLine> read = parse(line, from);
            if (read.isPresent()) {
                return read;
            }
        }
        return Optional.empty();
    }

    /// @param line A line.
    /// @param from Where it is written.
    /// @return It read, or empty if it isn't an identity line or can't be read ([#problem] says why).
    public static Optional<IdentityLine> parse(final String line, final String from) {
        if (!isIdentity(line) || problem(line) != null) {
            return Optional.empty();
        }
        final Matcher bullet = InstructionRules.BULLET.matcher(line);
        if (!bullet.matches()) {
            return Optional.empty();
        }
        final List<String> items = items(bullet.group(2));
        final Ref ref = ref(items.getFirst());
        final Map<String, String> fields = fields(items.subList(1, items.size()));
        final String privileged = fields.get(PRIVILEGED);
        String privilegedField = privileged;
        String privilegedValue = null;
        if (privileged != null && privileged.contains("=")) {
            privilegedField = privileged.substring(0, privileged.indexOf('=')).strip();
            privilegedValue = privileged.substring(privileged.indexOf('=') + 1).strip();
        }
        final String status = fields.get(STATUS);
        String statusField = status;
        final List<String> left = new ArrayList<>();
        if (status != null) {
            final String[] words = SPACE.split(status, 3);
            statusField = words[0];
            if (words.length == 3 && words[1].equalsIgnoreCase("left")) {
                for (final String value : words[2].split("\\|")) {
                    if (!value.isBlank()) {
                        left.add(value.strip());
                    }
                }
            }
        }
        return Optional.of(new IdentityLine(ref.type(), ref.name(), ref.uuid(), fields.get(PERSON),
                fields.get(ACCOUNTS), privilegedField, privilegedValue, statusField, left, fields.get(PEOPLE),
                fields.get(TIME), line.strip(), from));
    }

    /// @param line A line.
    /// @return Why the tools can't read it as an identity line, or null if they can or it isn't one.
    public static String problem(final String line) {
        if (!isIdentity(line)) {
            return null;
        }
        final Matcher bullet = InstructionRules.BULLET.matcher(line);
        if (!bullet.matches()) {
            return null;
        }
        final String quoted = "'" + line.strip() + "'";
        final List<String> items = items(bullet.group(2));
        if (items.isEmpty()) {
            return quoted + " names no index";
        }
        final Ref ref = ref(items.getFirst());
        if (ref.name() == null && ref.uuid() == null) {
            return quoted + " names no index (its type, then its name or {uuid})";
        }
        final Map<String, String> fields = new LinkedHashMap<>();
        for (final String item : items.subList(1, items.size())) {
            final String[] words = SPACE.split(item, 2);
            final String key = words[0].toLowerCase(Locale.ROOT);
            if (!Set.of(PERSON, ACCOUNTS, PRIVILEGED, STATUS, PEOPLE, TIME).contains(key)) {
                return quoted + ": '" + item + "' isn't one of person, accounts, privileged, status, people or "
                       + "time, each followed by its field";
            }
            if (words.length < 2 || words[1].isBlank()) {
                return quoted + ": '" + item + "' names no field";
            }
            if (fields.put(key, words[1].strip()) != null) {
                return quoted + " gives " + key + " twice";
            }
            if (!Set.of(PRIVILEGED, STATUS).contains(key) && SPACE.matcher(words[1].strip()).find()) {
                return quoted + ": '" + item + "' is a key and one field";
            }
        }
        if (!fields.containsKey(PERSON)) {
            return quoted + " has no person field ('person <field>')";
        }
        if (!fields.containsKey(ACCOUNTS)) {
            return quoted + " has no accounts field ('accounts <field>')";
        }
        final String privileged = fields.get(PRIVILEGED);
        if (privileged != null && privileged.contains("=")
            && (privileged.substring(0, privileged.indexOf('=')).isBlank()
                || privileged.substring(privileged.indexOf('=') + 1).isBlank())) {
            return quoted + ": privileged is '<field>' or '<field> = <value>'";
        }
        final String status = fields.get(STATUS);
        if (status != null) {
            final String[] words = SPACE.split(status, 3);
            if (words.length == 2 || (words.length == 3 && !words[1].equalsIgnoreCase("left"))) {
                return quoted + ": status is '<field>' or '<field> left <value>|<value>'";
            }
        }
        return null;
    }

    /// @param type The index's type as Stroom names it.
    /// @return It as a line writes it: "Elastic Index" or "Lucene Index".
    public static String shown(final String type) {
        return ELASTIC.equals(type)
                ? "Elastic Index"
                : LUCENE.equals(type)
                        ? "Lucene Index"
                        : NullSafe.string(type);
    }

    /// @param type The index's type as Stroom names it.
    /// @param name Its name.
    /// @param uuid Its uuid.
    /// @return The reference as a line writes it in full, e.g. `Elastic Index Identities {7f3c...}`.
    public static String reference(final String type, final String name, final String uuid) {
        return shown(type) + " " + NullSafe.string(name) + " {" + uuid + "}";
    }

    /// @return The index as the line refers to it, e.g. "Elastic Index Identities {7f3c...}".
    public String reference() {
        return (type == null
                ? ""
                : shown(type) + " ") + NullSafe.string(name) + (uuid == null
                ? ""
                : (name == null
                        ? ""
                        : " ") + "{" + uuid + "}");
    }

    /// @param type The index's type.
    /// @param name Its name.
    /// @param uuid Its uuid.
    /// @return This line written in full, the index referred to by its type, name and uuid.
    public String written(final String type, final String name, final String uuid) {
        final StringBuilder sb = new StringBuilder("- ").append(KEY).append(": ")
                .append(reference(type, name, uuid))
                .append(", ").append(PERSON).append(' ').append(personField)
                .append(", ").append(ACCOUNTS).append(' ').append(accountsField);
        if (privilegedField != null) {
            sb.append(", ").append(PRIVILEGED).append(' ').append(privilegedField);
            NullSafe.consume(privilegedValue, value -> sb.append(" = ").append(value));
        }
        if (statusField != null) {
            sb.append(", ").append(STATUS).append(' ').append(statusField);
            if (!leftValues.isEmpty()) {
                sb.append(" left ").append(String.join("|", leftValues));
            }
        }
        NullSafe.consume(peopleArray, people -> sb.append(", ").append(PEOPLE).append(' ').append(people));
        NullSafe.consume(timeField, time -> sb.append(", ").append(TIME).append(' ').append(time));
        return sb.toString();
    }

    /// @param from Where it is written.
    /// @return The same line, cited as written there.
    public IdentityLine withFrom(final String from) {
        return new IdentityLine(type, name, uuid, personField, accountsField, privilegedField, privilegedValue,
                statusField, leftValues, peopleArray, timeField, text, from);
    }

    /// @param field One of the line's fields.
    /// @return It as the index's mapping names it: under the people array where the line has one (`Persona.Id` of
    /// `Id` or of `Persona.Id`); else as written. Null for null.
    public String path(final String field) {
        if (field == null || peopleArray == null || field.equals(peopleArray) || field.startsWith(peopleArray + ".")) {
            return field;
        }
        return peopleArray + "." + field;
    }

    /// @param field One of the line's fields.
    /// @return It below the people array (`Id` of `Persona.Id`), where the line has one; else as written.
    public String relative(final String field) {
        if (field == null || peopleArray == null || !field.startsWith(peopleArray + ".")) {
            return field;
        }
        return field.substring(peopleArray.length() + 1);
    }

    /// @return The fields the line names, as the index's mapping names them, each once: person, accounts, then
    /// privileged, status and time where given.
    public List<String> paths() {
        final List<String> out = new ArrayList<>();
        for (final String field : new String[]{path(personField), path(accountsField), path(privilegedField),
                path(statusField), timeField}) {
            if (field != null && !out.contains(field)) {
                out.add(field);
            }
        }
        return out;
    }

    /// @return True if it reads periodic dumps (a time field is given).
    public boolean dumps() {
        return timeField != null;
    }

    /// @param value A privileged field's value.
    /// @return True if it says the account is privileged.
    public boolean privileged(final Object value) {
        if (value == null) {
            return false;
        }
        final String text = String.valueOf(value).strip();
        if (privilegedValue != null) {
            return text.equalsIgnoreCase(privilegedValue);
        }
        return Set.of("true", "yes", "y", "1").contains(text.toLowerCase(Locale.ROOT));
    }

    /// @param value A status field's value.
    /// @return True if it says the person has left.
    public boolean left(final Object value) {
        if (value == null) {
            return false;
        }
        final String text = String.valueOf(value).strip();
        if (!leftValues.isEmpty()) {
            return leftValues.stream().anyMatch(text::equalsIgnoreCase);
        }
        return LEFT_WORDS.contains(text.toLowerCase(Locale.ROOT));
    }

    /// @return It as a result names it, e.g. "'- identity: ...' (the AGENTS doc in /Indexes)".
    public String cited() {
        return "'" + text + "'" + (from == null
                ? ""
                : " (" + from + ")");
    }

    // The line's items: the index first (empty where none is written), then each key and field.
    private static List<String> items(final String value) {
        final List<String> out = new ArrayList<>();
        for (final String item : NullSafe.string(value).split(",")) {
            final String text = SPACE.matcher(InstructionRules.stripChars(item.strip(), "`.").strip())
                    .replaceAll(" ");
            if (!text.isEmpty() || out.isEmpty()) {
                out.add(text);
            }
        }
        return out;
    }

    private static Map<String, String> fields(final List<String> items) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String item : items) {
            final String[] words = SPACE.split(item, 2);
            if (words.length == 2) {
                out.putIfAbsent(words[0].toLowerCase(Locale.ROOT), words[1].strip());
            }
        }
        return out;
    }

    // The index as written: its type (where it leads), then its name, its uuid in braces, or both.
    private static Ref ref(final String item) {
        String text = item.strip();
        String type = null;
        final String lower = text.toLowerCase(Locale.ROOT);
        for (final Map.Entry<String, String> entry : TYPES.entrySet()) {
            if (lower.equals(entry.getKey()) || lower.startsWith(entry.getKey() + " ")) {
                type = entry.getValue();
                text = text.substring(entry.getKey().length()).strip();
                break;
            }
        }
        String uuid = null;
        final Matcher braces = UUID_IN_BRACES.matcher(text);
        if (braces.find()) {
            uuid = braces.group(1);
            text = (text.substring(0, braces.start()) + text.substring(braces.end())).strip();
        } else if (BARE_UUID.matcher(text).matches()) {
            uuid = text;
            text = "";
        }
        return new Ref(type, text.isEmpty()
                ? null
                : text, uuid);
    }

    private static Map<String, String> types() {
        final Map<String, String> out = new LinkedHashMap<>();
        out.put("elastic index", ELASTIC);
        out.put("lucene index", LUCENE);
        out.put("elasticindex", ELASTIC);
        out.put("luceneindex", LUCENE);
        out.put("index", LUCENE);
        return out;
    }


    // --------------------------------------------------------------------------------


    // The index as a line refers to it.
    private record Ref(String type, String name, String uuid) {

    }
}
