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

import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/// A skill's (or an AGENTS doc's) `## Characterise` section (decided by the user 2026-11-28): how a site's fields
/// are used when `activity_timeline` characterises what a person was working on. The tool knows nothing of what a
/// field means: a site says which fields the model is given and how their values are shown, and the tool applies
/// that generically, to what the model sees and to the text signature that asks alike items once, never to the
/// timeline's tables or evidence; a `transform` also changes the timeline's event and span labels (decided by the
/// user 2026-11-29: a site fixes its own words). Each line is one of:
///
/// - `- use: <field>, <field>`: the only fields of an event given to the characterisation (a value from no field,
///   e.g. one read from the Events XML, isn't given either);
/// - `- ignore: <field>, <field>`: fields never given (e.g. a query string that may carry secrets); over `use`, and
///   a union: a field ignored anywhere that applies stays ignored (a skill adds to the list, never takes from it);
/// - `- transform <field>: <op>; <op>`: the field's value changed before it is given, the operations in order, each
///   of a fixed set knowing nothing of what a field means ([#OPERATIONS]): `query names only` (in a value shaped
///   like `scheme://host/path?k=v&...`, the parameters' names kept and their values dropped), `mask tokens [n]`
///   (runs of at least n, default [#DEFAULT_TOKEN_CHARS], letters, digits, `+`, `_` or `-` (and `=` padding)
///   holding both a letter and a digit, as `<token>`), `cut middle <n>` (at most n characters, the start and end
///   kept, an ellipsis between), `lowercase`, and `replace /<regex>/ with <text>` (the text literal, empty for none);
///   the same operations change a label's part read from the field ([#transformed]), an Action read from the
///   Events XML by its path ([#actionPath], else [#ANY_ACTION_PATH]); `use` and `ignore` never hide a label's part;
/// - `- by event type <type>: <role> <field>, <role> <field>`: for events of the type (its TypeId, or its element
///   and Action, e.g. `Process/Execute`), the fields the characterisation reads for a role ([#ROLES]) in place of
///   the source's; `action` names the field holding the event's action, the verb its label leads with
///   (the timeline's event and span labels), with the field's `transform` applied.
///
/// Without any such line characterising is exactly as it is with no section. An AGENTS doc's lines apply to the
/// indexes where it is, the most specific doc's line of each kind winning; a running skill's line of a kind
/// overrides the docs' ([#over]); `ignore` lines alone are joined, not overridden.
public final class CharacterisePolicy {

    /// The section's heading, as a skill's sections are keyed (lower case).
    public static final String SECTION = "characterise";

    /// The roles a `by event type` line may give a field, as the characterisation reads an event.
    public static final String APPLICATION = "application";
    public static final String TITLE = "title";
    public static final String OBJECT = "object";
    public static final String TEXT = "text";
    /// The role of the field holding an event's action, for its label only.
    public static final String ACTION = "action";
    /// The roles, in order.
    public static final List<String> ROLES = List.of(APPLICATION, TITLE, OBJECT, TEXT, ACTION);

    /// The operations a `transform` line may name.
    public static final String QUERY_NAMES_ONLY = "query names only";
    public static final String MASK_TOKENS = "mask tokens";
    public static final String CUT_MIDDLE = "cut middle";
    public static final String LOWERCASE = "lowercase";
    public static final String REPLACE = "replace";
    /// The operations, as a fix names them.
    public static final List<String> OPERATIONS = List.of(QUERY_NAMES_ONLY, MASK_TOKENS + " [<n>]",
            CUT_MIDDLE + " <n>", LOWERCASE, REPLACE + " /<regex>/ with <text>");

    /// The Events XML path a `transform` line names to change any element's Action in a label.
    public static final String ANY_ACTION_PATH = "EventDetail/*/Action";

    /// A token's least length by default.
    public static final int DEFAULT_TOKEN_CHARS = 24;
    /// The least and most a `mask tokens` line may set.
    public static final int MIN_TOKEN_CHARS = 8;
    public static final int MAX_TOKEN_CHARS = 1_000;
    /// The least and most characters a `cut middle` line may keep.
    public static final int MIN_CUT_CHARS = 10;
    public static final int MAX_CUT_CHARS = 10_000;
    /// The longest regex and replacement text a `replace` may give.
    public static final int MAX_REGEX_CHARS = 200;
    public static final int MAX_REPLACEMENT_CHARS = 100;
    /// The most operations a field's line may give.
    public static final int MAX_OPERATIONS = 10;
    /// The token a masked run becomes.
    public static final String TOKEN = "<token>";

    static final String USE_KEY = "use";
    static final String IGNORE_KEY = "ignore";
    static final String TRANSFORM_KEY = "transform";
    static final String BY_TYPE_KEY = "by event type";
    private static final List<String> KEYS = List.of(USE_KEY, IGNORE_KEY, TRANSFORM_KEY + " <field>",
            BY_TYPE_KEY + " <type>");
    // What each role may be called on a by event type line.
    private static final Map<String, String> ROLE_NAMES = Map.of(
            APPLICATION, APPLICATION,
            "process", APPLICATION,
            TITLE, TITLE,
            "window title", TITLE,
            OBJECT, OBJECT,
            TEXT, TEXT,
            "message", TEXT,
            ACTION, ACTION);
    private static final Pattern TRANSFORM = Pattern.compile("^transform\\s+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BY_TYPE = Pattern.compile("^by\\s+event\\s+type\\s+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern MASK = Pattern.compile("^mask\\s+tokens(?:\\s+(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CUT = Pattern.compile("^cut\\s+middle\\s+(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern QUERY_NAMES = Pattern.compile("^query\\s+names\\s+only$", Pattern.CASE_INSENSITIVE);
    private static final Pattern REPLACE_OP = Pattern.compile("^replace\\s+/(.*)/\\s+with(?:\\s+(.*))?$",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    // A role and its field on a by event type line, e.g. `object url.path`.
    private static final Pattern ROLE_FIELD = Pattern.compile("^(window title|[a-z]+)\\s+(\\S+)$",
            Pattern.CASE_INSENSITIVE);
    // A query string: after a '?', up to a fragment, a space or another '?'.
    private static final Pattern QUERY = Pattern.compile("\\?([^\\s#?]*)");
    private static final Pattern TOKEN_CHARS = Pattern.compile("[A-Za-z0-9+_-]+={0,2}");
    // An Action's path in the Events XML, e.g. `EventDetail/Authenticate/Action`.
    private static final Pattern ACTION_PATH = Pattern.compile("^EventDetail/[^/]+/Action$");
    // A group repeated that itself repeats, e.g. (a+)+: a regex that can take exponential time.
    private static final Pattern NESTED_QUANTIFIER = Pattern.compile("\\([^)]*[+*}][^)]*\\)\\s*[+*{]");

    /// No section: characterising as it is without one.
    public static final CharacterisePolicy NONE = new CharacterisePolicy(null, null, Map.of(), Map.of(),
            Map.of(), List.of());

    private final List<String> use;
    private final List<String> ignore;
    private final Map<String, List<Operation>> transforms;
    private final Map<String, Map<String, String>> byType;
    // Where each kind of line came from (`use`, `ignore <field>`, `transform <field>`, `by event type <type>`).
    private final Map<String, String> fromOf;
    private final List<String> problems;

    private CharacterisePolicy(final List<String> use,
                               final List<String> ignore,
                               final Map<String, List<Operation>> transforms,
                               final Map<String, Map<String, String>> byType,
                               final Map<String, String> fromOf,
                               final List<String> problems) {
        this.use = use == null
                ? null
                : List.copyOf(use);
        this.ignore = ignore == null
                ? null
                : List.copyOf(ignore);
        this.transforms = copyOf(transforms);
        final Map<String, Map<String, String>> types = new LinkedHashMap<>();
        byType.forEach((type, roles) -> types.put(type, Collections.unmodifiableMap(new LinkedHashMap<>(roles))));
        this.byType = Collections.unmodifiableMap(types);
        this.fromOf = Collections.unmodifiableMap(new LinkedHashMap<>(fromOf));
        this.problems = List.copyOf(problems);
    }

    /// Reads a `## Characterise` section; a line the tools can't read is left out, with why ([#problems]).
    ///
    /// @param lines The section's lines, below its heading; null or blank for none.
    /// @param from  Where it is written, as a result names it (e.g. "the skill 'Leaver review'").
    /// @return The policy.
    public static CharacterisePolicy parse(final String lines, final String from) {
        final Builder builder = new Builder();
        for (final String line : NullSafe.string(lines).split("\\R")) {
            final String stripped = line.stripLeading();
            if (stripped.startsWith("- ") || stripped.startsWith("* ")) {
                NullSafe.consume(builder.read(line.strip()), builder.problems::add);
            }
        }
        final Map<String, String> fromOf = new LinkedHashMap<>();
        final String where = NullSafe.string(from);
        if (builder.use != null) {
            fromOf.put(USE_KEY, where);
        }
        NullSafe.list(builder.ignore).forEach(field -> fromOf.put(IGNORE_KEY + " " + field, where));
        builder.transforms.keySet().forEach(field -> fromOf.put(TRANSFORM_KEY + " " + field, where));
        builder.byType.keySet().forEach(type -> fromOf.put(BY_TYPE_KEY + " " + type, where));
        return new CharacterisePolicy(builder.use, builder.ignore, builder.transforms, builder.byType, fromOf,
                builder.problems);
    }

    /// @param lines A section's lines, below its heading.
    /// @return Each line the tools leave out, with why.
    public static List<String> unread(final String lines) {
        return parse(lines, null).problems();
    }

    /// This policy's lines over a more general one's: of each kind (`use`, each field's `transform`, each type's
    /// `by event type`), this one's where it has the line, else the general one's; `ignore` the two lists joined
    /// (this one's fields first), so a field ignored by the general one stays ignored; the general one's problems
    /// kept after its own.
    ///
    /// @param general The more general policy (an AGENTS doc higher up, or the AGENTS docs under a skill's).
    /// @return The two together.
    public CharacterisePolicy over(final CharacterisePolicy general) {
        if (general == null || general.isEmpty() && general.problems.isEmpty()) {
            return this;
        }
        // This policy's lines first, so where its lines come from is said first.
        final Map<String, String> fromOf = new LinkedHashMap<>(this.fromOf);
        general.fromOf.forEach(fromOf::putIfAbsent);
        final Map<String, List<Operation>> mergedTransforms = new LinkedHashMap<>(general.transforms);
        mergedTransforms.putAll(transforms);
        final Map<String, Map<String, String>> mergedTypes = new LinkedHashMap<>();
        general.byType.forEach((type, roles) -> {
            if (byType.keySet().stream().noneMatch(own -> own.equalsIgnoreCase(type))) {
                mergedTypes.put(type, roles);
            } else {
                fromOf.remove(BY_TYPE_KEY + " " + type);
            }
        });
        mergedTypes.putAll(byType);
        final List<String> mergedIgnore = ignore == null && general.ignore == null
                ? null
                : Builder.union(ignore, NullSafe.list(general.ignore));
        final List<String> mergedProblems = new ArrayList<>(problems);
        general.problems.stream().filter(problem -> !mergedProblems.contains(problem)).forEach(mergedProblems::add);
        return new CharacterisePolicy(use != null
                ? use
                : general.use, mergedIgnore, mergedTransforms, mergedTypes, fromOf, mergedProblems);
    }

    /// @return True if no line sets anything: characterising as without a section.
    public boolean isEmpty() {
        return use == null && ignore == null && transforms.isEmpty() && byType.isEmpty();
    }

    /// @return The fields `use` lines name, or null where none does (every field given).
    public List<String> use() {
        return use;
    }

    /// @return The fields `ignore` lines name; empty for none.
    public List<String> ignore() {
        return NullSafe.list(ignore);
    }

    /// @return Each field's operations, in order.
    public Map<String, List<Operation>> transforms() {
        return transforms;
    }

    /// @return Each event type's roles, each role's field, by the type as written.
    public Map<String, Map<String, String>> byType() {
        return byType;
    }

    /// @param type An event type, as an event's TypeId or its element and Action.
    /// @return The roles a `by event type` line gives it, compared whatever the case; empty for none.
    public Map<String, String> rolesOf(final String type) {
        if (type == null) {
            return Map.of();
        }
        return byType.entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(type))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(Map.of());
    }

    /// @return Every field the lines name, once each, in order: those used, ignored, transformed and given a role.
    public List<String> fields() {
        final Set<String> out = new LinkedHashSet<>(NullSafe.list(use));
        out.addAll(NullSafe.list(ignore));
        out.addAll(transforms.keySet());
        byType.values().forEach(roles -> out.addAll(roles.values()));
        return List.copyOf(out);
    }

    /// @return The fields the `by event type` lines give roles, once each: fetched with the events.
    public List<String> typeFields() {
        final Set<String> out = new LinkedHashSet<>();
        byType.values().forEach(roles -> out.addAll(roles.values()));
        return List.copyOf(out);
    }

    /// @param field A field.
    /// @return Where the line naming it in the policy came from, or null if none does.
    public String fromOf(final String field) {
        // An ignore first: it wins over a use.
        if (NullSafe.list(ignore).contains(field)) {
            return fromOf.get(IGNORE_KEY + " " + field);
        }
        if (NullSafe.list(use).contains(field)) {
            return fromOf.get(USE_KEY);
        }
        if (transforms.containsKey(field)) {
            return fromOf.get(TRANSFORM_KEY + " " + field);
        }
        for (final Map.Entry<String, Map<String, String>> type : byType.entrySet()) {
            if (type.getValue().containsValue(field)) {
                return fromOf.get(BY_TYPE_KEY + " " + type.getKey());
            }
        }
        return null;
    }

    /// @return Where its lines came from, each once, in order.
    public List<String> from() {
        return fromOf.values().stream().filter(NullSafe::isNonBlankString).distinct().toList();
    }

    /// @param field A field.
    /// @return True if a value of the field may be given to the characterisation: not ignored, and used where `use`
    /// lines name fields.
    public boolean gives(final String field) {
        if (field == null) {
            return use == null;
        }
        return !NullSafe.list(ignore).contains(field) && (use == null || use.contains(field));
    }

    /// @param field A field, or null for a value from no field.
    /// @param value Its value.
    /// @return The value as the characterisation is given it: null where the field isn't given, else with the
    /// field's operations applied in order.
    public String apply(final String field, final String value) {
        if (value == null || !gives(field)) {
            return null;
        }
        return transformed(field, value);
    }

    /// @param field A field, or null for a value from no field.
    /// @param value Its value, or null.
    /// @return The value with the field's `transform` operations applied in order, whether or not the field is
    /// given to the characterisation (`use` and `ignore` say only what the model is given): as an event's label
    /// shows it. The value itself where the field has no `transform` line.
    public String transformed(final String field, final String value) {
        if (value == null || field == null) {
            return value;
        }
        String out = value;
        for (final Operation operation : transforms.getOrDefault(field, List.of())) {
            out = operation.apply(out);
        }
        return out;
    }

    /// @param element An EventDetail element, e.g. `Authenticate`.
    /// @return The Events XML path of its Action, as a `transform` line names it, e.g.
    /// `EventDetail/Authenticate/Action`; null for no element.
    public static String actionPath(final String element) {
        return NullSafe.isBlankString(element)
                ? null
                : "EventDetail/" + element.strip() + "/Action";
    }

    /// @param field A field a line names.
    /// @return True if it is an Action's Events XML path (e.g. `EventDetail/Authenticate/Action`, or
    /// [#ANY_ACTION_PATH]): read from the XML for a label, never an index's field.
    public static boolean isActionPath(final String field) {
        return field != null && ACTION_PATH.matcher(field).matches();
    }

    /// @return Each line left out, with why.
    public List<String> problems() {
        return problems;
    }

    /// @return What the lines do, in words, e.g. `use url.full, host.name; transform url.full: query names only`.
    public String text() {
        final List<String> parts = new ArrayList<>();
        if (use != null) {
            parts.add("use " + String.join(", ", use));
        }
        if (ignore != null) {
            parts.add("ignore " + String.join(", ", ignore));
        }
        transforms.forEach((field, operations) -> parts.add("transform " + field + ": " + String.join("; ",
                operations.stream().map(Operation::text).toList())));
        byType.forEach((type, roles) -> {
            final List<String> each = new ArrayList<>();
            roles.forEach((role, field) -> each.add(role + " " + field));
            parts.add("event type " + type + ": " + String.join(", ", each));
        });
        return String.join("; ", parts);
    }

    private static Map<String, List<Operation>> copyOf(final Map<String, List<Operation>> transforms) {
        final Map<String, List<Operation>> out = new LinkedHashMap<>();
        transforms.forEach((field, operations) -> out.put(field, List.copyOf(operations)));
        return Collections.unmodifiableMap(out);
    }

    private static String normalise(final String text) {
        return InstructionRules.stripChars(NullSafe.string(text).strip(), "`*").strip().toLowerCase(Locale.ROOT);
    }

    private static String field(final String text) {
        return InstructionRules.stripChars(NullSafe.string(text).strip(), "`*").strip();
    }

    // The operations of a transform line, split at ';' (one inside a replace's /regex/ is the regex's).
    private static List<String> split(final String value) {
        final List<String> out = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        // 0: no regex begun in this operation, 1: inside a replace's regex, 2: past its end.
        int regex = 0;
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (c == '/' && regex == 0
                && current.toString().strip().toLowerCase(Locale.ROOT).startsWith(REPLACE)) {
                regex = 1;
            } else if (c == '/' && regex == 1 && value.charAt(i - 1) != '\\') {
                regex = 2;
            }
            if (c == ';' && regex != 1) {
                out.add(current.toString().strip());
                current.setLength(0);
                regex = 0;
            } else {
                current.append(c);
            }
        }
        out.add(current.toString().strip());
        return out.stream().filter(part -> !part.isEmpty()).toList();
    }

    // A value with each query string's values dropped, its parameters' names kept.
    private static String queryNamesOnly(final String value) {
        final Matcher matcher = QUERY.matcher(value);
        final StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            final List<String> names = new ArrayList<>();
            for (final String parameter : matcher.group(1).split("&")) {
                final int equals = parameter.indexOf('=');
                final String name = equals < 0
                        ? parameter
                        : parameter.substring(0, equals);
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement("?" + String.join("&", names)));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    // A value with each opaque run of at least the given length masked: letters, digits, '+', '_' or '-' (with a
    // base64 value's '=' padding), holding both a letter and a digit.
    private static String maskTokens(final String value, final int chars) {
        final Matcher matcher = TOKEN_CHARS.matcher(value);
        final StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            final String run = matcher.group();
            final boolean opaque = run.length() >= chars && run.chars().anyMatch(Character::isDigit)
                                   && run.chars().anyMatch(Character::isLetter);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(opaque
                    ? TOKEN
                    : run));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String cutMiddle(final String value, final int chars) {
        if (value.length() <= chars) {
            return value;
        }
        final int end = (chars - 1) / 2;
        final int start = chars - 1 - end;
        return value.substring(0, start) + "…" + value.substring(value.length() - end);
    }


    // --------------------------------------------------------------------------------


    /// One of a `transform` line's operations.
    ///
    /// @param name        Its name, of [#OPERATIONS] (without its arguments).
    /// @param number      Its number: a `mask tokens` least length, a `cut middle` length; else 0.
    /// @param regex       A `replace`'s regex, else null.
    /// @param replacement A `replace`'s text, else null.
    public record Operation(String name, int number, Pattern regex, String replacement) {

        /// @param value A value.
        /// @return It with the operation applied.
        public String apply(final String value) {
            if (value == null) {
                return null;
            }
            return switch (name) {
                case QUERY_NAMES_ONLY -> queryNamesOnly(value);
                case MASK_TOKENS -> maskTokens(value, number);
                case CUT_MIDDLE -> cutMiddle(value, number);
                case LOWERCASE -> value.toLowerCase(Locale.ROOT);
                case REPLACE -> regex.matcher(value).replaceAll(Matcher.quoteReplacement(replacement));
                default -> value;
            };
        }

        /// @return It as written, e.g. `mask tokens 24`.
        public String text() {
            return switch (name) {
                case MASK_TOKENS, CUT_MIDDLE -> name + " " + number;
                case REPLACE -> name + " /" + regex.pattern() + "/ with " + (replacement.isEmpty()
                        ? "\"\""
                        : replacement);
                default -> name;
            };
        }
    }


    // --------------------------------------------------------------------------------


    // The lines read so far.
    private static final class Builder {

        private List<String> use;
        private List<String> ignore;
        private final Map<String, List<Operation>> transforms = new LinkedHashMap<>();
        private final Map<String, Map<String, String>> byType = new LinkedHashMap<>();
        private final List<String> problems = new ArrayList<>();

        // Reads a line; why it is left out, or null.
        private String read(final String line) {
            final Matcher bullet = InstructionRules.BULLET.matcher(line);
            if (!bullet.matches()) {
                return "'" + line + "' isn't '- <key>: <value>'";
            }
            final String key = normalise(bullet.group(1));
            final String value = bullet.group(2).strip();
            final String written = field(bullet.group(1));
            final Matcher transform = TRANSFORM.matcher(written);
            if (transform.matches()) {
                return transform(line, field(transform.group(1)), value);
            }
            final Matcher type = BY_TYPE.matcher(written);
            if (type.matches()) {
                return byType(line, field(type.group(1)), value);
            }
            return switch (key) {
                case USE_KEY -> {
                    final List<String> fields = InstructionRules.fieldNames(value);
                    if (fields.isEmpty()) {
                        yield "'" + line + "' names no field";
                    }
                    use = union(use, fields);
                    yield null;
                }
                case IGNORE_KEY -> {
                    final List<String> fields = InstructionRules.fieldNames(value);
                    if (fields.isEmpty()) {
                        yield "'" + line + "' names no field";
                    }
                    ignore = union(ignore, fields);
                    yield null;
                }
                default -> "'" + line + "' names no key the tools know (" + String.join(", ", KEYS) + ")";
            };
        }

        private static List<String> union(final List<String> before, final List<String> more) {
            final Set<String> out = new LinkedHashSet<>(NullSafe.list(before));
            out.addAll(more);
            return new ArrayList<>(out);
        }

        private String transform(final String line, final String field, final String value) {
            if (field.isEmpty()) {
                return "'" + line + "' names no field ('- transform <field>: <operation>; <operation>')";
            }
            final List<Operation> operations = new ArrayList<>();
            for (final String text : split(value)) {
                final Object read = operation(text);
                if (read instanceof final String why) {
                    return "'" + line + "': " + why;
                }
                operations.add((Operation) read);
            }
            if (operations.isEmpty()) {
                return "'" + line + "' names no operation (" + String.join(", ", OPERATIONS) + ")";
            }
            if (operations.size() > MAX_OPERATIONS) {
                return "'" + line + "' gives more than " + MAX_OPERATIONS + " operations";
            }
            if (transforms.containsKey(field)) {
                problems.add("'" + line + "': " + field + " is transformed twice; the last line is used");
            }
            transforms.put(field, operations);
            return null;
        }

        // An operation read, or why it can't be.
        private static Object operation(final String text) {
            final String stripped = InstructionRules.stripChars(text.strip(), "`").strip();
            if (QUERY_NAMES.matcher(stripped).matches()) {
                return new Operation(QUERY_NAMES_ONLY, 0, null, null);
            }
            if (LOWERCASE.equalsIgnoreCase(stripped)) {
                return new Operation(LOWERCASE, 0, null, null);
            }
            final Matcher mask = MASK.matcher(stripped);
            if (mask.matches()) {
                final Integer chars = mask.group(1) == null
                        ? Integer.valueOf(DEFAULT_TOKEN_CHARS)
                        : number(mask.group(1));
                if (chars == null || chars < MIN_TOKEN_CHARS || chars > MAX_TOKEN_CHARS) {
                    return "'" + stripped + "' needs a length from " + MIN_TOKEN_CHARS + " to " + MAX_TOKEN_CHARS;
                }
                return new Operation(MASK_TOKENS, chars, null, null);
            }
            final Matcher cut = CUT.matcher(stripped);
            if (cut.matches()) {
                final Integer chars = number(cut.group(1));
                if (chars == null || chars < MIN_CUT_CHARS || chars > MAX_CUT_CHARS) {
                    return "'" + stripped + "' needs a length from " + MIN_CUT_CHARS + " to " + MAX_CUT_CHARS;
                }
                return new Operation(CUT_MIDDLE, chars, null, null);
            }
            final Matcher replace = REPLACE_OP.matcher(stripped);
            if (replace.matches()) {
                return replace(stripped, replace.group(1), NullSafe.string(replace.group(2)).strip());
            }
            return "'" + stripped + "' is no operation the tools know (" + String.join(", ", OPERATIONS) + ")";
        }

        private static Object replace(final String text, final String regex, final String written) {
            if (regex.isEmpty() || regex.length() > MAX_REGEX_CHARS) {
                return "'" + text + "' needs a regex of 1 to " + MAX_REGEX_CHARS + " characters";
            }
            final String replacement = written.length() >= 2 && written.startsWith("\"") && written.endsWith("\"")
                    ? written.substring(1, written.length() - 1)
                    : written;
            if (replacement.length() > MAX_REPLACEMENT_CHARS) {
                return "'" + text + "' has a text longer than " + MAX_REPLACEMENT_CHARS + " characters";
            }
            if (NESTED_QUANTIFIER.matcher(regex).find()) {
                return "'" + text + "' repeats a group that repeats itself (e.g. (a+)+), which can take very long";
            }
            final Pattern pattern;
            try {
                pattern = Pattern.compile(regex);
            } catch (final PatternSyntaxException e) {
                return "'" + text + "' has a regex that isn't one (" + e.getDescription() + ")";
            }
            if (pattern.matcher("").matches()) {
                return "'" + text + "' has a regex that matches nothing at all, so it would add the text everywhere";
            }
            return new Operation(REPLACE, 0, pattern, replacement);
        }

        private static Integer number(final String text) {
            try {
                return Integer.parseInt(text.strip());
            } catch (final NumberFormatException e) {
                return null;
            }
        }

        private String byType(final String line, final String type, final String value) {
            if (type.isEmpty()) {
                return "'" + line + "' names no event type";
            }
            final Map<String, String> roles = new LinkedHashMap<>();
            for (final String part : value.split(",")) {
                final String text = InstructionRules.stripChars(part.strip(), "`").strip();
                if (text.isEmpty()) {
                    continue;
                }
                final Matcher matcher = ROLE_FIELD.matcher(text);
                final String role = matcher.matches()
                        ? ROLE_NAMES.get(matcher.group(1).toLowerCase(Locale.ROOT))
                        : null;
                if (role == null) {
                    return "'" + line + "': '" + text + "' isn't '<role> <field>' (the role one of "
                           + String.join(", ", ROLES) + ")";
                }
                roles.put(role, field(matcher.group(2)));
            }
            if (roles.isEmpty()) {
                return "'" + line + "' gives no role ('<role> <field>', the role one of " + String.join(", ", ROLES)
                       + ")";
            }
            if (byType.keySet().stream().anyMatch(known -> known.equalsIgnoreCase(type))) {
                problems.add("'" + line + "': event type " + type + " is given twice; the last line is used");
                byType.keySet().removeIf(known -> known.equalsIgnoreCase(type));
            }
            byType.put(type, roles);
            return null;
        }
    }
}
