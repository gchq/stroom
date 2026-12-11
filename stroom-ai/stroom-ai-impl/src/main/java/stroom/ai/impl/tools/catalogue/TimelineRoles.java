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

import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// The timeline roles of a catalogue's event types (decided with the user 2026-11-25): where an event type's
/// EventDetail element and Action settle it, by the event-logging schema's table, its role is filled in (and filled
/// in again whenever its element or Action changes); the user is asked only for the rest (an `Unknown` or missing
/// element, an element this Stroom's schema fork adds, an `Authenticate` or `Process` Action the table doesn't
/// name), and for any that marks a window gaining focus, which no element of the schema says. Only the schema's own
/// names are known here; nothing of any source.
///
/// | Element and Action | Role |
/// | --- | --- |
/// | Authenticate Logon, ScreenUnlock | `active` |
/// | Authenticate Logoff, ScreenLock | `idle` |
/// | Authenticate Connect, Reconnect | `period_start` of a `remote_session` (decided 2026-11-26) |
/// | Authenticate Disconnect | `period_end` of a `remote_session` |
/// | Process Execute, Startup | `open` |
/// | Process Terminate, Shutdown | `close` |
/// | any other element of the schema but Unknown (View, Create, Send, Network...) | `action` of that kind |
public final class TimelineRoles {

    /// A role filled in from the schema's table: filled in again when the event type's element or Action changes.
    public static final String FROM_SCHEMA = "schema";
    /// A role given: the user's, accepted in the set's form; kept as given.
    public static final String FROM_GIVEN = "given";
    /// A role the agent proposed, for a type the schema doesn't settle, not yet accepted by the user (decided by the
    /// user 2026-12-07): kept as proposed, shown to the user in the set's table, and not read by a timeline.
    public static final String FROM_PROPOSED = "proposed";
    /// The EventDetail elements of the event-logging schema.
    public static final Set<String> ELEMENTS = Set.of("Authenticate", "Authorise", "Process", "Create", "View",
            "Update", "Delete", "Copy", "Move", "Send", "Receive", "Print", "Export", "Import", "Search", "Network",
            "Install", "Uninstall", "Approval", "Alert", "Unknown");
    /// The schema's Authenticate Actions after which the user is active.
    public static final Set<String> ACTIVE_FROM = Set.of("Logon", "ScreenUnlock");
    /// The schema's Authenticate Actions after which the user is idle.
    public static final Set<String> IDLE_FROM = Set.of("Logoff", "ScreenLock");
    /// The schema's Authenticate Actions that start a remote session.
    public static final Set<String> REMOTE_STARTS = Set.of("Connect", "Reconnect");
    /// The schema's Authenticate Actions that end a remote session.
    public static final Set<String> REMOTE_ENDS = Set.of("Disconnect");
    /// The schema's Process Actions that start a process.
    public static final Set<String> STARTS = Set.of("Execute", "Startup");
    /// The schema's Process Actions that end a process.
    public static final Set<String> ENDS = Set.of("Terminate", "Shutdown");

    // The words a role is shown to the user in ([#plain]), or a change of one said, beside the roles' names.
    private static final List<String> ROLE_WORDS = List.of("timeline", "shown", "hidden", "hide", "focus", "active",
            "idle", "open", "opens", "opening", "close", "closes", "closing", "start", "starts", "starting", "end",
            "ends", "ending", "period", "session", "ignore", "ignored");

    /// The roles the user is asked for, as the form lists them: a period's with its kind.
    public static final List<String> ASKED_ROLES = TimelineRole.NAMES.stream()
            .map(name -> name.startsWith("period_")
                    ? name + " <kind>"
                    : name)
            .toList();

    /// What the agent is told of event types that aren't a user's activity (decided by the user 2026-12-08: alerts
    /// and operational noise the schema settles as actions were left on the timeline): they take `ignore`, which a
    /// proposal may give over the schema's role.
    public static final String NOT_A_USERS_ACTIVITY = "An event type that isn't a user's activity (operational "
                                                      + "noise, alerts, system health) takes ignore, even where the "
                                                      + "schema settles its role.";

    /// The most event types a row of a set's roles table names ([#table]); the rest are counted.
    static final int MOST_A_ROLE = 3;
    /// What a set's roles table says of the event types with no role proposed.
    public static final String NONE_PROPOSED = "none proposed";

    private static final String AUTHENTICATE = "Authenticate";
    private static final String PROCESS = "Process";
    private static final String UNKNOWN = "Unknown";

    private TimelineRoles() {
        // Static only.
    }

    /// @param eventDetail An event type's action element, e.g. `Authenticate` or `Network/Permit`, or null.
    /// @param action      Its Action, or null.
    /// @return Its role where the schema's table settles it; empty where it doesn't (no element, `Unknown`, an
    /// element the schema doesn't have, or an `Authenticate` or `Process` Action the table doesn't name).
    public static Optional<TimelineRole> bySchema(final String eventDetail, final String action) {
        final String element = element(eventDetail);
        if (element == null || UNKNOWN.equals(element) || !ELEMENTS.contains(element)) {
            return Optional.empty();
        }
        final String given = action == null || action.isBlank()
                ? null
                : action.strip();
        if (AUTHENTICATE.equals(element)) {
            if (given != null && matches(ACTIVE_FROM, given)) {
                return Optional.of(TimelineRole.ACTIVE);
            }
            if (given != null && matches(IDLE_FROM, given)) {
                return Optional.of(TimelineRole.IDLE);
            }
            if (given != null && matches(REMOTE_STARTS, given)) {
                return Optional.of(TimelineRole.PERIOD_START);
            }
            if (given != null && matches(REMOTE_ENDS, given)) {
                return Optional.of(TimelineRole.PERIOD_END);
            }
            return Optional.empty();
        }
        if (PROCESS.equals(element)) {
            if (given != null && matches(STARTS, given)) {
                return Optional.of(TimelineRole.OPEN);
            }
            if (given != null && matches(ENDS, given)) {
                return Optional.of(TimelineRole.CLOSE);
            }
            return Optional.empty();
        }
        return Optional.of(TimelineRole.ACTION);
    }

    /// @param eventDetail An event type's action element, or null.
    /// @param action      Its Action, or null.
    /// @return The period its schema role starts or ends (a `remote_session` for an Authenticate Connect,
    /// Reconnect or Disconnect, by its kind's default key); null where its schema role is no period's.
    public static TimelinePeriod periodBySchema(final String eventDetail, final String action) {
        return bySchema(eventDetail, action)
                .filter(TimelineRole::isPeriod)
                .map(role -> new TimelinePeriod(TimelinePeriod.REMOTE_SESSION, null))
                .orElse(null);
    }

    /// @param eventDetail An event type's action element, or null.
    /// @param action      Its Action, or null.
    /// @return The kind of action it is on a timeline: the element, with its Action where it has one, lower case,
    /// e.g. `view` or `authenticate changepassword`; `event` with no element.
    public static String kind(final String eventDetail, final String action) {
        final String element = element(eventDetail);
        final String base = element == null
                ? "event"
                : element.toLowerCase(Locale.ROOT);
        return action == null || action.isBlank()
                ? base
                : base + " " + action.strip().toLowerCase(Locale.ROOT);
    }

    /// @param type An event type.
    /// @return It with its role settled: a role given or proposed kept; else the schema's, where it settles one; else
    /// none.
    public static EventType settled(final EventType type) {
        if (type == null) {
            return null;
        }
        if (type.timelineRole() != null && (FROM_GIVEN.equals(type.timelineRoleFrom())
                                            || FROM_PROPOSED.equals(type.timelineRoleFrom()))) {
            return type;
        }
        final Optional<TimelineRole> schema = bySchema(type.eventDetail(), type.action());
        return schema.map(role -> type.withTimelineRole(role.label(), FROM_SCHEMA,
                        periodBySchema(type.eventDetail(), type.action())))
                .orElseGet(() -> type.withTimelineRole(null, null, null));
    }

    /// @param catalogue A catalogue, or null.
    /// @return It with every event type's role settled ([#settled]); null for null.
    public static Catalogue filled(final Catalogue catalogue) {
        if (catalogue == null) {
            return null;
        }
        return catalogue.withEventTypes(catalogue.eventTypes().stream().map(TimelineRoles::settled).toList());
    }

    /// @param types Event types.
    /// @return Those whose role the schema doesn't settle and the user hasn't given, and those whose role is proposed
    /// over the schema's (an `ignore`, or one the user asked for), in order, settled ([#settled]): the user is asked
    /// for theirs, with the agent's proposal where it has one. Dropped event types write no events,
    /// so need none.
    public static List<EventType> unsettled(final List<EventType> types) {
        final List<EventType> out = new ArrayList<>();
        for (final EventType type : types) {
            final EventType settled = settled(type);
            if (!settled.drop() && (settled.timelineRole() == null
                                    || FROM_PROPOSED.equals(settled.timelineRoleFrom()))) {
                out.add(settled);
            }
        }
        return out;
    }

    /// @param types Event types.
    /// @return Those of [#unsettled] with no role proposed yet: the agent proposes one for each before the set is put
    /// to the user.
    public static List<EventType> unproposed(final List<EventType> types) {
        return unsettled(types).stream().filter(type -> type.timelineRole() == null).toList();
    }

    /// The user's answer to the proposed roles of some event types (decided by the user 2026-12-07).
    ///
    /// @param catalogue A catalogue.
    /// @param typeIds   The event types the user answered for.
    /// @param accept    True if they accepted the proposed roles, which become theirs ([#FROM_GIVEN]); false if they
    ///                  left them for the timeline to decide, which clears them.
    /// @return It with those event types' proposed roles accepted or cleared; other roles unchanged.
    public static Catalogue answered(final Catalogue catalogue, final Set<String> typeIds, final boolean accept) {
        return catalogue.withEventTypes(catalogue.eventTypes().stream()
                .map(type -> typeIds.contains(type.typeId()) && FROM_PROPOSED.equals(type.timelineRoleFrom())
                        ? accept
                                ? type.withTimelineRole(type.timelineRole(), FROM_GIVEN)
                                : type.withTimelineRole(null, null, null)
                        : type)
                .toList());
    }

    /// Each event type's role as a timeline reads it from the catalogue: given, else the schema's.
    ///
    /// @param catalogue A catalogue, or null.
    /// @return The role of each event type that has one, by TypeId, in the catalogue's order; those with none (to
    /// be classified by the timeline itself) left out, as are dropped ones and those whose role is only proposed.
    public static Map<String, Role> byTypeId(final Catalogue catalogue) {
        final Map<String, Role> out = new LinkedHashMap<>();
        if (catalogue == null) {
            return out;
        }
        for (final EventType type : catalogue.eventTypes()) {
            final EventType settled = settled(type);
            if (settled.drop() || settled.typeId() == null || FROM_PROPOSED.equals(settled.timelineRoleFrom())) {
                continue;
            }
            TimelineRole.of(settled.timelineRole())
                    // A period role with no kind (a catalogue written by hand) is none.
                    .filter(role -> !role.isPeriod() || settled.timelinePeriod() != null)
                    .ifPresent(role -> out.put(settled.typeId(), new Role(settled.typeId(), role,
                            kind(settled.eventDetail(), settled.action()), settled.timelineRoleFrom(),
                            settled.timelinePeriod())));
        }
        return out;
    }

    /// What a set put to the user shows of its roles (decided by the user 2026-12-07): a small table of the event
    /// types whose role the schema doesn't settle and the user hasn't given, with the role proposed in plain words
    /// ([#plain]), or `none proposed`; nothing where every role is settled. No role names: those are for the agent
    /// ([#agentHint]). A row a role (decided by the user 2026-12-08: a set of hundreds made a row each), naming at
    /// most [#MOST_A_ROLE] of its event types alphabetically, then how many more (each is in its row of the source
    /// notes); the rows alphabetically by role, `none proposed` last.
    ///
    /// @param set A set of event types.
    /// @return The table, Markdown; empty where no event type of the set needs a role (dropped ones need none).
    public static String table(final List<EventType> set) {
        final List<EventType> asked = unsettled(set);
        if (asked.isEmpty()) {
            return "";
        }
        final Map<String, List<String>> byRole = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final List<String> noneProposed = new ArrayList<>();
        for (final EventType type : asked) {
            if (type.timelineRole() == null) {
                noneProposed.add(type.typeId());
            } else {
                byRole.computeIfAbsent(plain(type), ignored -> new ArrayList<>()).add(type.typeId());
            }
        }
        final StringBuilder out = new StringBuilder("| Event type | Proposed timeline role |\n| --- | --- |");
        byRole.forEach((role, typeIds) -> out.append("\n| ").append(named(typeIds)).append(" | ").append(role)
                .append(" |"));
        if (!noneProposed.isEmpty()) {
            out.append("\n| ").append(named(noneProposed)).append(" | ").append(NONE_PROPOSED).append(" |");
        }
        return out.toString();
    }

    // At most MOST_A_ROLE of the event types, alphabetically, then how many more.
    private static String named(final List<String> typeIds) {
        final List<String> sorted = typeIds.stream()
                .sorted(String.CASE_INSENSITIVE_ORDER.thenComparing(Comparator.naturalOrder()))
                .toList();
        final String listed = String.join(", ", sorted.subList(0, Math.min(MOST_A_ROLE, sorted.size())));
        return sorted.size() > MOST_A_ROLE
                ? listed + " and " + (sorted.size() - MOST_A_ROLE) + " more"
                : listed;
    }

    /// An event type's role in plain words, as the user is shown it: every role and well-known period kind is
    /// worded here, and only here.
    ///
    /// @param type An event type with a role.
    /// @return Its role in plain words, e.g. `something the user does (view)`, `start of a call`; empty for none.
    public static String plain(final EventType type) {
        final Optional<TimelineRole> role = TimelineRole.of(type.timelineRole());
        if (role.isEmpty()) {
            return "";
        }
        return switch (role.get()) {
            case ACTION -> {
                final String element = element(type.eventDetail());
                // Its kind where its element says one (an Unknown element's would say nothing).
                yield element == null || UNKNOWN.equals(element)
                        ? "something the user does"
                        : "something the user does (" + kind(type.eventDetail(), type.action()) + ")";
            }
            case FOCUS -> "window gaining focus";
            case ACTIVE -> "user active from here";
            case IDLE -> "user idle from here";
            case OPEN -> "something opening, such as a program starting";
            case CLOSE -> "something closing, such as a program ending";
            case IGNORE -> "not shown on the timeline";
            case PERIOD_START -> periodPlain(true, type.timelinePeriod());
            case PERIOD_END -> periodPlain(false, type.timelinePeriod());
        };
    }

    /// What the agent is told, beside the event types whose role the schema doesn't settle and none is proposed
    /// for (decided by the user 2026-12-07: role names and period kinds for the agent only), with what takes
    /// `ignore` ([#NOT_A_USERS_ACTIVITY]).
    ///
    /// @return Propose a role for each before the set is put to the user (the user answers them once they accept
    /// the set, decided by the user 2026-12-08), the roles ([#roleNames]), and what takes `ignore`.
    public static String agentHint() {
        return "Before confirm=true, propose a " + EventType.TIMELINE_ROLE + " for each (op: change), for the user "
               + "to accept, change or leave once they accept the set: " + roleNames() + " " + NOT_A_USERS_ACTIVITY;
    }

    /// @return The roles a proposal gives, by name, with the well-known period kinds, e.g. for the agent turning the
    /// user's words into roles.
    public static String roleNames() {
        final String plainRoles = TimelineRole.NAMES.stream()
                .filter(name -> !name.startsWith("period_"))
                .collect(Collectors.joining(", "));
        return plainRoles + ", or " + TimelineRole.PERIOD_START.label() + "/" + TimelineRole.PERIOD_END.label()
               + " with a kind (" + String.join(", ", TimelinePeriod.KINDS) + ", or another), e.g. '"
               + TimelineRole.PERIOD_START.label() + " " + TimelinePeriod.CALL + "'.";
    }

    /// Whether the user's own words, typed in the roles form, say a change of the roles: they name an event type of
    /// the set (its TypeId or title), a role, a period kind, or the words a role is shown in. Words saying none of
    /// those, e.g. `Unknown` (eval case 66 on Haiku, 2026-12-12: the roles form looped on it), are asked again
    /// once (decided by the user 2026-12-12).
    ///
    /// @param said The user's words.
    /// @param set  The event types whose roles were asked.
    /// @return True if the words name anything a role change is made of.
    public static boolean saysARoleChange(final String said, final List<EventType> set) {
        if (said == null || said.isBlank()) {
            return false;
        }
        final String text = said.toLowerCase(Locale.ROOT);
        final List<String> named = new ArrayList<>(ROLE_WORDS);
        named.addAll(TimelineRole.NAMES);
        TimelinePeriod.KINDS.forEach(kind -> {
            named.add(kind);
            named.add(kind.replace('_', ' '));
        });
        NullSafe.list(set).forEach(type -> {
            named.add(type.typeId());
            named.add(type.title());
        });
        return named.stream()
                .filter(name -> name != null && !name.isBlank())
                .map(name -> name.strip().toLowerCase(Locale.ROOT))
                .anyMatch(name -> Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(name)
                                                  + "(?![\\p{L}\\p{N}])").matcher(text).find());
    }

    // The start or end of a period in plain words, e.g. `start of a call`, `device plugged in`; a kind not well known
    // by its own words, e.g. `start of badge zone`.
    private static String periodPlain(final boolean start, final TimelinePeriod period) {
        final String kind = period == null
                ? null
                : period.kind();
        if (TimelinePeriod.DEVICE_ATTACHED.equals(kind)) {
            return start
                    ? "device plugged in"
                    : "device removed";
        }
        if (TimelinePeriod.ON_SITE.equals(kind)) {
            return start
                    ? "arriving on site"
                    : "leaving the site";
        }
        final String what;
        if (kind == null) {
            what = "a period";
        } else if (TimelinePeriod.REMOTE_SESSION.equals(kind)) {
            what = "a remote sign-in session";
        } else if (TimelinePeriod.ELEVATED.equals(kind)) {
            what = "raised privileges";
        } else if (TimelinePeriod.CALL.equals(kind)) {
            what = "a call";
        } else {
            what = period.words();
        }
        return (start
                ? "start of "
                : "end of ") + what;
    }

    // The element of an action element's path, as the schema spells it; null for none.
    private static String element(final String eventDetail) {
        if (eventDetail == null || eventDetail.isBlank()) {
            return null;
        }
        final String first = eventDetail.strip().split("/", 2)[0].strip();
        return ELEMENTS.stream().filter(known -> known.equalsIgnoreCase(first)).findFirst().orElse(first);
    }

    private static boolean matches(final Set<String> names, final String given) {
        return names.stream().anyMatch(given::equalsIgnoreCase);
    }


    // --------------------------------------------------------------------------------


    /// An event type's role as a timeline reads it.
    ///
    /// @param typeId The event type's TypeId.
    /// @param role   Its role.
    /// @param kind   The kind of action it is ([#kind]).
    /// @param from   [#FROM_SCHEMA] or [#FROM_GIVEN].
    /// @param period Its period, for a period role; else null.
    public record Role(String typeId, TimelineRole role, String kind, String from, TimelinePeriod period) {

        /// A role that is no period's.
        ///
        /// @param typeId The event type's TypeId.
        /// @param role   Its role.
        /// @param kind   The kind of action it is.
        /// @param from   Where it came from.
        public Role(final String typeId, final TimelineRole role, final String kind, final String from) {
            this(typeId, role, kind, from, null);
        }
    }
}
