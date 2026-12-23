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

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexPresence.Template;
import stroom.ai.api.ElasticIndexPresence.Templates;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The next free version of a new Elasticsearch index's name: of the name planned, with any trailing `-vN`, the
/// highest N in use plus one (`v1` where none is), in use meaning an index, data stream, alias or index template
/// on the cluster, or a pipeline or Elastic Index doc outside the build. Only the trailing `-vN` varies, so a name
/// with `{variables}` before it works (each taken as any value). Otherwise an agent invents the versions to offer
/// (`-v1` or `-v2`) and asks the user itself. Only read: nothing in Elasticsearch is changed.
class IndexVersions {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexVersions.class);

    // A name's trailing version: -v and up to 9 digits (more is a timestamp, no version).
    private static final Pattern TRAILING = Pattern.compile("(?i)^(.+)-v([0-9]{1,9})$");
    private static final Pattern VARIABLE = Pattern.compile("\\{[^}]*}");
    // The most names said for the highest version.
    private static final int MAX_SAID = 3;

    private final ProductionIndexes productionIndexes;
    private final Provider<ElasticIndexPresence> presenceProvider;

    /// @param productionIndexes The pipelines and Elastic Index docs outside a build.
    /// @param presenceProvider  Looks names and index templates up on a cluster, as the user.
    @Inject
    IndexVersions(final ProductionIndexes productionIndexes,
                  final Provider<ElasticIndexPresence> presenceProvider) {
        this.productionIndexes = productionIndexes;
        this.presenceProvider = presenceProvider;
    }

    /// Proposes the next free version of a new index's name.
    ///
    /// @param build       The build making the index; its own documents are left out.
    /// @param cluster     The Elastic Cluster doc the index goes on.
    /// @param clusterName The cluster's name, as said.
    /// @param indexName   The name planned, e.g. `stroom-ecs-azure-messaging-v1`.
    /// @return The name proposed and why; empty for a name with a version token not at its end, or with variables
    /// and no trailing version (left as it is).
    Optional<Proposal> next(final String build,
                            final DocRef cluster,
                            final String clusterName,
                            final String indexName) {
        final String base = base(indexName);
        if (base == null) {
            return Optional.empty();
        }
        final NavigableMap<Integer, List<String>> inUse = new TreeMap<>();
        for (final ProductionIndexes.Claim claim : productionIndexes.claimsOutside(build)) {
            for (final String name : claim.filled()) {
                version(base, name).ifPresent(version -> said(inUse, version, PipelineDoc.TYPE.equals(
                        claim.doc().getType())
                        ? "pipeline '" + claim.doc().getName() + "' writes to '" + name + "'"
                        : "Elastic Index doc '" + claim.doc().getName() + "' names '" + name + "'"));
            }
        }
        final List<String> unknown = new ArrayList<>();
        final Presence presence = presence(cluster, ExistingIndexes.lookedUp(base) + "v*");
        if (presence.state() == State.UNKNOWN) {
            unknown.add("its indexes (" + presence.message() + ")");
        }
        presence.dataStreams().forEach(name -> version(base, name).ifPresent(version -> said(inUse, version,
                "data stream '" + name + "'")));
        presence.indices().forEach(name -> version(base, name).ifPresent(version -> said(inUse, version,
                "index '" + name + "'")));
        presence.aliases().forEach(name -> version(base, name).ifPresent(version -> said(inUse, version,
                "alias '" + name + "'")));
        final Templates templates = templates(cluster);
        if (!templates.known()) {
            unknown.add("its index templates (" + templates.message() + ")");
        }
        for (final Template template : templates.templates()) {
            final List<String> names = new ArrayList<>(template.indexPatterns());
            names.add(template.name());
            names.stream()
                    .map(name -> version(base, name))
                    .flatMap(Optional::stream)
                    .max(Integer::compare)
                    .ifPresent(version -> said(inUse, version, "index template '" + template.name() + "'"));
        }
        final int next = inUse.isEmpty()
                ? 1
                : inUse.lastKey() + 1;
        final String proposed = base + "v" + next;
        final String pattern = base + "v*";
        String why = inUse.isEmpty()
                ? "v1: nothing on cluster " + clusterName + " or in Stroom has a version of '" + pattern + "'"
                : "v" + next + ", the next free version: v" + inUse.lastKey() + " is in use ("
                  + String.join("; ", inUse.lastEntry().getValue()) + ")";
        if (!unknown.isEmpty()) {
            why += ". Cluster " + clusterName + " couldn't be checked for " + String.join(" or ", unknown);
        }
        return Optional.of(new Proposal(proposed, why));
    }

    /// @param indexName A name planned.
    /// @return What its versions follow, ending in `-` (`acme-events-` for `acme-events-v1`); null for a name
    /// left as it is: one with no trailing version (`acme-events`, the agent's or the user's choice), or a version
    /// token not at its end (`twitter-v1.1`).
    static String base(final String indexName) {
        if (indexName == null || indexName.isBlank()) {
            return null;
        }
        final String name = indexName.strip();
        final Matcher trailing = TRAILING.matcher(name);
        return trailing.matches()
                ? trailing.group(1) + "-"
                : null;
    }

    /// @param name The index name chosen.
    /// @param free The next free version of it, as [#next] proposed it.
    /// @return True if the name's version is below the next free one, so in use (a later one, the user's, isn't).
    static boolean taken(final String name, final String free) {
        final String base = base(name);
        if (base == null) {
            return false;
        }
        final Optional<Integer> chosen = version(base, name);
        final Optional<Integer> next = version(base, free);
        return chosen.isPresent() && next.isPresent() && chosen.get() < next.get();
    }

    /// @param base A name's base ([#base]), perhaps with variables (each any value).
    /// @param name A name in use, an index pattern (`acme-events-v2*`) or a backing index
    /// (`acme-events-v2-000001`).
    /// @return The version it holds of the base; empty when it holds none.
    static Optional<Integer> version(final String base, final String name) {
        if (name == null) {
            return Optional.empty();
        }
        final StringBuilder regex = new StringBuilder("(?i)");
        int at = 0;
        final Matcher variable = VARIABLE.matcher(base);
        while (variable.find()) {
            regex.append(Pattern.quote(base.substring(at, variable.start()))).append(".+?");
            at = variable.end();
        }
        regex.append(Pattern.quote(base.substring(at))).append("v([0-9]{1,9})(?![0-9])");
        final Matcher matcher = Pattern.compile(regex.toString()).matcher(name.strip().toLowerCase(Locale.ROOT));
        return matcher.lookingAt()
                ? Optional.of(Integer.parseInt(matcher.group(1)))
                : Optional.empty();
    }

    private static void said(final Map<Integer, List<String>> inUse, final int version, final String what) {
        final List<String> said = inUse.computeIfAbsent(version, key -> new ArrayList<>());
        if (said.size() < MAX_SAID && !said.contains(what)) {
            said.add(what);
        }
    }

    private Presence presence(final DocRef cluster, final String pattern) {
        try {
            return presenceProvider.get().check(cluster, pattern);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to look '{}' up: {}", pattern, e.getMessage()), e);
            return Presence.unknown(e.getMessage());
        }
    }

    private Templates templates(final DocRef cluster) {
        try {
            return presenceProvider.get().templates(cluster);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to list templates: {}", e.getMessage()), e);
            return Templates.unknown(e.getMessage());
        }
    }


    // --------------------------------------------------------------------------------


    /// A new index's name, proposed.
    ///
    /// @param name The name.
    /// @param why  Why that version, said for the user.
    record Proposal(String name, String why) {

    }
}
