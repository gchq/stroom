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

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.FieldPlans;
import stroom.ai.impl.tools.indexing.PlannedField;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/// The verification dashboard's columns: the agent's suggestion checked against the index's real fields (an unknown
/// one corrected where it plainly means one, else dropped, and said), else a default from the index plan (its time,
/// event code and action, user, host and message), with the index's other useful fields offered to add. The user
/// ticks them in verify_index's own form, so the agent doesn't ask with an ask_user of its own.
final class DashboardColumns {

    /// The most fields offered beside the columns proposed.
    static final int MAX_OFFERED = 6;

    // The Events paths a default column is read from, in the order shown: event code, user, host, message (an
    // action has no one path: event.action is taken by name).
    private static final List<String> DEFAULT_SOURCES = List.of("EventDetail/TypeId", "EventSource/User/Id",
            "EventSource/Device/HostName", "EventDetail/Description");
    private static final String ACTION = "event.action";
    // The same, by name, for an index with no plan to read them from (ECS's, then Stroom's flat names).
    private static final List<String> DEFAULT_NAMES = List.of("event.code", "event.action", "user.name",
            "host.name", "message", "EventTypeId", "UserId", "HostName", "Description");

    private DashboardColumns() {
    }

    /// Checks the columns suggested against the index's fields.
    ///
    /// @param suggested The agent's columns.
    /// @param listed    The index's fields as Stroom lists them; none when not known (then kept as given).
    /// @param planned   The index plan's fields, for an Events path given in place of the field it became; or none.
    /// @return The columns kept (corrected where they plainly mean a field), and what was corrected or dropped.
    static Checked check(final List<String> suggested, final List<String> listed, final List<PlannedField> planned) {
        final Set<String> kept = new LinkedHashSet<>();
        final List<String> said = new ArrayList<>();
        for (final String given : suggested) {
            if (listed.isEmpty() || listed.contains(given)) {
                kept.add(given);
                continue;
            }
            final Optional<String> meant = meant(given, listed, planned);
            if (meant.isPresent()) {
                kept.add(meant.get());
                said.add(given + " -> " + meant.get());
            } else {
                said.add(given + " dropped (not a field of the index)");
            }
        }
        return new Checked(List.copyOf(kept), said);
    }

    /// @param plan      The index plan, or null.
    /// @param timeField The index's time field, or null.
    /// @param listed    The index's fields; none when not known.
    /// @return The default columns: the time, then the plan's fields for the event code and action, user, host
    /// and message (by name where there is no plan), those the index has.
    static List<String> defaults(final FieldPlan plan, final String timeField, final List<String> listed) {
        final Set<String> columns = new LinkedHashSet<>();
        if (timeField != null) {
            columns.add(timeField);
        }
        if (plan != null) {
            final List<String> names = plan.leafFields().stream().map(PlannedField::name).toList();
            for (final String path : DEFAULT_SOURCES) {
                plan.leafFields().stream()
                        .filter(field -> field.source() != null && !field.source().startsWith("@")
                                         && FieldPlans.sourceMatches(field.source(), path))
                        .map(PlannedField::name)
                        .findFirst()
                        .ifPresent(columns::add);
                if (path.equals(DEFAULT_SOURCES.getFirst()) && names.contains(ACTION)) {
                    columns.add(ACTION);
                }
            }
        }
        if (columns.size() <= 1) {
            DEFAULT_NAMES.stream().filter(listed::contains).forEach(columns::add);
        }
        return columns.stream()
                .filter(name -> listed.isEmpty() || listed.contains(name))
                .filter(name -> !IndexChecks.IDS.contains(name))
                .toList();
    }

    /// @param columns The columns proposed.
    /// @param plan    The index plan, or null.
    /// @param listed  The index's fields; none when not known.
    /// @return The index's other fields to offer, up to [#MAX_OFFERED]: the plan's single-valued ones in its order,
    /// else the listed ones.
    static List<String> others(final List<String> columns, final FieldPlan plan, final List<String> listed) {
        final List<String> from = plan == null
                ? listed
                : plan.leafFields().stream().filter(field -> !field.multiple()).map(PlannedField::name).toList();
        return from.stream()
                .filter(name -> !columns.contains(name) && !IndexChecks.IDS.contains(name))
                .filter(name -> listed.isEmpty() || listed.contains(name))
                .distinct()
                .limit(MAX_OFFERED)
                .toList();
    }

    // The field a column plainly means: the same in another case, the field an Events path became, or the one field
    // whose last part it is (name for user.name, not where several end so).
    private static Optional<String> meant(final String given,
                                          final List<String> listed,
                                          final List<PlannedField> planned) {
        final String lower = given.toLowerCase(Locale.ROOT);
        final Optional<String> cased = listed.stream().filter(name -> name.toLowerCase(Locale.ROOT).equals(lower))
                .findFirst();
        if (cased.isPresent()) {
            return cased;
        }
        final String path = ToolText.strip(given.replace('.', '/'), "/");
        final Optional<String> became = planned.stream()
                .filter(field -> field.source() != null
                                 && FieldPlans.sourceMatches(ToolText.strip(field.source(), "/"), path))
                .map(PlannedField::name)
                .filter(listed::contains)
                .findFirst();
        if (became.isPresent()) {
            return became;
        }
        final List<String> ending = listed.stream()
                .filter(name -> name.toLowerCase(Locale.ROOT).endsWith("." + lower))
                .toList();
        return ending.size() == 1
                ? Optional.of(ending.getFirst())
                : Optional.empty();
    }


    // --------------------------------------------------------------------------------


    /// The columns suggested, as checked.
    ///
    /// @param columns The columns kept.
    /// @param said    What was corrected (`given -> field`) or dropped.
    record Checked(List<String> columns, List<String> said) {

    }
}
