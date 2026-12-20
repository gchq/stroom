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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// A draft_index_mapping result too large for a client outside Stroom ([LargeResults]): a plan of many fields, amended
/// a change at a time, can give results of about 100,000 characters each, which a client saves to a file of its own, so
/// the plan's problems and the sample's paths not mapped go unread. Outlined: the plan's fields each on a line (name,
/// type and where its value comes from), the template rendered from it and the field mapping by their size; what to act
/// on and the table to show the user kept whole.
final class IndexMappingOutline {

    // The most characters of where a field's value comes from said in an outline.
    private static final int SOURCE_CHARS = 120;
    // The most characters of the field mapping's start said in an outline.
    private static final int MAPPING_CHARS = 1_000;

    private IndexMappingOutline() {
        // Static only.
    }

    /// Gives a draft_index_mapping result in outline when it is too large for the caller ([LargeResults#apply]).
    ///
    /// @param caller    Who called the tool.
    /// @param workspace The session's workspace, if it has one.
    /// @param key       The index name the plan is for.
    /// @param result    The result, changed in place.
    /// @param limit     The most characters it is given whole in.
    /// @return True if it was given in outline.
    static boolean outlineIfLarge(final ToolCaller caller,
                                  final Optional<SessionWorkspace> workspace,
                                  final String key,
                                  final Map<String, Object> result,
                                  final int limit) {
        return LargeResults.of(ToolName.DRAFT_INDEX_MAPPING.id(), key)
                .keep("status", "table", "drafted", "changed", "replaced", "populated_paths_not_mapped",
                        "fields_not_in_sample", "fields_rare", "data_sources", "convention_paths_not_in_sample",
                        "draft_notes", "feed_index", "timestamp_candidates")
                .outline("plan", (value, room) -> plan(value))
                .outline("rendered", (value, room) -> sized(value, "The index template (or index fields) "
                                                                   + "rendered from the plan"))
                .outline("field_mapping", (value, room) -> fieldMapping(value))
                .cutTheRest()
                .apply(caller, workspace, result, limit);
    }

    // The plan in brief: each field on a line, the rest of it as it is but its shared templates by name.
    private static Object plan(final Object value) {
        if (!(value instanceof final Map<?, ?> plan)) {
            return value;
        }
        final Map<String, Object> outlined = new LinkedHashMap<>();
        outlined.put("outlined", "The plan's fields, each as name (type) <- where its value comes from; the whole "
                                 + "plan is in the saved result, and kept for the session: save_xslt with index_plan "
                                 + "left out saves from it.");
        plan.forEach((key, part) -> {
            if ("fields".equals(key)) {
                outlined.put("fields", fields(part));
            } else if ("shared".equals(key) && part instanceof final List<?> shared && !shared.isEmpty()) {
                outlined.put("shared", shared.size() + " shared template(s), in the saved result");
            } else {
                outlined.put(String.valueOf(key), part);
            }
        });
        return outlined;
    }

    private static List<String> fields(final Object value) {
        final List<String> said = new ArrayList<>();
        for (final Object entry : JsonValues.listOrEmpty(value)) {
            if (entry instanceof final Map<?, ?> field) {
                final String source = NullSafe.string(NullSafe.get(field.get("source"), String::valueOf));
                final int items = JsonValues.listOrEmpty(field.get("items")).size();
                said.add(field.get("name") + " (" + field.get("type") + ")"
                         + (source.isEmpty()
                        ? ""
                        : " <- " + LargeResults.head(source, SOURCE_CHARS))
                         + (items == 0
                        ? ""
                        : ", " + items + " item field(s)"));
            }
        }
        return said;
    }

    private static Object sized(final Object value, final String what) {
        final Map<String, Object> outlined = new LinkedHashMap<>();
        outlined.put("outlined", what + ": in the saved result.");
        outlined.put("characters", LargeResults.length(value));
        return outlined;
    }

    private static Object fieldMapping(final Object value) {
        if (!(value instanceof final String text)) {
            return sized(value, "The field mapping");
        }
        final Map<String, Object> outlined = new LinkedHashMap<>();
        outlined.put("outlined", "The field mapping, its start: the rest in the saved result.");
        outlined.put("characters", text.length());
        outlined.put("start", LargeResults.head(text, MAPPING_CHARS));
        return outlined;
    }
}
