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

import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.instructions.AgentInstructions.InstructionDoc;
import stroom.docref.DocRef;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The sections of AGENTS docs that the tools apply themselves, rather than only hand to the agent. Each is a
/// heading followed by bullets of the form `- key: value, value`, and a doc's section ends at its next heading.
///
/// - `## Required imports`: shared XSLTs every XSLT of a stage imports (asked for by the user), e.g. Raw Events to
///   Events translations importing Stream-Meta-V1:
///   ```markdown
///   ## Required imports
///   - translation: Stream-Meta-V1
///   - indexing: Common-Index-V1, Lookups-V2
///   ```
/// - `## Component templates`: component templates an environment's index templates always or never compose
///   (asked for by the user):
///   ```markdown
///   ## Component templates
///   - include: logs-ilm-90d, org-base
///   - exclude: legacy-base
///   ```
/// - `## Documentation`: how a pipeline's documentation lays out its Field mapping (asked for by the user): by
///   event type (the default: the fields common to every event type in one table, then a table per event type),
///   or compact:
///   ```markdown
///   ## Documentation
///   - field mapping: compact
///   ```
///
/// - `## Fields`: the fields that hold what the tools look for in the data sources where the doc applies, a field
///   (or several, the first an index has used) a line, e.g. for activity timelines (`activity_timeline`):
///   ```markdown
///   ## Fields
///   - user: Initiator.Id, user.name
///   - host: HostName
///   ```
///   The keys: `user`, `person` (`person id`), `target person` (`target person id`), `target user`, `host`,
///   `application` (`process`), `object`, `title` (a window title), `text` (`message`: free text), `session`
///   (`session id`: a key bounding spans), `element` (`event detail`), `action`, `event type` (`event code`),
///   `feed` (the field naming each event's feed), `domain` (an account's domain, where the account is written
///   without one) and `run as` (the account an elevation ran as), and, for `compare_activity`'s categories and
///   location, `category` and `country`.
/// - `## Accounts`: how a person's other accounts are told where they don't carry the person's id
///   ([AccountRules]), e.g.:
///   ```markdown
///   ## Accounts
///   - domain CORP: admin {user}_a
///   - never: svc_*
///   ```
/// - `## Event types`: an event type's timeline role (`activity_timeline`), a type a line, the type its TypeId or
///   its element and Action (e.g. `Process/Execute`), the role one of `focus`, `active`, `idle`, `open`, `close`,
///   `action` or `ignore`; read after the call's, a skill's and the catalogue's, before the schema's table:
///   ```markdown
///   ## Event types
///   - win-focus: focus
///   - Tun-Ascend: active
///   ```
/// - `## Sources`: the sources a tool reads by default where the call names none, e.g. an activity timeline's
///   (`timeline`), indexes by name or uuid:
///   ```markdown
///   ## Sources
///   - timeline: Endpoint events, Proxy events
///   ```
///
/// - `## Characterise`: how the indexes' fields are used when an activity timeline characterises what a person was
///   working on ([CharacterisePolicy]): the fields given to the model, those never given, their values transformed,
///   and an event type's roles; the same section in a skill overrides it, a kind of line at a time:
///   ```markdown
///   ## Characterise
///   - ignore: url.query
///   - transform url.original: query names only; mask tokens
///   ```
///
/// The docs are given most general first, as [AgentInstructions.Standing#applyingTo] gives them.
public final class InstructionRules {

    /// The stage of the translation XSLTs (Raw Events to Events).
    public static final String TRANSLATION = "translation";
    /// The stage of the XSLTs that write records (Raw Events to Records).
    public static final String RECORDS = "records";
    /// The stage of the indexing XSLTs.
    public static final String INDEXING = "indexing";
    /// The stage of the reference data XSLTs.
    public static final String REFERENCE = "reference";
    /// The stage of the CEF (forwarding) XSLTs.
    public static final String CEF = "cef";
    /// A Field mapping laid out by event type: the common fields in one table, then a table per event type.
    public static final String BY_EVENT_TYPE = "by_event_type";
    /// A Field mapping laid out as one table.
    public static final String COMPACT = "compact";
    /// The field holding the user (or entity) an event is of.
    public static final String USER_FIELD = "user";
    /// The field holding the person an event is of: an id processing decorates each event with, the same for all of
    /// a person's accounts (the user field holds the logon id, which differs by source).
    public static final String PERSON_FIELD = "person";
    /// The field holding the person an event was done to (access granted to them, their password reset, a failed
    /// logon against their account): their person id, as [#PERSON_FIELD] holds the actor's.
    public static final String TARGET_PERSON_FIELD = "target person";
    /// The field holding the account an event was done to, its logon id, as [#USER_FIELD] holds the actor's.
    public static final String TARGET_USER_FIELD = "target user";
    /// The field holding the host an event happened on.
    public static final String HOST_FIELD = "host";
    /// The field holding the application.
    public static final String APPLICATION_FIELD = "application";
    /// The field holding what an event touched (a file, a URL, a subject).
    public static final String OBJECT_FIELD = "object";
    /// The field holding a window's title.
    public static final String TITLE_FIELD = "title";
    /// The field holding free text: a message, an AI chat prompt.
    public static final String TEXT_FIELD = "text";
    /// The field holding a session's key, which bounds spans from the first to the last event sharing it.
    public static final String SESSION_FIELD = "session";
    /// The field naming the feed each event came from.
    public static final String FEED_FIELD = "feed";
    /// The field holding the event-logging EventDetail element an event was written as (e.g. `Authenticate`).
    public static final String ELEMENT_FIELD = "element";
    /// The field holding the event's Action (e.g. `Logon`).
    public static final String ACTION_FIELD = "action";
    /// The field holding the source's own code for the type of event (e.g. a vendor's event id).
    public static final String EVENT_TYPE_FIELD = "event type";
    /// The field holding the source's own category of what an event reached (e.g. a proxy's URL category).
    public static final String CATEGORY_FIELD = "category";
    /// The field holding the country an event came from, as a code (e.g. where a sign-in came from).
    public static final String COUNTRY_FIELD = "country";
    /// The field holding the domain of an event's account, where the account is written without one (`## Accounts`'
    /// domain lines read it).
    public static final String DOMAIN_FIELD = "domain";
    /// The field holding the account an event's user ran as (an elevation: RunAs, a switch of user).
    public static final String RUN_AS_FIELD = "run as";

    /// The event-logging path of each `## Fields` key the field conventions and the index plans kept with the
    /// indexing XSLTs give a field for, as the timeline tools look for them.
    public static final Map<String, String> CONVENTION_PATHS = Map.of(
            USER_FIELD, "EventSource/User/Id",
            PERSON_FIELD, "EventSource/User/UserDetails/Id",
            TARGET_USER_FIELD, "EventDetail/Authorise/User/Id",
            TARGET_PERSON_FIELD, "EventDetail/Authorise/User/UserDetails/Id",
            HOST_FIELD, "EventSource/Device/HostName",
            ACTION_FIELD, "EventDetail/*/Action",
            EVENT_TYPE_FIELD, "EventDetail/TypeId");

    /// What each stage may be called in a doc.
    static final Map<String, String> STAGES = Map.ofEntries(
            Map.entry("translation", TRANSLATION),
            Map.entry("translations", TRANSLATION),
            Map.entry("events", TRANSLATION),
            Map.entry("raw events to events", TRANSLATION),
            Map.entry("raw event to event", TRANSLATION),
            Map.entry("records", RECORDS),
            Map.entry("raw events to records", RECORDS),
            Map.entry("raw event to record", RECORDS),
            Map.entry("indexing", INDEXING),
            Map.entry("reference", REFERENCE),
            Map.entry("reference data", REFERENCE),
            Map.entry("cef", CEF),
            Map.entry("forwarding", CEF));

    /// The heading of the section of `## Fields` lines.
    public static final String FIELDS_SECTION = "Fields";
    /// The heading of the section of required imports.
    public static final String REQUIRED_IMPORTS_SECTION = "Required imports";
    /// The heading of the section of component template rules.
    public static final String COMPONENT_TEMPLATES_SECTION = "Component templates";
    /// The heading of the section of documentation rules.
    public static final String DOCUMENTATION_SECTION = "Documentation";
    /// The heading of the section of event types' timeline roles.
    public static final String EVENT_TYPES_SECTION = "Event types";
    /// The heading of the section of the sources tools read by default.
    public static final String SOURCES_SECTION = "Sources";
    /// The heading of the section of what an activity timeline leaves out (the same section in a skill).
    public static final String EXCLUSIONS_SECTION = "Exclusions";
    /// The heading of the section of the fields an activity timeline keeps with its events (the same section in a
    /// skill).
    public static final String KEEP_FIELDS_SECTION = "Fields to keep";
    /// The heading of the section of how a person's other accounts are told (the same section in a skill).
    public static final String ACCOUNTS_SECTION = "Accounts";
    /// The heading of the section of how the fields are used in characterising (the same section in a skill).
    public static final String CHARACTERISE_SECTION = "Characterise";
    /// The key of a `## Fields to keep` line for every source.
    public static final String ANY_SOURCE = "*";
    /// The most fields a timeline keeps of a source.
    public static final int MAX_KEPT_FIELDS = 10;
    /// The `## Sources` key of an activity timeline's default sources.
    public static final String TIMELINE_SOURCES = "timeline";

    private static final String INCLUDE = "include";
    private static final String EXCLUDE = "exclude";
    static final Map<String, String> COMPONENT_RULES = Map.of(
            "include", INCLUDE,
            "always", INCLUDE,
            "add", INCLUDE,
            "use", INCLUDE,
            "exclude", EXCLUDE,
            "never", EXCLUDE,
            "omit", EXCLUDE,
            "drop", EXCLUDE);
    static final Map<String, String> LAYOUTS = Map.of(
            "by event type", BY_EVENT_TYPE,
            "by_event_type", BY_EVENT_TYPE,
            "per event type", BY_EVENT_TYPE,
            "compact", COMPACT,
            "one table", COMPACT,
            "single table", COMPACT);

    /// What each field may be called in a doc's `## Fields` section.
    static final Map<String, String> FIELDS = Map.ofEntries(
            Map.entry("user", USER_FIELD),
            Map.entry("person", PERSON_FIELD),
            Map.entry("person id", PERSON_FIELD),
            Map.entry("target person", TARGET_PERSON_FIELD),
            Map.entry("target person id", TARGET_PERSON_FIELD),
            Map.entry("target user", TARGET_USER_FIELD),
            Map.entry("host", HOST_FIELD),
            Map.entry("application", APPLICATION_FIELD),
            Map.entry("process", APPLICATION_FIELD),
            Map.entry("object", OBJECT_FIELD),
            Map.entry("title", TITLE_FIELD),
            Map.entry("window title", TITLE_FIELD),
            Map.entry("text", TEXT_FIELD),
            Map.entry("message", TEXT_FIELD),
            Map.entry("session", SESSION_FIELD),
            Map.entry("session id", SESSION_FIELD),
            Map.entry("feed", FEED_FIELD),
            Map.entry("element", ELEMENT_FIELD),
            Map.entry("event detail", ELEMENT_FIELD),
            Map.entry("action", ACTION_FIELD),
            Map.entry("event type", EVENT_TYPE_FIELD),
            Map.entry("event code", EVENT_TYPE_FIELD),
            Map.entry("category", CATEGORY_FIELD),
            Map.entry("country", COUNTRY_FIELD),
            Map.entry("domain", DOMAIN_FIELD),
            Map.entry("run as", RUN_AS_FIELD));
    private static final Pattern FIELDS_HEADING = Pattern.compile("^#{1,6}\\s*fields\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern REQUIRED_HEADING = Pattern.compile("^#{1,6}\\s*required imports\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern COMPONENTS_HEADING = Pattern.compile("^#{1,6}\\s*component templates\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern DOCUMENTATION_HEADING = Pattern.compile("^#{1,6}\\s*documentation\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern EVENT_TYPES_HEADING = Pattern.compile("^#{1,6}\\s*event types\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern SOURCES_HEADING = Pattern.compile("^#{1,6}\\s*sources\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern EXCLUSIONS_HEADING = Pattern.compile("^#{1,6}\\s*exclusions\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern KEEP_FIELDS_HEADING = Pattern.compile("^#{1,6}\\s*fields to keep\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    /// Why an AGENTS doc's `## Scoring` section is left out: it is a skill's only (decided by the user 2026-11-27).
    public static final String SCORING_IN_AGENTS_DOC = "'## Scoring' is a skill's section (what compare_activity "
                                                       + "scores and how it ranks when the skill runs), so an "
                                                       + "AGENTS doc's is left out";
    // A skill's section only: pointed out where an AGENTS doc has one.
    private static final Pattern SCORING_HEADING = Pattern.compile("^#{1,6}\\s*scoring\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern ACCOUNTS_HEADING = Pattern.compile("^#{1,6}\\s*accounts\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    private static final Pattern CHARACTERISE_HEADING = Pattern.compile("^#{1,6}\\s*characterise\\s*$",
            Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
    /// The keys a `## Sources` line may have.
    static final Set<String> SOURCES_KEYS = Set.of(TIMELINE_SOURCES);
    private static final Pattern NEXT_HEADING = Pattern.compile("^#{1,6}\\s", Pattern.MULTILINE);
    static final Pattern BULLET = Pattern.compile("^\\s*[-*]\\s*([^:]+):\\s*(.+)$");
    static final Pattern LAYOUT_BULLET = Pattern.compile("^\\s*[-*]\\s*field mapping( layout)?\\s*:\\s*(.+)$",
            Pattern.CASE_INSENSITIVE);

    private InstructionRules() {
        // Static only.
    }

    /// The imports the applicable AGENTS docs require, by stage. A line naming no known stage is left out, and an
    /// import is given once, from the first (most general) doc that requires it.
    ///
    /// @param applying The docs that apply, most general first.
    /// @return For each stage (e.g. [#TRANSLATION]), the XSLTs (by name, as an `xsl:import` href) its XSLTs must
    /// import, each with the folder of the doc that requires it.
    public static Map<String, List<RequiredImport>> requiredImports(final List<InstructionDoc> applying) {
        final Map<String, List<RequiredImport>> out = new LinkedHashMap<>();
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            for (final String line : section(doc.text(), REQUIRED_HEADING).orElse("").split("\\R")) {
                final Matcher bullet = BULLET.matcher(line);
                final String stage = bullet.matches()
                        ? STAGES.get(stripChars(bullet.group(1).strip(), "`*").toLowerCase(Locale.ROOT))
                        : null;
                if (stage == null) {
                    continue;
                }
                for (final String item : bullet.group(2).split(",")) {
                    final String href = stripChars(item.strip(), "`").strip();
                    final List<RequiredImport> imports = out.computeIfAbsent(stage, k -> new ArrayList<>());
                    if (!href.isEmpty() && imports.stream().noneMatch(found -> found.href().equals(href))) {
                        imports.add(new RequiredImport(href, doc.folder()));
                    }
                }
            }
        }
        out.values().removeIf(List::isEmpty);
        return out;
    }

    /// The component templates the applicable AGENTS docs say index templates always or never compose. A more
    /// specific doc's rule for a name overrides a more general one's.
    ///
    /// @param applying The docs that apply, most general first.
    /// @return The names to include and to exclude, each with the folder of the doc whose rule it is.
    public static ComponentRules componentRules(final List<InstructionDoc> applying) {
        final Map<String, String[]> rules = new LinkedHashMap<>();
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            for (final String line : section(doc.text(), COMPONENTS_HEADING).orElse("").split("\\R")) {
                final Matcher bullet = BULLET.matcher(line);
                final String kind = bullet.matches()
                        ? COMPONENT_RULES.get(stripChars(bullet.group(1).strip(), "`*").toLowerCase(Locale.ROOT))
                        : null;
                if (kind == null) {
                    continue;
                }
                for (final String item : bullet.group(2).split(",")) {
                    final String name = stripChars(item.strip(), "`").strip();
                    if (!name.isEmpty()) {
                        rules.put(name, new String[]{kind, doc.folder()});
                    }
                }
            }
        }
        final List<ComponentRule> include = new ArrayList<>();
        final List<ComponentRule> exclude = new ArrayList<>();
        rules.forEach((name, rule) -> (INCLUDE.equals(rule[0])
                ? include
                : exclude).add(new ComponentRule(name, rule[1])));
        return new ComponentRules(List.copyOf(include), List.copyOf(exclude));
    }

    /// How the applicable AGENTS docs say a pipeline's documentation lays out its Field mapping: the most specific
    /// doc's word.
    ///
    /// @param applying The docs that apply, most general first.
    /// @return The layout ([#BY_EVENT_TYPE] or [#COMPACT]) and the folder of the doc that says so, or empty if
    /// none says.
    public static Optional<FieldMappingLayout> fieldMappingLayout(final List<InstructionDoc> applying) {
        FieldMappingLayout found = null;
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            for (final String line : section(doc.text(), DOCUMENTATION_HEADING).orElse("").split("\\R")) {
                final Matcher bullet = LAYOUT_BULLET.matcher(line);
                final String layout = bullet.matches()
                        ? LAYOUTS.get(stripChars(bullet.group(2).strip(), "`*.").toLowerCase(Locale.ROOT))
                        : null;
                if (layout != null) {
                    found = new FieldMappingLayout(layout, doc.folder());
                }
            }
        }
        return Optional.ofNullable(found);
    }

    /// The fields the applicable AGENTS docs' `## Fields` sections name: the most specific doc's line for each.
    ///
    /// @param applying The docs that apply, most general first.
    /// @return For each field (e.g. [#USER_FIELD]), the fields named (the first an index has is used) and the
    /// folder of the doc that names them.
    public static Map<String, FieldRule> fields(final List<InstructionDoc> applying) {
        final Map<String, FieldRule> out = new LinkedHashMap<>();
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            fieldLines(doc.text()).forEach((key, names) -> out.put(key, new FieldRule(names, doc.folder())));
        }
        return out;
    }

    /// The event types' timeline roles the applicable AGENTS docs' `## Event types` sections give: the most
    /// specific doc's line for each type (types compared whatever their case).
    ///
    /// @param applying The docs that apply, most general first.
    /// @return Each type's role, by the type as written, with the folder of the doc that gives it; a line whose role
    /// isn't one of [TimelineRole#NAMES] is left out.
    public static Map<String, TypeRoleRule> eventTypes(final List<InstructionDoc> applying) {
        final Map<String, TypeRoleRule> out = new LinkedHashMap<>();
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            eventTypeLines(doc.text()).forEach((type, role) -> {
                out.keySet().removeIf(known -> known.equalsIgnoreCase(type));
                out.put(type, new TypeRoleRule(role.role(), doc.folder(), role.period()));
            });
        }
        return out;
    }

    /// @param text A doc's text.
    /// @return Its `## Event types` lines whose role the tools know, by type: a period's role with its kind
    /// (`period_start on_site`).
    static Map<String, TimelinePeriod.RoleText> eventTypeLines(final String text) {
        final Map<String, TimelinePeriod.RoleText> out = new LinkedHashMap<>();
        for (final String line : section(text, EVENT_TYPES_HEADING).orElse("").split("\\R")) {
            final Matcher bullet = BULLET.matcher(line);
            if (!bullet.matches()) {
                continue;
            }
            final String type = stripChars(bullet.group(1).strip(), "`*").strip();
            TimelinePeriod.role(stripChars(bullet.group(2).strip(), "`*.").strip())
                    .filter(role -> !type.isEmpty())
                    .ifPresent(role -> out.put(type, role));
        }
        return out;
    }

    /// What an activity timeline leaves out of an index's events, by the applicable AGENTS docs' `## Exclusions`
    /// sections: every doc's lines, most general first.
    ///
    /// @param applying The docs that apply, most general first.
    /// @return Each line's event type and object (exact, or a prefix ending `*`), with the folder of the doc giving it.
    public static List<ExclusionRule> exclusions(final List<InstructionDoc> applying) {
        final List<ExclusionRule> out = new ArrayList<>();
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            exclusionLines(doc.text()).forEach(line -> out.add(new ExclusionRule(line.type(), line.object(),
                    doc.folder(), doc.docRef())));
        }
        return out;
    }

    /// @param text A doc's text (an AGENTS doc's, or a skill's `## Exclusions` section's own lines).
    /// @return Its `## Exclusions` lines, `- <event type>: <object>`, each an event type and an object, exact or a
    /// prefix ending `*`; a line naming no object is left out (a whole type is an `## Event types` line's `ignore`).
    public static List<ExclusionRule> exclusionLines(final String text) {
        return exclusionsIn(section(text, EXCLUSIONS_HEADING).orElse(""));
    }

    /// @param lines A section's lines, below its heading.
    /// @return Each bullet's event type and object, exact or a prefix ending `*`, with no folder.
    public static List<ExclusionRule> exclusionsIn(final String lines) {
        final List<ExclusionRule> out = new ArrayList<>();
        for (final String line : NullSafe.string(lines).split("\\R")) {
            final Matcher bullet = BULLET.matcher(line);
            if (!bullet.matches()) {
                continue;
            }
            final String type = stripChars(bullet.group(1).strip(), "`*").strip();
            final String object = stripChars(bullet.group(2).strip(), "`").strip();
            if (!type.isEmpty() && !object.isEmpty() && !"*".equals(object)) {
                out.add(new ExclusionRule(type, object, null));
            }
        }
        return out;
    }

    /// The fields an activity timeline keeps with an index's events, by the applicable AGENTS docs' `## Fields to
    /// keep` sections: every doc's lines, most general first.
    ///
    /// @param applying The docs that apply, most general first.
    /// @return Each line's source (an index's name or uuid, or [#ANY_SOURCE]) and fields, with the folder of the doc
    /// giving it.
    public static List<KeepFieldsRule> keptFields(final List<InstructionDoc> applying) {
        final List<KeepFieldsRule> out = new ArrayList<>();
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            keptFieldsIn(section(doc.text(), KEEP_FIELDS_HEADING).orElse("")).forEach(line ->
                    out.add(new KeepFieldsRule(line.source(), line.fields(), doc.folder())));
        }
        return out;
    }

    /// @param text A doc's text.
    /// @return Its `## Fields to keep` lines, with no folder.
    public static List<KeepFieldsRule> keptFieldLines(final String text) {
        return keptFieldsIn(section(text, KEEP_FIELDS_HEADING).orElse(""));
    }

    /// @param lines A section's lines, below its heading (a skill's `## Fields to keep` section).
    /// @return Each bullet `- <index>: <field>, <field>` (or `- *: ...` for every source) as its source and fields,
    /// with no folder; a bullet naming no field is left out.
    public static List<KeepFieldsRule> keptFieldsIn(final String lines) {
        final List<KeepFieldsRule> out = new ArrayList<>();
        for (final String line : NullSafe.string(lines).split("\\R")) {
            final Matcher bullet = BULLET.matcher(line);
            if (!bullet.matches()) {
                continue;
            }
            final String written = stripChars(bullet.group(1).strip(), "`").strip();
            final String source = ANY_SOURCE.equals(written)
                    ? ANY_SOURCE
                    : stripChars(written, "`*").strip();
            final List<String> fields = fieldNames(bullet.group(2));
            if (!source.isEmpty() && !fields.isEmpty()) {
                out.add(new KeepFieldsRule(source, fields, null));
            }
        }
        return out;
    }

    /// @param lines A section's lines, below its heading.
    /// @return Its `- key: value` bullets that [#keptFieldsIn] can't read as a source and fields, each stripped;
    /// prose lines aren't bullets, so aren't among them.
    public static List<String> unreadKeptFields(final String lines) {
        final List<String> out = new ArrayList<>();
        for (final String line : NullSafe.string(lines).split("\\R")) {
            if (BULLET.matcher(line).matches() && keptFieldsIn(line).isEmpty()) {
                out.add(line.strip());
            }
        }
        return out;
    }

    /// How a person's other accounts are told, by the applicable AGENTS docs' `## Accounts` sections: every doc's
    /// lines, most general first ([AccountRules]).
    ///
    /// @param applying The docs that apply, most general first.
    /// @return Each line read, citing the doc's folder.
    public static List<AccountRules.Line> accounts(final List<InstructionDoc> applying) {
        final List<AccountRules.Line> out = new ArrayList<>();
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            out.addAll(AccountRules.parse(accountLines(doc.text()), "the AGENTS doc in " + doc.folder()));
        }
        return out;
    }

    /// The identity source the applicable AGENTS docs name ([IdentityLine]): the most specific doc's `- identity:`
    /// line (where the activity indexes are, or at the root).
    ///
    /// @param applying The docs that apply, most general first.
    /// @return The line, citing the doc's folder; empty if none names one.
    public static Optional<IdentityLine> identity(final List<InstructionDoc> applying) {
        final List<InstructionDoc> docs = NullSafe.list(applying);
        for (int i = docs.size() - 1; i >= 0; i--) {
            final InstructionDoc doc = docs.get(i);
            final Optional<IdentityLine> line = IdentityLine.first(accountLines(doc.text()), "the AGENTS doc in "
                                                                                             + doc.folder());
            if (line.isPresent()) {
                return line;
            }
        }
        return Optional.empty();
    }

    /// How the indexes' fields are used in characterising, by the applicable AGENTS docs' `## Characterise` sections:
    /// each kind of line the most specific doc's ([CharacterisePolicy#over]).
    ///
    /// @param applying The docs that apply, most general first.
    /// @return The lines together, each citing its doc's folder; [CharacterisePolicy#NONE] where none has any.
    public static CharacterisePolicy characterise(final List<InstructionDoc> applying) {
        CharacterisePolicy out = CharacterisePolicy.NONE;
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            final String lines = characteriseLines(doc.text());
            if (!lines.isBlank()) {
                out = CharacterisePolicy.parse(lines, "the AGENTS doc in " + doc.folder()).over(out);
            }
        }
        return out;
    }

    /// @param text A doc's text.
    /// @return Its `## Characterise` section's lines, below the heading; empty if it has none.
    public static String characteriseLines(final String text) {
        return section(text, CHARACTERISE_HEADING).orElse("");
    }

    /// @param text A doc's text.
    /// @return Its `## Accounts` section's lines, below the heading; empty if it has none.
    public static String accountLines(final String text) {
        return section(text, ACCOUNTS_HEADING).orElse("");
    }

    /// The sources a tool reads by default, by the applicable AGENTS docs' `## Sources` section: the most specific
    /// doc's line for the key.
    ///
    /// @param applying The docs that apply, most general first.
    /// @param key      The tool's key, e.g. [#TIMELINE_SOURCES].
    /// @return The sources named (indexes by name or uuid), in order, with the folder of the doc naming them; empty
    /// if none does.
    public static Optional<SourcesRule> sources(final List<InstructionDoc> applying, final String key) {
        SourcesRule found = null;
        for (final InstructionDoc doc : NullSafe.list(applying)) {
            for (final String line : section(doc.text(), SOURCES_HEADING).orElse("").split("\\R")) {
                final Matcher bullet = BULLET.matcher(line);
                if (bullet.matches() && key.equals(normaliseKey(bullet.group(1)))) {
                    final List<String> names = fieldNames(bullet.group(2));
                    if (!names.isEmpty()) {
                        found = new SourcesRule(names, doc.folder());
                    }
                }
            }
        }
        return Optional.ofNullable(found);
    }

    /// The `## Event types` lines the agent would offer for an activity timeline's classification, so a later run
    /// takes the roles from the AGENTS doc rather than classifying again.
    ///
    /// @param roles Each event type's role, in order.
    /// @return The section, its heading and a line each; empty for none.
    public static String eventTypesSection(final Map<String, TimelineRole> roles) {
        final Map<String, String> texts = new LinkedHashMap<>();
        NullSafe.map(roles).forEach((type, role) -> texts.put(type, role.label()));
        return eventTypesTextSection(texts);
    }

    /// The `## Event types` lines the agent would offer, each role as text (a period's with its kind,
    /// `period_start remote_session`).
    ///
    /// @param roles Each event type's role as text, in order.
    /// @return The section, its heading and a line each; empty for none.
    public static String eventTypesTextSection(final Map<String, String> roles) {
        if (NullSafe.isEmptyMap(roles)) {
            return "";
        }
        final StringBuilder sb = new StringBuilder("## ").append(EVENT_TYPES_SECTION).append("\n\n");
        roles.forEach((type, role) -> sb.append("- ").append(type).append(": ").append(role).append('\n'));
        return sb.toString();
    }

    /// @param text A doc's text.
    /// @return Its `## Fields` lines the tools know, by field, each with the fields it names in order.
    static Map<String, List<String>> fieldLines(final String text) {
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final String line : section(text, FIELDS_HEADING).orElse("").split("\\R")) {
            final Matcher bullet = BULLET.matcher(line);
            final String key = bullet.matches()
                    ? FIELDS.get(stripChars(bullet.group(1).strip(), "`*").toLowerCase(Locale.ROOT))
                    : null;
            if (key == null) {
                continue;
            }
            final List<String> names = fieldNames(bullet.group(2));
            if (!names.isEmpty()) {
                out.put(key, List.copyOf(names));
            }
        }
        return out;
    }

    /// The `## Fields` lines of a doc that name no field any of the data sources where it applies has: a slip (e.g.
    /// `Initiator.ID`) the tools would pass over, falling back to the next way of finding the field.
    ///
    /// @param text   A doc's text.
    /// @param fields The fields of the data sources where it applies; empty when none are known, and nothing is said.
    /// @return A problem for each such line.
    public static List<String> fieldProblems(final String text, final Set<String> fields) {
        final List<String> out = new ArrayList<>();
        if (NullSafe.isEmptyCollection(fields)) {
            return out;
        }
        fieldLines(text).forEach((key, names) -> {
            final List<String> missing = names.stream().filter(name -> !fields.contains(name)).toList();
            if (missing.size() == names.size()) {
                out.add("'## Fields' line for " + key + " names no field the data sources where the doc applies have ("
                        + String.join(", ", missing) + ")");
            }
        });
        return out;
    }

    /// What in a doc's sections the tools apply themselves they couldn't apply: a bullet naming no stage, rule or
    /// layout they know, which they leave out without saying. Fine for a note; a slip (e.g. 'indexng') would be a
    /// rule that does nothing, so a proposed doc's are pointed out.
    ///
    /// @param text A doc's text.
    /// @return A problem for each such line.
    public static List<String> problems(final String text) {
        final List<String> out = new ArrayList<>();
        keyProblems(out, text, REQUIRED_HEADING, "Required imports", STAGES.keySet(), BULLET);
        keyProblems(out, text, COMPONENTS_HEADING, "Component templates", COMPONENT_RULES.keySet(), BULLET);
        keyProblems(out, text, FIELDS_HEADING, "Fields", FIELDS.keySet(), BULLET);
        keyProblems(out, text, SOURCES_HEADING, SOURCES_SECTION, SOURCES_KEYS, BULLET);
        for (final String line : section(text, EVENT_TYPES_HEADING).orElse("").split("\\R")) {
            final Matcher bullet = BULLET.matcher(line);
            if (bullet.matches() && TimelinePeriod.role(stripChars(bullet.group(2).strip(), "`*.").strip()).isEmpty()) {
                out.add("'## " + EVENT_TYPES_SECTION + "' line '" + line.strip() + "' names no role the tools know ("
                        + String.join(", ", TimelineRoles.ASKED_ROLES) + "), so it would be left out");
            }
        }
        for (final String line : section(text, EXCLUSIONS_HEADING).orElse("").split("\\R")) {
            final Matcher bullet = BULLET.matcher(line);
            if (bullet.matches() && exclusionsIn(line).isEmpty()) {
                out.add("'## " + EXCLUSIONS_SECTION + "' line '" + line.strip() + "' names no object (an event "
                        + "type's whole events are an '## " + EVENT_TYPES_SECTION + "' line's ignore), so it would "
                        + "be left out");
            }
        }
        for (final String line : unreadKeptFields(section(text, KEEP_FIELDS_HEADING).orElse(""))) {
            out.add("'## " + KEEP_FIELDS_SECTION + "' line '" + line + "' names no source or field, so it would be "
                    + "left out");
        }
        for (final String why : AccountRules.unread(accountLines(text))) {
            out.add("'## " + ACCOUNTS_SECTION + "' line " + why + ", so it would be left out");
        }
        for (final String why : CharacterisePolicy.unread(characteriseLines(text))) {
            out.add("'## " + CHARACTERISE_SECTION + "' line " + why + ", so it would be left out");
        }
        if (SCORING_HEADING.matcher(NullSafe.string(text)).find()) {
            out.add(SCORING_IN_AGENTS_DOC);
        }
        for (final String line : section(text, DOCUMENTATION_HEADING).orElse("").split("\\R")) {
            final Matcher bullet = LAYOUT_BULLET.matcher(line);
            if (bullet.matches()
                && !LAYOUTS.containsKey(stripChars(bullet.group(2).strip(), "`*.").toLowerCase(Locale.ROOT))) {
                out.add("'## Documentation' line '" + line.strip() + "' names no layout the tools know ("
                        + String.join(", ", new TreeSet<>(LAYOUTS.keySet())) + ")");
            }
        }
        return out;
    }

    private static void keyProblems(final List<String> out,
                                    final String text,
                                    final Pattern heading,
                                    final String name,
                                    final Set<String> keys,
                                    final Pattern bulletPattern) {
        for (final String line : section(text, heading).orElse("").split("\\R")) {
            final Matcher bullet = bulletPattern.matcher(line);
            if (bullet.matches()
                && !keys.contains(stripChars(bullet.group(1).strip(), "`*").toLowerCase(Locale.ROOT))) {
                out.add("'## " + name + "' line '" + line.strip() + "' names none the tools know ("
                        + String.join(", ", new TreeSet<>(keys)) + "), so it would be left out");
            }
        }
    }

    /// @param text    A doc's text.
    /// @param heading The section's heading.
    /// @return The text below the heading up to the next heading, or empty if the doc has no such section.
    static Optional<String> section(final String text, final Pattern heading) {
        final Matcher found = heading.matcher(NullSafe.string(text));
        if (!found.find()) {
            return Optional.empty();
        }
        final String rest = text.substring(found.end());
        final Matcher next = NEXT_HEADING.matcher(rest);
        return Optional.of(next.find()
                ? rest.substring(0, next.start())
                : rest);
    }

    /// @param line A line of a doc.
    /// @return The section the tools read whose heading it is ([#FIELDS_SECTION] and so on), or null if it is no
    /// such heading.
    static String typedSection(final String line) {
        final String text = NullSafe.string(line);
        if (FIELDS_HEADING.matcher(text).matches()) {
            return FIELDS_SECTION;
        } else if (REQUIRED_HEADING.matcher(text).matches()) {
            return REQUIRED_IMPORTS_SECTION;
        } else if (COMPONENTS_HEADING.matcher(text).matches()) {
            return COMPONENT_TEMPLATES_SECTION;
        } else if (DOCUMENTATION_HEADING.matcher(text).matches()) {
            return DOCUMENTATION_SECTION;
        } else if (EVENT_TYPES_HEADING.matcher(text).matches()) {
            return EVENT_TYPES_SECTION;
        } else if (SOURCES_HEADING.matcher(text).matches()) {
            return SOURCES_SECTION;
        } else if (EXCLUSIONS_HEADING.matcher(text).matches()) {
            return EXCLUSIONS_SECTION;
        } else if (KEEP_FIELDS_HEADING.matcher(text).matches()) {
            return KEEP_FIELDS_SECTION;
        } else if (ACCOUNTS_HEADING.matcher(text).matches()) {
            return ACCOUNTS_SECTION;
        } else if (CHARACTERISE_HEADING.matcher(text).matches()) {
            return CHARACTERISE_SECTION;
        }
        return null;
    }

    /// @param line A line of a doc.
    /// @return True if it is a `## Scoring` heading, a skill's section only.
    static boolean isScoringHeading(final String line) {
        return SCORING_HEADING.matcher(NullSafe.string(line)).matches();
    }

    /// @param line A line of a doc.
    /// @return True if the tools take it as a heading, ending the section above it.
    static boolean isHeading(final String line) {
        return NEXT_HEADING.matcher(NullSafe.string(line)).find() || typedSection(line) != null;
    }

    /// @param section A section the tools read, e.g. [#FIELDS_SECTION].
    /// @return The keys its `- key: value` lines may have (for [#DOCUMENTATION_SECTION], its layouts; none for
    /// [#EVENT_TYPES_SECTION], whose keys are the source's own types).
    static Set<String> keysOf(final String section) {
        return switch (section) {
            case FIELDS_SECTION -> FIELDS.keySet();
            case REQUIRED_IMPORTS_SECTION -> STAGES.keySet();
            case COMPONENT_TEMPLATES_SECTION -> COMPONENT_RULES.keySet();
            case DOCUMENTATION_SECTION -> LAYOUTS.keySet();
            case SOURCES_SECTION -> SOURCES_KEYS;
            default -> Set.of();
        };
    }

    /// @param key A line's key as written, e.g. `` `Person ID` ``.
    /// @return It as the tools compare it: without backticks or asterisks at either end, lower case.
    static String normaliseKey(final String key) {
        return stripChars(NullSafe.string(key).strip(), "`*").toLowerCase(Locale.ROOT);
    }

    /// @param value A `## Fields` line's value, e.g. `` `user.name`, UserId ``.
    /// @return The fields it names, in order, as the tools read them.
    static List<String> fieldNames(final String value) {
        final List<String> names = new ArrayList<>();
        for (final String item : NullSafe.string(value).split(",")) {
            final String name = stripChars(item.strip(), "`*.").strip();
            if (!name.isEmpty()) {
                names.add(name);
            }
        }
        return names;
    }

    // The text without any of the characters at either end.
    static String stripChars(final String text, final String chars) {
        int start = 0;
        int end = text.length();
        while (start < end && chars.indexOf(text.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && chars.indexOf(text.charAt(end - 1)) >= 0) {
            end--;
        }
        return text.substring(start, end);
    }


    // --------------------------------------------------------------------------------


    /// A shared XSLT the XSLTs of a stage must import.
    ///
    /// @param href The XSLT's name, as an `xsl:import` href, e.g. `Stream-Meta-V1`.
    /// @param from The folder of the AGENTS doc that requires it, e.g. `/Feeds`.
    public record RequiredImport(String href, String from) {

    }


    // --------------------------------------------------------------------------------


    /// A component template an AGENTS doc says to include or exclude.
    ///
    /// @param name The component template's name.
    /// @param from The folder of the AGENTS doc whose rule it is.
    public record ComponentRule(String name, String from) {

    }


    // --------------------------------------------------------------------------------


    /// The component templates to include and exclude.
    ///
    /// @param include Those index templates always compose.
    /// @param exclude Those they never compose.
    public record ComponentRules(List<ComponentRule> include, List<ComponentRule> exclude) {

    }


    // --------------------------------------------------------------------------------


    /// The fields an AGENTS doc's `## Fields` line names for one thing.
    ///
    /// @param fields The fields, in order: the first a data source has is used.
    /// @param from   The folder of the AGENTS doc that names them.
    public record FieldRule(List<String> fields, String from) {

        /// Copies the list.
        public FieldRule {
            fields = List.copyOf(fields);
        }
    }


    // --------------------------------------------------------------------------------


    /// An event type's timeline role an AGENTS doc's `## Event types` line gives.
    ///
    /// @param role   The role.
    /// @param from   The folder of the AGENTS doc that gives it.
    /// @param period Its period, for a period role (`period_start on_site`); else null.
    public record TypeRoleRule(TimelineRole role, String from, TimelinePeriod period) {

        /// A role that is no period's.
        ///
        /// @param role The role.
        /// @param from The folder of the AGENTS doc that gives it.
        public TypeRoleRule(final TimelineRole role, final String from) {
            this(role, from, null);
        }
    }


    // --------------------------------------------------------------------------------


    /// The fields an activity timeline keeps with a source's events, as columns of `events.csv`: a `## Fields to
    /// keep` line of an AGENTS doc or a skill.
    ///
    /// @param source An index's name or uuid, or [#ANY_SOURCE] for every source.
    /// @param fields The fields, in order.
    /// @param from   The folder of the AGENTS doc that gives it; null for a skill's.
    public record KeepFieldsRule(String source, List<String> fields, String from) {

        /// Copies the fields.
        public KeepFieldsRule {
            fields = List.copyOf(NullSafe.list(fields));
        }

        /// @param name An index's name.
        /// @param uuid Its uuid.
        /// @return True if the line is for every source or names that index (whatever the case).
        public boolean appliesTo(final String name, final String uuid) {
            return ANY_SOURCE.equals(source) || source.equalsIgnoreCase(NullSafe.string(name))
                   || source.equalsIgnoreCase(NullSafe.string(uuid));
        }
    }

    /// What an activity timeline leaves out: an `## Exclusions` line of an AGENTS doc or a skill.
    ///
    /// @param type   The event type, as the timeline names it (its code or TypeId), compared whatever its case.
    /// @param object The object, exact, or a prefix where it ends `*`.
    /// @param from   The folder of the AGENTS doc that gives it; null for a skill's.
    /// @param doc    The AGENTS doc that gives it, so its last editor can be said; null for a skill's (or unknown).
    public record ExclusionRule(String type, String object, String from, DocRef doc) {

        /// A line with no doc known.
        ///
        /// @param type   The event type.
        /// @param object The object, exact, or a prefix where it ends `*`.
        /// @param from   The folder of the AGENTS doc that gives it; null for a skill's.
        public ExclusionRule(final String type, final String object, final String from) {
            this(type, object, from, null);
        }

        /// @param eventType   An event's type.
        /// @param eventObject Its object, or null.
        /// @return True if the event is one this leaves out.
        public boolean matches(final String eventType, final String eventObject) {
            if (!type.equalsIgnoreCase(NullSafe.string(eventType)) || eventObject == null) {
                return false;
            }
            return object.endsWith("*")
                    ? eventObject.startsWith(object.substring(0, object.length() - 1))
                    : object.equals(eventObject);
        }
    }


    // --------------------------------------------------------------------------------


    /// The sources an AGENTS doc's `## Sources` line names for a tool.
    ///
    /// @param sources The indexes, by name or uuid, in order.
    /// @param from    The folder of the AGENTS doc that names them.
    public record SourcesRule(List<String> sources, String from) {

        /// Copies the list.
        public SourcesRule {
            sources = List.copyOf(sources);
        }
    }


    // --------------------------------------------------------------------------------


    /// How a documentation's Field mapping is laid out.
    ///
    /// @param layout [#BY_EVENT_TYPE] or [#COMPACT].
    /// @param from   The folder of the AGENTS doc that says so.
    public record FieldMappingLayout(String layout, String from) {

    }
}
