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

import stroom.ai.impl.tools.JsonValues;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// A source type group's index plan against the other groups' indexes of its aggregated feed, as the feed's registry
/// records them ([FeedIndexes#INDEXES]): searching across a feed's groups works best where they name and type a field
/// alike (decided by the user 2026-12-03: notes worth a look, never refusals). Said of each field of the plan:
///
/// - an Events path another group's index names otherwise (offered under that name first, where the plan is drafted
///   and the name is free and of the same type);
/// - a field name another group's index has with another type, or reads from another Events path.
///
/// The plan's own index (or one shared with the group) is left to [FeedIndexes#clashes], which the user answers.
/// Whether two groups' indexes are searched together (one Elasticsearch index pattern over both, where a type clash
/// would break the search) isn't recorded in the registry, so a type clash here is a note too.
public final class IndexConsistency {

    private static final Set<String> ALWAYS_THE_SAME = Set.of("StreamId", "EventId", "@timestamp");

    private IndexConsistency() {
        // Static only.
    }

    /// @param plan       A plan for a group's index.
    /// @param registry   The feed's registry's machine block.
    /// @param group      The group whose index the plan is.
    /// @param offerNames True where the plan is drafted: a field whose Events path another group's index names
    ///                   otherwise takes that name (free in the plan, of the same type); false where it is amended,
    ///                   the user's names kept.
    /// @return The plan (fields renamed where offered) and the notes.
    public static Compared compare(final FieldPlan plan,
                                   final Map<String, Object> registry,
                                   final String group,
                                   final boolean offerNames) {
        final List<Other> others = others(plan, registry, group);
        if (others.isEmpty()) {
            return new Compared(plan, List.of());
        }
        final Set<String> taken = new LinkedHashSet<>();
        plan.fields().forEach(field -> taken.add(field.name()));
        final List<String> notes = new ArrayList<>();
        final List<PlannedField> fields = new ArrayList<>();
        for (final PlannedField ours : plan.fields()) {
            PlannedField kept = ours;
            if (!ALWAYS_THE_SAME.contains(ours.name()) && !ours.name().equals(plan.timeField())) {
                kept = byPath(ours, others, taken, offerNames, notes);
                byName(kept, others, notes);
            }
            fields.add(kept);
        }
        final FieldPlan out = fields.equals(plan.fields())
                ? plan
                : plan.withFields(fields);
        return new Compared(out, notes);
    }

    // The field's Events path named otherwise in another group's index: said, and offered under that name.
    private static PlannedField byPath(final PlannedField ours,
                                       final List<Other> others,
                                       final Set<String> taken,
                                       final boolean offerNames,
                                       final List<String> notes) {
        final String path = singlePath(ours);
        if (path == null) {
            return ours;
        }
        for (final Other other : others) {
            for (final PlannedField theirs : other.fields()) {
                if (!path.equals(singlePath(theirs)) || theirs.name().equals(ours.name())) {
                    continue;
                }
                final boolean offered = offerNames && !taken.contains(theirs.name())
                                        && Objects.equals(lower(ours.type()), lower(theirs.type()));
                if (offered) {
                    taken.remove(ours.name());
                    taken.add(theirs.name());
                    notes.add("Field " + theirs.name() + " (was " + ours.name() + "): named as " + other.said()
                              + " names Events path " + path + ", so the feed's groups are searched by one name. "
                              + "Worth a look: rename it with changes= if the user wants " + ours.name() + ".");
                    return ours.withName(theirs.name());
                }
                notes.add("Field " + ours.name() + " reads Events path " + path + ", which " + other.said()
                          + " names " + theirs.name() + (Objects.equals(lower(ours.type()), lower(theirs.type()))
                        ? ""
                        : " (type " + theirs.type() + ", here " + ours.type() + ")") + ". Worth a look: one name "
                          + "across the feed's groups searches them alike.");
                return ours;
            }
        }
        return ours;
    }

    // The field's name in another group's index with another type, or read from another Events path: said.
    private static void byName(final PlannedField ours, final List<Other> others, final List<String> notes) {
        for (final Other other : others) {
            for (final PlannedField theirs : other.fields()) {
                if (!theirs.name().equals(ours.name())) {
                    continue;
                }
                if (!Objects.equals(lower(ours.type()), lower(theirs.type()))) {
                    notes.add("Field " + ours.name() + " is " + ours.type() + " here, " + theirs.type() + " in "
                              + other.said() + ". Worth a look: a search across the feed's groups by "
                              + ours.name() + " reads it as two types.");
                } else if (ours.constant() == null && theirs.constant() == null
                           && !overlap(branches(ours.source()), branches(theirs.source()))) {
                    notes.add("Field " + ours.name() + " reads " + ours.source() + " here, " + theirs.source()
                              + " in " + other.said() + ". Worth a look: one name for two Events paths may mean "
                              + "two things.");
                }
                return;
            }
        }
    }

    // The other groups' indexes: those the registry records that neither are the plan's nor hold the group's Events.
    private static List<Other> others(final FieldPlan plan, final Map<String, Object> registry, final String group) {
        final List<Other> out = new ArrayList<>();
        for (final Map<String, Object> entry : FeedIndexes.indexes(registry)) {
            final String index = JsonValues.text(entry.get("index"));
            final List<String> groups = FeedIndexes.groupsOf(entry);
            if (index.equals(plan.indexName()) || groups.stream().anyMatch(each -> each.equalsIgnoreCase(group))) {
                continue;
            }
            final List<PlannedField> fields = FeedIndexes.recordedFields(entry);
            if (!fields.isEmpty()) {
                out.add(new Other(index, groups, fields));
            }
        }
        return out;
    }

    // The one Events path a field reads; null for a constant or one read from several.
    private static String singlePath(final PlannedField field) {
        if (field.constant() != null) {
            return null;
        }
        final List<String> read = branches(field.source());
        return read.size() == 1
                ? read.getFirst()
                : null;
    }

    private static List<String> branches(final String source) {
        if (source == null || source.isBlank()) {
            return List.of();
        }
        return FieldPlans.branches(source).stream().map(String::strip).toList();
    }

    private static boolean overlap(final List<String> ours, final List<String> theirs) {
        return ours.stream().anyMatch(theirs::contains);
    }

    private static String lower(final String text) {
        return text == null
                ? null
                : text.toLowerCase(Locale.ROOT);
    }


    // --------------------------------------------------------------------------------


    /// The plan compared.
    ///
    /// @param plan  The plan, with any field offered under another group's name.
    /// @param notes What is worth a look.
    public record Compared(FieldPlan plan, List<String> notes) {

    }

    // Another group's index.
    private record Other(String index, List<String> groups, List<PlannedField> fields) {

        Other {
            groups = List.copyOf(groups);
            fields = List.copyOf(fields);
        }

        // The index in words: `index x (group 'G')`.
        String said() {
            return "index " + index + " (group" + (groups.size() == 1
                    ? " '"
                    : "s '") + String.join("', '", groups) + "')";
        }
    }
}
