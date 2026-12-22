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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.UserActionLookup;
import stroom.ai.impl.UserActions;
import stroom.docref.DocRef;
import stroom.mcp.impl.McpTestClient;
import stroom.processor.shared.ProcessorFilter;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The check every build case is scored on that its Elasticsearch requests reach the user: each request a tool's
/// result gives is among the result's user actions the chat keeps, checked as another MCP server's are
/// ([UserActions#check(Object, long)], with no actions of Stroom's own tools), as a client that isn't Stroom's own
/// chat would see them.
///
/// Each result is checked against Stroom as it was when the call was made, not as it is once the build is done:
/// that check reads the index the pipeline writes to, and a build may rename its index after (`rename_index`), so a
/// request made for the earlier name (the template's commit, the drop before indexing) would fail it then (e.g. one
/// renamed to `-v2`, back, then to `-v3`). The renames made after a call are
/// undone for it, from their results (`was` and `index name`).
final class EvalElasticRequests {

    // A text that is an Elasticsearch request: its method, then a path.
    private static final Pattern ELASTIC_REQUEST = Pattern.compile("(PUT|POST|DELETE) [_a-z]");
    // A template's PUT, its name.
    private static final Pattern PUT_TEMPLATE = Pattern.compile("PUT _index_template/(\\S+)");
    private static final String USER_ACTIONS = "user_actions";
    private static final String ON_CLUSTER = "on_cluster";
    private static final String RENAME_INDEX = "rename_index";

    private EvalElasticRequests() {
        // Static only.
    }

    /// The Elasticsearch requests the calls' results gave (a text starting PUT, POST or DELETE, anywhere in a result)
    /// that aren't among the result's user actions the chat keeps. A review round's aren't judged
    /// ([EvalScore#reviewRound]): shown for review before anything is done, their user actions come with the call
    /// after the user agrees.
    ///
    /// @param calls  A build's tool calls, in the order made.
    /// @param lookup Stroom's state, as the user sees it now.
    /// @param nowMs  The time now.
    /// @return Each request not shown, as `<tool>: <request's first line>`, in the order given.
    static List<String> notShown(final List<McpTestClient.Called> calls,
                                 final UserActionLookup lookup,
                                 final long nowMs) {
        final List<String> dropped = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            final McpTestClient.Called call = calls.get(i);
            if (!(call.result().structuredContent() instanceof final Map<?, ?> result)
                || EvalScore.reviewRound(result)) {
                continue;
            }
            final Set<String> requests = new LinkedHashSet<>();
            elasticRequests(result, requests);
            if (requests.isEmpty()) {
                continue;
            }
            final List<Rename> later = renames(calls.subList(i + 1, calls.size()));
            final UserActions userActions = new UserActions(later.isEmpty()
                    ? lookup
                    : new IndexNamesThen(lookup, later));
            final Set<String> shown = new HashSet<>();
            userActions.check(result.get(USER_ACTIONS), nowMs).stream()
                    .filter(record -> record.request() != null)
                    .forEach(record -> shown.add(record.request().lines().findFirst().orElse("").strip()));
            requests.stream()
                    .filter(request -> !shown.contains(request))
                    .filter(request -> !alreadyCommitted(request, result))
                    .forEach(request -> dropped.add(call.tool() + ": " + request));
        }
        return dropped;
    }

    /// @param calls Tool calls, in the order made.
    /// @return The index renames they made, in order: each `rename_index` that was done and says both names.
    static List<Rename> renames(final List<McpTestClient.Called> calls) {
        final List<Rename> renames = new ArrayList<>();
        for (final McpTestClient.Called call : calls) {
            if (RENAME_INDEX.equals(call.tool()) && !Boolean.TRUE.equals(call.result().isError())
                && call.result().structuredContent() instanceof final Map<?, ?> result
                && result.get("was") instanceof final String was
                && result.get("index name") instanceof final String now) {
                renames.add(new Rename(was, now));
            }
        }
        return renames;
    }

    /// @param names Index names as they are after the renames.
    /// @param later Renames, in the order made.
    /// @return The names as they were before them: each rename undone, the last first.
    static Set<String> before(final Set<String> names, final List<Rename> later) {
        final Set<String> out = new HashSet<>(names);
        for (int i = later.size() - 1; i >= 0; i--) {
            final Rename rename = later.get(i);
            if (out.remove(rename.now())) {
                out.add(rename.was());
            }
        }
        return out;
    }

    // Whether a request is the PUT of a template the result says is already committed to the cluster: one of that
    // name there counts as committed whatever its body (as the user may have tweaked
    // its settings by hand), so no commit is offered for it.
    private static boolean alreadyCommitted(final String request, final Map<?, ?> result) {
        final Matcher put = PUT_TEMPLATE.matcher(request);
        return put.matches()
               && result.get(ON_CLUSTER) instanceof final String onCluster
               && onCluster.startsWith("'" + put.group(1) + "' is committed to cluster ");
    }

    // The first lines of the Elasticsearch requests anywhere in a value.
    private static void elasticRequests(final Object value, final Set<String> into) {
        if (value instanceof final Map<?, ?> map) {
            map.values().forEach(item -> elasticRequests(item, into));
        } else if (value instanceof final List<?> list) {
            list.forEach(item -> elasticRequests(item, into));
        } else if (value instanceof final String text && ELASTIC_REQUEST.matcher(text).lookingAt()) {
            into.add(text.lines().findFirst().orElse("").strip());
        }
    }


    // --------------------------------------------------------------------------------


    /// An index renamed by `rename_index`.
    ///
    /// @param was Its name before.
    /// @param now Its name after.
    record Rename(String was, String now) {

    }


    // --------------------------------------------------------------------------------


    // Stroom as it was before the renames: the index names a pipeline writes to with them undone, the rest as it is.
    private static final class IndexNamesThen implements UserActionLookup {

        private final UserActionLookup now;
        private final List<Rename> later;

        private IndexNamesThen(final UserActionLookup now, final List<Rename> later) {
            this.now = now;
            this.later = later;
        }

        @Override
        public Set<String> elasticIndexNames(final DocRef pipeline) {
            return before(now.elasticIndexNames(pipeline), later);
        }

        @Override
        public Set<String> formerElasticIndexNames(final DocRef pipeline) {
            // Kept, not undone: a name stays former once renamed from, whatever came after.
            return now.formerElasticIndexNames(pipeline);
        }

        @Override
        public Set<DocRef> elasticClusters(final DocRef pipeline) {
            return now.elasticClusters(pipeline);
        }

        @Override
        public Optional<ProcessorFilter> filter(final int id) {
            return now.filter(id);
        }

        @Override
        public Optional<DocRef> find(final DocRef docRef) {
            return now.find(docRef);
        }

        @Override
        public boolean canEdit(final DocRef docRef) {
            return now.canEdit(docRef);
        }

        @Override
        public Optional<String> savedDocumentation(final DocRef docRef) {
            return now.savedDocumentation(docRef);
        }

        @Override
        public Optional<DocRef> instructionsIn(final DocRef folder) {
            return now.instructionsIn(folder);
        }

        @Override
        public DocRef createInstructions(final DocRef folder, final String text) {
            return now.createInstructions(folder, text);
        }

        @Override
        public Optional<DocRef> skillsIn(final DocRef folder) {
            return now.skillsIn(folder);
        }

        @Override
        public DocRef createSkills(final DocRef folder, final String text) {
            return now.createSkills(folder, text);
        }

        @Override
        public Set<String> tags(final DocRef docRef) {
            return now.tags(docRef);
        }

        @Override
        public Optional<DocRef> usableDataSource(final String query) {
            return now.usableDataSource(query);
        }
    }
}
