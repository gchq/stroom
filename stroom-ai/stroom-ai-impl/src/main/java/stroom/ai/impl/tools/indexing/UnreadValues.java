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

package stroom.ai.impl.tools.indexing;

import stroom.ai.impl.tools.ToolText;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/// The values the Events hold that an index plan leaves out: for each planned field, the events where it is empty
/// while another path that could feed its name holds a value no planned field reads, and the paths no planned field
/// reads at all. Read from the events as the plan's indexing XSLT reads them ([PlannedValues]), so it is a check of
/// the plan, not of the index: a plan that takes one field's name from one path of several (a convention's first
/// populated entry, an action's own element) can leave other events' values in no field, which nothing else shows.
///
/// The paths that could feed a field's name are those of its source's branches':
/// - the other entries of the plan's convention (every bundled convention for a plan named after an example) giving
///   the same name, found by the source path itself, so a field renamed after an example still counts;
/// - the same path below any other action element (`EventDetail/*/...`, `EventDetail/Network/*/...`), where the
///   path below the action names no party (a User, Source, Destination, Before, After, Data, Client, Server or
///   Device step means a different person or side under each action).
///
/// Pairs the event schema gives different meanings are never compared ([#NEVER]): the event's user and an action's
/// user, the reporting device and a network action's devices, source and destination, before and after, client and
/// server, user and run-as user, success and permitted.
public final class UnreadValues {

    // Steps below an action element naming a party: never the same thing under another action.
    private static final Set<String> PARTIES = Set.of("User", "Source", "Destination", "Before", "After", "Data",
            "Client", "Server", "Device");
    // Pairs of paths of different meanings, from the event schema: each compared both ways.
    private static final List<BiPredicate<String, String>> NEVER = List.of(
            (a, b) -> a.startsWith("EventSource/User/") && b.startsWith("EventDetail/") && hasStep(b, "User"),
            (a, b) -> a.startsWith("EventSource/Device/") && b.startsWith("EventDetail/Network/")
                      && hasStep(b, "Device"),
            (a, b) -> apart(a, b, "Source", "Destination"),
            (a, b) -> apart(a, b, "Before", "After"),
            (a, b) -> apart(a, b, "Client", "Server"),
            (a, b) -> apart(a, b, "User", "RunAs"),
            (a, b) -> apart(a, b, "Success", "Permitted"));

    private UnreadValues() {
        // Static only.
    }

    /// Checks the events read against a plan.
    ///
    /// @param plan     The index plan.
    /// @param parts    The events read, as the plan's indexing XSLT reads them, in one or more parts (e.g. one a
    ///                 stream).
    /// @param profiles The field convention profiles, by name, each with its `field_map`: the plan's own convention's
    ///                 is used where it has one, else every one.
    /// @return What the plan leaves out of the events read.
    public static Result check(final FieldPlan plan,
                               final List<PlannedValues> parts,
                               final Map<String, Map<String, Object>> profiles) {
        return check(plan, parts, profiles, Set.of());
    }

    /// As the other, leaving out every path a removed source reads: the user took it out of the plan, so it is
    /// left out on purpose, not lost.
    ///
    /// @param plan     The index plan.
    /// @param parts    The events read, as the plan's indexing XSLT reads them.
    /// @param profiles The field convention profiles, by name.
    /// @param removed  The sources a draft proposed that the plan no longer has.
    /// @return What the plan leaves out of the events read.
    public static Result check(final FieldPlan plan,
                               final List<PlannedValues> parts,
                               final Map<String, Map<String, Object>> profiles,
                               final Set<String> removed) {
        final List<PlannedField> leaves = plan.leafFields().stream()
                .filter(field -> NullSafe.isNonBlankString(field.source()))
                .toList();
        final Map<String, Map<String, Object>> conventions = conventionsOf(plan, profiles);
        final Map<String, Set<String>> candidates = new LinkedHashMap<>();
        for (final PlannedField field : leaves) {
            if (readsEvents(field)) {
                candidates.put(field.name(), candidates(field.source(), conventions));
            }
        }
        final Map<String, Map<String, Integer>> lost = new LinkedHashMap<>();
        final Map<String, Integer> unread = new LinkedHashMap<>();
        int events = 0;
        for (final PlannedValues part : parts) {
            final List<Map<String, List<String>>> held = part.leaves();
            events += held.size();
            final Map<String, List<List<String>>> present = new LinkedHashMap<>();
            for (final String name : candidates.keySet()) {
                final PlannedValues.Written written = part.present(name);
                if (written.known()) {
                    present.put(name, written.perEvent());
                }
            }
            for (int i = 0; i < held.size(); i++) {
                final Map<String, List<String>> event = held.get(i);
                final Set<String> notRead = new LinkedHashSet<>();
                event.forEach((path, values) -> {
                    if (values.stream().anyMatch(NullSafe::isNonBlankString)
                        && leaves.stream().noneMatch(field -> reads(field, path))
                        && removed.stream().noneMatch(source -> FieldPlans.sourceMatches(source, path))) {
                        notRead.add(path);
                    }
                });
                notRead.forEach(path -> unread.merge(FieldPlans.anyAction(path), 1, Integer::sum));
                for (final Map.Entry<String, List<List<String>>> field : present.entrySet()) {
                    final List<List<String>> perEvent = field.getValue();
                    if (i < perEvent.size() && perEvent.get(i).stream().anyMatch(NullSafe::isNonBlankString)) {
                        continue;
                    }
                    final Set<String> own = candidates.get(field.getKey());
                    final String source = sourceOf(leaves, field.getKey());
                    final Set<String> found = new LinkedHashSet<>();
                    for (final String path : notRead) {
                        if (own.stream().anyMatch(candidate -> FieldPlans.sourceMatches(candidate, path))
                            && !neverCompared(source, path)) {
                            found.add(FieldPlans.anyAction(path));
                        }
                    }
                    found.forEach(path -> lost.computeIfAbsent(field.getKey(), k -> new LinkedHashMap<>())
                            .merge(path, 1, Integer::sum));
                }
            }
        }
        final List<Lost> out = new ArrayList<>();
        lost.forEach((field, byPath) -> byPath.forEach((path, count) -> out.add(new Lost(field, path, count))));
        out.sort(Comparator.comparingInt(Lost::events).reversed());
        final Map<String, Integer> sorted = new LinkedHashMap<>();
        unread.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .forEach(entry -> sorted.put(entry.getKey(), entry.getValue()));
        return new Result(events, List.copyOf(out), sorted);
    }

    /// The paths that could feed a field's name, other than its source's own: the convention's other entries of the
    /// name its source path is an entry of, and the same path below any other action element where it names no
    /// party.
    ///
    /// @param source   A plan field's source (a path, a union, or a chain with absence tests).
    /// @param profiles The field convention profiles, by name.
    /// @return The paths, as plan sources (`*` for any action).
    public static Set<String> candidates(final String source, final Map<String, Map<String, Object>> profiles) {
        final Set<String> out = new LinkedHashSet<>();
        final List<String> own = FieldPlans.branches(FieldPlans.withoutAbsenceTests(source));
        for (final String branch : own) {
            for (final Map<String, Object> profile : profiles.values()) {
                final Map<String, String> names = names(profile);
                names.forEach((path, name) -> {
                    if (path.equals(branch) || FieldPlans.sourceMatches(path, branch)) {
                        names.forEach((other, otherName) -> {
                            if (otherName.equals(name) && !own.contains(other)) {
                                out.add(other);
                            }
                        });
                    }
                });
            }
            final List<String> steps = FieldPlans.steps(branch);
            if (steps.size() > 2 && "EventDetail".equals(steps.getFirst())) {
                final int from = "Network".equals(steps.get(1)) && steps.size() > 3
                        ? 3
                        : 2;
                final List<String> rest = steps.subList(from, steps.size());
                if (rest.stream().map(UnreadValues::plainStep).noneMatch(PARTIES::contains)) {
                    for (final String other : List.of("EventDetail/*/" + String.join("/", rest),
                            "EventDetail/Network/*/" + String.join("/", rest))) {
                        if (!own.contains(other)) {
                            out.add(other);
                        }
                    }
                }
            }
        }
        return out;
    }

    /// @param a An event path (or a plan source's branch).
    /// @param b Another.
    /// @return True if the event schema gives them different meanings, so one is never taken for the other.
    public static boolean neverCompared(final String a, final String b) {
        for (final String branch : FieldPlans.branches(FieldPlans.withoutAbsenceTests(NullSafe.string(a)))) {
            for (final BiPredicate<String, String> pair : NEVER) {
                if (pair.test(branch, b) || pair.test(b, branch)) {
                    return true;
                }
            }
        }
        return false;
    }

    // The plan's own convention where it names one bundled, else every one (a plan named after an example has none:
    // the profile that seeded it is among them).
    private static Map<String, Map<String, Object>> conventionsOf(final FieldPlan plan,
                                                                  final Map<String, Map<String, Object>> profiles) {
        final String convention = plan.convention();
        return convention != null && profiles.containsKey(convention)
                ? Map.of(convention, profiles.get(convention))
                : profiles;
    }

    // A field whose values are the Events' own, read by a path: not Stroom's (@StreamId), a shared template's or a
    // constant.
    private static boolean readsEvents(final PlannedField field) {
        return !field.isConstant() && !field.source().startsWith("@") && !field.source().startsWith("shared:");
    }

    private static boolean reads(final PlannedField field, final String path) {
        return readsEvents(field) && FieldPlans.sourceMatches(field.source(), path);
    }

    private static String sourceOf(final List<PlannedField> leaves, final String name) {
        return leaves.stream()
                .filter(field -> field.name().equals(name))
                .map(PlannedField::source)
                .findFirst()
                .orElse("");
    }

    // Each path of a profile's field_map with the name it gives.
    private static Map<String, String> names(final Map<String, Object> profile) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (profile.get("field_map") instanceof final Map<?, ?> map) {
            map.forEach((path, spec) -> {
                if (spec instanceof final Map<?, ?> given && given.get("name") != null) {
                    out.put(String.valueOf(path), String.valueOf(given.get("name")));
                }
            });
        }
        return out;
    }

    private static boolean hasStep(final String path, final String step) {
        return FieldPlans.steps(path).stream().map(UnreadValues::plainStep).anyMatch(step::equals);
    }

    // One path has the first step and not the second, the other the second and not the first.
    private static boolean apart(final String a, final String b, final String one, final String other) {
        return hasStep(a, one) && !hasStep(a, other) && hasStep(b, other) && !hasStep(b, one);
    }

    // A step without its predicate: Data[@Name='a'] as Data.
    private static String plainStep(final String step) {
        final int at = step.indexOf('[');
        return at < 0
                ? step
                : step.substring(0, at);
    }


    // --------------------------------------------------------------------------------


    /// A planned field empty in events whose value at another path that could feed it no field holds.
    ///
    /// @param field  The planned field.
    /// @param path   The path holding the value (each Network action's as `EventDetail/Network/*/...`).
    /// @param events The events read where the field is empty and the path holds a value.
    public record Lost(String field, String path, int events) {

        /// @param read The events read.
        /// @return E.g. `event.reason is empty in 412 of 1,000 events read that have a value at
        /// EventDetail/Authenticate/Outcome/Reason. No field holds it.`
        public String said(final int read) {
            return field + " is empty in " + ToolText.thousands(events) + " of " + ToolText.thousands(read)
                   + " events read that have a value at " + path + ". No field holds it.";
        }
    }

    /// What a plan leaves out of the events read.
    ///
    /// @param events The events read (those the plan indexes).
    /// @param lost   Each field empty where another path that could feed it holds a value no field holds, most
    ///               events first.
    /// @param unread Each path holding a value in some event read that no field reads, with the events it is filled
    ///               in, most first (each Network action's as `EventDetail/Network/*/...`).
    public record Result(int events, List<Lost> lost, Map<String, Integer> unread) {

        /// @return Each path holding values left out, said once for the user with every field empty where it holds
        /// one, e.g. `OutcomeSuccess is empty in 3 and DeleteOutcomeSuccess in 2 of 1,000 events read that have a value
        /// at EventDetail/Network/*/Outcome/Success. No field holds it.`
        public List<String> lostSaid() {
            final Map<String, List<Lost>> byPath = new LinkedHashMap<>();
            lost.forEach(each -> byPath.computeIfAbsent(each.path(), path -> new ArrayList<>()).add(each));
            final List<String> out = new ArrayList<>();
            byPath.forEach((path, fields) -> out.add(fields.size() == 1
                    ? fields.getFirst().said(events)
                    : severalSaid(path, fields)));
            return out;
        }

        // Several fields a path could feed, in one sentence.
        private String severalSaid(final String path, final List<Lost> fields) {
            final List<String> each = new ArrayList<>();
            for (int i = 0; i < fields.size(); i++) {
                final Lost one = fields.get(i);
                each.add(i == 0
                        ? one.field() + " is empty in " + ToolText.thousands(one.events())
                        : one.field() + " in " + ToolText.thousands(one.events()));
            }
            final String listed = String.join(", ", each.subList(0, each.size() - 1)) + " and " + each.getLast();
            return listed + " of " + ToolText.thousands(events) + " events read that have a value at " + path
                   + ". No field holds it.";
        }

        /// @return Each path no field reads, with the events it is filled in, e.g.
        /// `EventDetail/Network/*/Outcome/Description: 250 of 1,000 events read`.
        public List<String> unreadSaid() {
            final List<String> out = new ArrayList<>();
            unread.forEach((path, count) -> out.add(path + ": " + ToolText.thousands(count) + " of "
                                                    + ToolText.thousands(events) + " events read"));
            return out;
        }

        /// @param most The most paths to list.
        /// @return As [#unreadSaid()], the `most` filled in most events only, then `(N more)` for the rest.
        public List<String> unreadSaid(final int most) {
            final List<String> all = unreadSaid();
            if (all.size() <= most) {
                return all;
            }
            final List<String> out = new ArrayList<>(all.subList(0, most));
            out.add("(" + ToolText.thousands(all.size() - most) + " more)");
            return out;
        }
    }
}
