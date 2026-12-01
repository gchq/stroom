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

import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/// An index plan drafted again once the translation mapping changed under it (decided by the user, 2026-12-02):
/// from the build's latest plan, so the user's choices in it stand (custom namespaces, the names, types and
/// transforms of its fields, the fields they left out, drop_when, stand-ins), with the fields the new mapping writes
/// that it has none for added from the fresh draft and those whose source the mapping no longer writes removed.
///
/// A field of the fresh draft is one the user left out when the draft the latest plan grew from proposed its source
/// too: it stays out. Without that earlier proposal (a plan kept before it was), every field the latest plan lacks
/// is added, and said.
final class IndexPlanRedraft {

    private IndexPlanRedraft() {
        // Static only.
    }

    /// @param latest         The build's latest plan for the index.
    /// @param fresh          The plan drafted afresh over the current Events.
    /// @param proposedBefore The sources the draft the latest plan grew from proposed, or null when not kept.
    /// @param readNow        Whether the current Events, or the translation that writes them, have a source path.
    /// @return The latest plan with the fields added and removed, and which.
    static Redrafted redraft(final FieldPlan latest,
                             final FieldPlan fresh,
                             final Set<String> proposedBefore,
                             final Predicate<String> readNow) {
        final List<PlannedField> fields = new ArrayList<>();
        final List<String> removed = new ArrayList<>();
        for (final PlannedField field : latest.fields()) {
            if (stillRead(latest, field, readNow)) {
                fields.add(field);
            } else {
                removed.add(said(field));
            }
        }
        final Set<String> sources = new LinkedHashSet<>();
        latest.fields().forEach(field -> sources.add(NullSafe.string(field.source())));
        final List<String> added = new ArrayList<>();
        final List<String> leftOut = new ArrayList<>();
        final List<String> nameTaken = new ArrayList<>();
        for (final PlannedField field : fresh.fields()) {
            final String source = NullSafe.string(field.source());
            if (source.isEmpty() || sources.contains(source)) {
                continue;
            }
            if (proposedBefore != null && proposedBefore.contains(source)) {
                leftOut.add(said(field));
            } else if (fields.stream().anyMatch(kept -> kept.name().equals(field.name()))) {
                nameTaken.add(said(field));
            } else {
                fields.add(field);
                added.add(said(field));
            }
        }
        final Set<String> namespaces = new LinkedHashSet<>(latest.customNamespaces());
        namespaces.addAll(fresh.customNamespaces());
        final Map<String, String> standIns = new LinkedHashMap<>(fresh.standIns());
        standIns.putAll(latest.standIns());
        final FieldPlan plan = latest.withFields(fields)
                .withConvention(latest.convention(), List.copyOf(namespaces))
                .withStandIns(standIns)
                .withEventsNamespace(fresh.eventsNamespace());
        return new Redrafted(plan, added, removed, leftOut, nameTaken);
    }

    /// @param plan A plan.
    /// @return The sources of its fields, as a draft proposed them.
    static List<String> sources(final FieldPlan plan) {
        return plan.fields().stream()
                .map(field -> NullSafe.string(field.source()))
                .filter(source -> !source.isEmpty())
                .distinct()
                .toList();
    }

    // Kept: a field with no source of its own (an id, a constant, one a shared template writes), or one the Events
    // or the translation have.
    private static boolean stillRead(final FieldPlan plan,
                                     final PlannedField field,
                                     final Predicate<String> readNow) {
        final String source = field.source();
        return NullSafe.isBlankString(source) || source.startsWith("@") || source.startsWith("shared:")
               || plan.writtenBy(field.name()) != null || readNow.test(source);
    }

    private static String said(final PlannedField field) {
        return field.name() + " <- " + field.source();
    }


    // --------------------------------------------------------------------------------


    /// The plan drafted again from the latest.
    ///
    /// @param plan      The latest plan, its fields added and removed.
    /// @param added     The fields added, as `name <- source`.
    /// @param removed   The fields removed, whose source the mapping no longer writes.
    /// @param leftOut   Fields of the fresh draft the user left out before, still left out.
    /// @param nameTaken Fields of the fresh draft not added, as a field of the latest plan has the name.
    record Redrafted(FieldPlan plan,
                     List<String> added,
                     List<String> removed,
                     List<String> leftOut,
                     List<String> nameTaken) {

        /// @return What the reply says of it.
        Map<String, Object> said() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("note", "Drafted again from the build's latest plan for the index, as the translation mapping "
                            + "changed since: its fields, names, types, transforms and drops stand; only these "
                            + "changed.");
            out.put("added", added);
            out.put("removed", removed);
            if (!leftOut.isEmpty()) {
                out.put("still_left_out", leftOut);
            }
            if (!nameTaken.isEmpty()) {
                out.put("not_added_name_taken", nameTaken);
            }
            return out;
        }
    }
}
