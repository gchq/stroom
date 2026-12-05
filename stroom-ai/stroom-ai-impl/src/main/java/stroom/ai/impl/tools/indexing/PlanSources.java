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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/// What an index plan's sources say about the Events, from the event-logging structure alone (never a source's
/// own names): a Data entry read under several action elements, read under any; and the users a Send is to (its
/// Destination's), which are its recipients, never the user who acted.
public final class PlanSources {

    // ECS's user field sets that are not the user who acted: the target user, the changes made to a user, and the
    // effective user.
    private static final List<String> NOT_THE_ACTOR = List.of("user.target.", "user.changes.", "user.effective.");
    /// A value longer than this in the Events read is free text, not a term: as ecs@mappings' keywords'
    /// ignore_above, past which a keyword isn't indexed.
    public static final int FREE_TEXT_FROM = 1024;
    /// The fewest different whole numbers a field's values must be, all of them whole numbers, to be a measure
    /// (a size, a count) typed long rather than a code kept as a keyword.
    public static final int MEASURE_VALUES = 5;
    // event-logging's free-text elements: an Email's and a Chat's Content, the message itself.
    private static final String CONTENT = "Content";
    private static final Pattern WHOLE_NUMBER = Pattern.compile("-?\\d{1,18}");

    private PlanSources() {
        // Static only.
    }

    /// A Data entry read under several action elements (`EventDetail/Authorise/Data[@Name='Org']/@Value |
    /// EventDetail/Send/Data[@Name='Org']/@Value`), as read under any (`EventDetail/*/Data[@Name='Org']/@Value`): an
    /// event has one action element, and an action type the sample didn't hold would otherwise leave the field empty
    /// (seen in chat 211: organization.id a union of five actions' Data). Only Data: an action's own elements mean
    /// different things under different actions (a User of Authorise is the target, of View a participant).
    ///
    /// @param source A plan field's source, or null.
    /// @return It read under any action, where every branch reads the same Data below a different action element of
    /// the Event's EventDetail; else as it is.
    public static String anyActionData(final String source) {
        if (NullSafe.isBlankString(source) || source.contains("[not(")) {
            return source;
        }
        final List<String> branches = FieldPlans.branches(source);
        if (branches.size() < 2) {
            return source;
        }
        final Set<String> rests = new LinkedHashSet<>();
        final Set<String> actions = new LinkedHashSet<>();
        for (final String branch : branches) {
            final List<String> steps = FieldPlans.steps(branch);
            if (steps.size() < 3 || !"EventDetail".equals(steps.get(0)) || steps.get(1).contains("[")
                || !steps.get(2).startsWith("Data")) {
                return source;
            }
            actions.add(steps.get(1));
            rests.add(String.join("/", steps.subList(2, steps.size())));
        }
        return rests.size() == 1 && actions.size() == branches.size() && !actions.contains("*")
                ? "EventDetail/*/" + rests.iterator().next()
                : source;
    }

    /// @param fields A plan's fields.
    /// @return Them, each source of Data read under several action elements read under any ([#anyActionData]), and
    /// what changed said; the fields as they are where none did.
    public static Collapsed anyActionData(final List<PlannedField> fields) {
        final List<PlannedField> out = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        for (final PlannedField field : NullSafe.list(fields)) {
            final String collapsed = anyActionData(field.source());
            if (collapsed != null && !collapsed.equals(field.source())) {
                out.add(field.copy().source(collapsed).build());
                notes.add("'" + field.name() + "' reads " + collapsed + ": the same Data under each action element "
                          + "(it read " + FieldPlans.branches(field.source()).size() + " actions' own), so an action "
                          + "the sample doesn't hold fills it too");
            } else {
                out.add(field);
            }
        }
        return new Collapsed(out, notes);
    }

    /// A field's type from what the Events hold, for the fields a plan names of its own accord (an action's own
    /// elements, nested Data): free text (an Email's or a Chat's Content, or any value longer than
    /// [#FREE_TEXT_FROM] read) as `text`, searchable by word and indexed whatever its length (seen in chat 211: mail
    /// and chat bodies planned keyword, unsearchable by word and unindexed past 8,191 characters); whole numbers only,
    /// at least [#MEASURE_VALUES] different ones read, as `long` (seen: attachment sizes as keywords). An object's
    /// items each by their own values.
    ///
    /// @param fields       The plan's fields.
    /// @param valuesByPath The values read of each Events path (a Data entry's as `<path>[@Name='<name>']/@Value`).
    /// @param retype       Whether a field (by name) is one the plan names of its own accord.
    /// @return The fields, retyped where their values say so.
    public static List<PlannedField> typedByValues(final List<PlannedField> fields,
                                                   final Map<String, List<String>> valuesByPath,
                                                   final Predicate<String> retype) {
        final List<PlannedField> out = new ArrayList<>();
        for (final PlannedField field : NullSafe.list(fields)) {
            if (!retype.test(field.name())) {
                out.add(field);
            } else if (field.isObjects()) {
                out.add(field.copy().items(field.items().stream()
                        .map(item -> typed(item, field.source() + "/" + item.source(), valuesByPath))
                        .toList()).build());
            } else {
                out.add(typed(field, field.source(), valuesByPath));
            }
        }
        return out;
    }

    // A keyword retyped by its values.
    private static PlannedField typed(final PlannedField field,
                                      final String source,
                                      final Map<String, List<String>> valuesByPath) {
        if (!"keyword".equals(field.type()) || NullSafe.isBlankString(source) || FieldPlans.wild(source)) {
            return field;
        }
        final List<String> steps = FieldPlans.steps(source);
        final List<String> values = NullSafe.list(NullSafe.map(valuesByPath).get(source));
        if (CONTENT.equals(steps.getLast()) || values.stream().anyMatch(value -> value.length() > FREE_TEXT_FROM)) {
            return field.copy().type("text").build();
        }
        if (!values.isEmpty() && values.stream().allMatch(value -> WHOLE_NUMBER.matcher(value).matches())
            && new HashSet<>(values).size() >= MEASURE_VALUES) {
            return field.copy().type("long").build();
        }
        return field;
    }

    /// The fields of the user who acted (ECS's `user.*`: user.name, user.domain, user.id...) that read the users a
    /// Send is to, its recipients (decided by the user, 2026-12-05; seen in chat 211: user.name and user.domain fed
    /// from the Send's Destination users, so a search for what a user did found the mail sent to them). A Send's
    /// Source users, the same as the Event's, are only redundant.
    ///
    /// @param plan A plan.
    /// @return Each such field's name, with the source it reads them from; none for a plan not following ECS.
    public static List<String> recipientsAsActor(final FieldPlan plan) {
        if (plan == null || !"ecs".equals(plan.convention())) {
            return List.of();
        }
        final List<String> found = new ArrayList<>();
        for (final PlannedField field : plan.leafFields()) {
            if (!isActorField(field.name()) || NullSafe.isBlankString(field.source())) {
                continue;
            }
            recipientBranch(fullSource(plan, field)).ifPresent(branch -> found.add(field.name() + " (from "
                                                                                    + branch + ")"));
        }
        return found;
    }

    /// Why a plan that feeds the user who acted from a Send's recipients is refused, and where they go instead.
    ///
    /// @param found        What [#recipientsAsActor] found.
    /// @param emailPayload Whether the Sends carry an Email (their Payload's Email element).
    /// @return The refusal's text.
    public static String recipientsRefusal(final List<String> found, final boolean emailPayload) {
        return "ECS user.* is the user who acted, here the sender, never a recipient: " + ToolText.list(found)
               + " read the users a Send is to (its Destination). Plan the recipients as user.target.* "
               + "(user.target.name from Destination/User/Id, user.target.domain from its Domain, ...)"
               + (emailPayload
                       ? ", and, as the Sends carry an Email, their addresses as email.to.address"
                       : "")
               + "; leave them out of user.*. A Send's Source users are the Event's own user: nothing to add.";
    }

    // ECS's user fields of the user who acted: user.<x>, but not the target, changes or effective user.
    private static boolean isActorField(final String name) {
        return name.startsWith("user.") && NOT_THE_ACTOR.stream().noneMatch(name::startsWith);
    }

    // An object's item reads relative to its object: its full source is the object's followed by the item's.
    private static String fullSource(final FieldPlan plan, final PlannedField leaf) {
        for (final PlannedField field : plan.fields()) {
            if (field.isObjects() && leaf.name().startsWith(field.name() + ".")
                && field.items().stream().anyMatch(item -> leaf.source().equals(item.source()))) {
                return field.source() + "/" + leaf.source();
            }
        }
        return leaf.source();
    }

    // The branch of a source reading a User below a Send's Destination (or any action's, `*`, which takes in Send).
    private static Optional<String> recipientBranch(final String source) {
        for (final String branch : FieldPlans.branches(FieldPlans.withoutAbsenceTests(source))) {
            final List<String> steps = FieldPlans.steps(ToolText.strip(branch, "/"));
            final int destination = steps.indexOf("Destination");
            if (steps.size() > 3 && "EventDetail".equals(steps.get(0))
                && ("Send".equals(steps.get(1)) || "*".equals(steps.get(1))) && destination == 2
                && steps.subList(destination, steps.size()).stream().anyMatch(step -> step.startsWith("User"))) {
                return Optional.of(branch);
            }
            if (branch.contains("Send//") && branch.contains("User")) {
                return Optional.of(branch);
            }
        }
        return Optional.empty();
    }

    /// Fields, with what changed in them said.
    ///
    /// @param fields The fields.
    /// @param notes  What changed, one note a field.
    public record Collapsed(List<PlannedField> fields, List<String> notes) {

    }
}
