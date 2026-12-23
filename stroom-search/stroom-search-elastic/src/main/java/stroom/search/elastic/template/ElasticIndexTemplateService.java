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

package stroom.search.elastic.template;

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexPresence.Templates;
import stroom.ai.api.ElasticIndexResolver;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.ComponentTemplate;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.IndexTemplate;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.OverlappingTemplate;
import stroom.search.elastic.template.ElasticIndexTemplatesResponse.Status;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// Reads the index template and component templates that apply to an index name from Elasticsearch.
///
/// It finds them as Elasticsearch itself would for a new index of that name:
/// 1. Resolves the index name, which may be a pattern or an alias, to the newest concrete index or data
///    stream it stands for, falling back to the index name itself if nothing resolves.
/// 2. Of the index templates whose index patterns match that name, takes the one with the highest priority.
/// 3. Reads each component template in that template's `composed_of`.
///
/// Each call can fail on its own, most often for want of privileges, so each part reports its own
/// outcome and a failed part never stops the others being returned. Only a cluster that cannot be reached
/// at all fails the whole read.
///
/// It also says whether an index name already stands for something on the cluster, and how many documents it
/// holds ([#presence]), from the same `_resolve/index` request, and which concrete indices an index name stands for
/// ([#concreteIndices]), so Stroom AI can tell two Elastic Index docs over the same indices.
public class ElasticIndexTemplateService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ElasticIndexTemplateService.class);

    private static final int HTTP_FORBIDDEN = 403;
    private static final int HTTP_NOT_FOUND = 404;
    private static final String INDEX_NOT_FOUND_EXCEPTION = "index_not_found_exception";

    @Inject
    public ElasticIndexTemplateService() {
    }

    /// Reads the templates that apply to an index name.
    ///
    /// @param indexName    The Elastic Index doc's index name, which may be a pattern or an alias.
    /// @param elasticGet   Makes the GET requests to the doc's cluster.
    /// @return The templates, each part with its own outcome.
    /// @throws IOException If the cluster could not be reached at all.
    public ElasticIndexTemplatesResponse read(final String indexName, final ElasticGet elasticGet)
            throws IOException {
        final Resolved resolved = resolve(indexName, elasticGet);
        final String templateTarget = Objects.requireNonNullElse(resolved.name(), indexName);

        final IndexTemplate indexTemplate = readIndexTemplate(templateTarget, elasticGet);
        final List<ComponentTemplate> componentTemplates = indexTemplate.getStatus() == Status.OK
                ? readComponentTemplates(indexTemplate.getBody(), elasticGet)
                : List.of();

        return new ElasticIndexTemplatesResponse(
                indexName,
                resolved.name(),
                resolved.message(),
                indexTemplate,
                componentTemplates);
    }

    /// Says whether an index name already stands for something on the cluster (a data stream, an index or an
    /// alias), and how many documents it holds. A cluster that refuses or answers unreadably gives
    /// [State#UNKNOWN], never [State#ABSENT]. So does a name Elasticsearch reads as more than one name, or as
    /// another than it says ([#notOneName(String)]), whose answer can't say that nothing of that name exists. Only
    /// Elasticsearch's own index-not-found answer gives [State#ABSENT]: any other HTTP 404, such as a reverse proxy's,
    /// gives [State#UNKNOWN].
    ///
    /// @param indexName  An index name, as an indexing pipeline writes to it, or a pattern of them (`*` for any
    ///                   run of characters).
    /// @param elasticGet Makes the GET requests to the cluster.
    /// @return What the name stands for, or why that isn't known.
    /// @throws IOException If the cluster could not be reached at all.
    public Presence presence(final String indexName, final ElasticGet elasticGet) throws IOException {
        final String notOneName = notOneName(indexName);
        if (notOneName != null) {
            return Presence.unknown(LogUtil.message("'{}' is {}, so whether it exists can't be told from the cluster",
                    indexName, notOneName));
        }
        final ElasticGetResponse response = elasticGet.get("/_resolve/index/" + encode(indexName));
        if (!response.isSuccess()) {
            return isIndexNotFound(response)
                    ? Presence.absent()
                    : Presence.unknown(resolveFailureMessage(response));
        }
        final ResolvedNames names;
        try {
            names = resolvedNames(JsonUtil.getMapper().readTree(response.body()));
        } catch (final JacksonException e) {
            return Presence.unknown(unreadableMessage("_resolve/index", e));
        }
        if (names.isEmpty()) {
            return Presence.absent();
        }
        classifyAliasTargets(names, elasticGet);
        final ElasticGetResponse counted = elasticGet.get("/" + encode(indexName) + "/_count");
        Long documents = null;
        String message = null;
        if (counted.isSuccess()) {
            try {
                final OptionalLong count = toLong(JsonUtil.getMapper().readTree(counted.body()).path("count"));
                if (count.isPresent()) {
                    documents = count.getAsLong();
                } else {
                    message = "The _count response from Elasticsearch gave no count";
                }
            } catch (final JacksonException e) {
                message = unreadableMessage("_count", e);
            }
        } else {
            message = LogUtil.message("Its documents couldn't be counted: {}", errorMessage(counted));
        }
        return new Presence(State.PRESENT, names.dataStreams(), names.indices(), names.aliases(), documents,
                message);
    }

    /// Lists the cluster's index templates, each with its index patterns. A cluster that refuses or answers
    /// unreadably gives templates not known, with why.
    ///
    /// @param elasticGet Makes the GET requests to the cluster.
    /// @return The templates, or why they aren't known.
    /// @throws IOException If the cluster could not be reached at all.
    public Templates templates(final ElasticGet elasticGet) throws IOException {
        final ElasticGetResponse response = elasticGet.get("/_index_template");
        if (!response.isSuccess()) {
            return Templates.unknown(errorMessage(response));
        }
        try {
            final List<ElasticIndexPresence.Template> templates = new ArrayList<>();
            for (final JsonNode entry : JsonUtil.getMapper().readTree(response.body()).path("index_templates")) {
                final String name = stringOrNull(entry.path("name"));
                if (name != null) {
                    templates.add(new ElasticIndexPresence.Template(name,
                            strings(entry.path("index_template").path("index_patterns"))));
                }
            }
            return Templates.of(templates);
        } catch (final JacksonException e) {
            return Templates.unknown(unreadableMessage("_index_template", e));
        }
    }

    /// Says why an index name is not one name (or one pattern) whose absence a `_resolve/index` answer shows: a list,
    /// which is not found as a whole when any one of its names is missing though the others exist; date math
    /// (`<name-{now/d}>`), which stands for one date's name; an exclusion (`-name`), or an addition (`+name`); or
    /// a remote cluster's name (`cluster:name`).
    ///
    /// @param indexName An index name.
    /// @return Why it isn't one name, in words (e.g. `a list of names`), or null if it is one.
    static String notOneName(final String indexName) {
        final String name = NullSafe.string(indexName).strip();
        if (name.contains(",")) {
            return "a list of names";
        }
        if (name.startsWith("<")) {
            return "date math";
        }
        if (name.startsWith("-") || name.startsWith("+")) {
            return "an exclusion or addition, not a name";
        }
        if (name.contains(":")) {
            return "another cluster's name";
        }
        return null;
    }

    /// The concrete indices an index name stands for on the cluster: an index by its name, a data stream by its
    /// backing indices, an alias by what it points at, a pattern by all it matches (as a search expands it).
    ///
    /// @param cluster    The uuid of the cluster's Elastic Cluster doc, said in the answer.
    /// @param indexName  An Elastic Index doc's index name, which may be a pattern, an alias or a list.
    /// @param elasticGet Makes the GET requests to the cluster.
    /// @return The concrete indices (none where Elasticsearch itself says the name stands for nothing), or why they
    ///         aren't known.
    /// @throws IOException If the cluster could not be reached at all.
    public ElasticIndexResolver.Resolved concreteIndices(final String cluster,
                                                         final String indexName,
                                                         final ElasticGet elasticGet) throws IOException {
        final ElasticGetResponse response = elasticGet.get("/_resolve/index/" + encode(indexName));
        if (!response.isSuccess()) {
            return isIndexNotFound(response)
                    ? ElasticIndexResolver.Resolved.of(cluster, List.of())
                    : ElasticIndexResolver.Resolved.failed(resolveFailureMessage(response));
        }
        final List<String> indices = new ArrayList<>();
        final List<String> aliasDataStreams = new ArrayList<>();
        try {
            final JsonNode root = JsonUtil.getMapper().readTree(response.body());
            final List<String> dataStreams = new ArrayList<>();
            for (final JsonNode dataStream : root.path("data_streams")) {
                addIfNamed(dataStreams, dataStream.path("name"));
                dataStream.path("backing_indices").forEach(index -> addIfNamed(indices, index));
            }
            root.path("indices").forEach(index -> addIfNamed(indices, index.path("name")));
            for (final JsonNode alias : root.path("aliases")) {
                alias.path("indices").forEach(index -> addIfNamed(indices, index));
                alias.path("data_streams").forEach(dataStream -> addIfNamed(aliasDataStreams, dataStream));
            }
            aliasDataStreams.removeAll(dataStreams);
        } catch (final JacksonException e) {
            return ElasticIndexResolver.Resolved.failed(unreadableMessage("_resolve/index", e));
        }
        // An alias of data streams names them, not their backing indices: each resolved on its own.
        for (final String dataStream : aliasDataStreams) {
            final ElasticIndexResolver.Resolved backing = concreteIndices(cluster, dataStream, elasticGet);
            if (!backing.resolved()) {
                return backing;
            }
            backing.indices().forEach(index -> addIfAbsent(indices, index));
        }
        return ElasticIndexResolver.Resolved.of(cluster, indices);
    }

    /// Whether a name matches an Elasticsearch index pattern, as Elasticsearch matches them: `*` stands for
    /// any run of characters, including none, and every other character stands for itself.
    ///
    /// @param pattern An index pattern, e.g. `ecs-*`.
    /// @param name    An index or data stream name.
    /// @return True if the name matches.
    static boolean matchesIndexPattern(final String pattern, final String name) {
        if (pattern == null || name == null) {
            return false;
        }
        final String regex = Arrays.stream(pattern.split("\\*", -1))
                .map(Pattern::quote)
                .collect(Collectors.joining(".*"));
        return name.matches(regex);
    }

    private Resolved resolve(final String indexName, final ElasticGet elasticGet) throws IOException {
        final ElasticGetResponse response = elasticGet.get("/_resolve/index/" + encode(indexName));
        if (!response.isSuccess()) {
            // A name that matches nothing is not a failure, the template is still found by pattern
            return isIndexNotFound(response)
                    ? new Resolved(null, null)
                    : new Resolved(null, resolveFailureMessage(response));
        }

        final Map<String, List<String>> candidates;
        try {
            candidates = resolveCandidates(JsonUtil.getMapper().readTree(response.body()));
        } catch (final JacksonException e) {
            return new Resolved(null, unreadableMessage("_resolve/index", e));
        }
        if (candidates.isEmpty()) {
            return new Resolved(null, null);
        }

        final Map<String, Long> creationDates = readCreationDates(indexName, elasticGet);
        return new Resolved(newest(candidates, creationDates), null);
    }

    // The names a template could be matched against, each with the concrete indices behind it. A data
    // stream stands in for its backing indices, as templates match the data stream's name, not theirs.
    private Map<String, List<String>> resolveCandidates(final JsonNode root) {
        final Map<String, List<String>> candidates = new LinkedHashMap<>();

        for (final JsonNode dataStream : root.path("data_streams")) {
            final String name = stringOrNull(dataStream.path("name"));
            if (name != null) {
                final List<String> backingIndices = candidates.computeIfAbsent(name, k -> new ArrayList<>());
                dataStream.path("backing_indices").forEach(index -> addIfNamed(backingIndices, index));
            }
        }

        for (final JsonNode index : root.path("indices")) {
            final String name = stringOrNull(index.path("name"));
            if (name != null) {
                final String dataStream = stringOrNull(index.path("data_stream"));
                if (dataStream != null) {
                    addIfAbsent(candidates.computeIfAbsent(dataStream, k -> new ArrayList<>()), name);
                } else {
                    addIfAbsent(candidates.computeIfAbsent(name, k -> new ArrayList<>()), name);
                }
            }
        }

        // An alias lists what it points at, which need not match the expression itself
        for (final JsonNode alias : root.path("aliases")) {
            for (final JsonNode index : alias.path("indices")) {
                final String name = stringOrNull(index);
                if (name != null && !isBackingIndexOf(candidates, name)) {
                    addIfAbsent(candidates.computeIfAbsent(name, k -> new ArrayList<>()), name);
                }
            }
            for (final JsonNode dataStream : alias.path("data_streams")) {
                final String name = stringOrNull(dataStream);
                if (name != null) {
                    candidates.computeIfAbsent(name, k -> new ArrayList<>());
                }
            }
        }
        return candidates;
    }

    // An alias's targets, which Elasticsearch names without saying which are data streams (deleted as one, not as an
    // index), each resolved on its own; one that can't be is taken for an index.
    private void classifyAliasTargets(final ResolvedNames names, final ElasticGet elasticGet) throws IOException {
        for (final String target : names.aliasTargets()) {
            final ElasticGetResponse response = elasticGet.get("/_resolve/index/" + encode(target));
            boolean dataStream = false;
            if (response.isSuccess()) {
                try {
                    dataStream = !JsonUtil.getMapper().readTree(response.body()).path("data_streams").isEmpty();
                } catch (final JacksonException e) {
                    LOGGER.debug("Unable to read what alias target '{}' is: {}", target, e.getMessage());
                }
            }
            addIfAbsent(dataStream
                    ? names.dataStreams()
                    : names.indices(), target);
        }
    }

    // What a _resolve/index answer names, by kind: a backing index stands for its data stream, as an indexing
    // pipeline writing to the name writes to the data stream; an alias, by name, with what it points at among the
    // data streams and indices (what is dropped to empty it).
    private ResolvedNames resolvedNames(final JsonNode root) {
        final List<String> dataStreams = new ArrayList<>();
        final List<String> indices = new ArrayList<>();
        final List<String> aliases = new ArrayList<>();
        root.path("data_streams").forEach(dataStream -> addIfNamed(dataStreams, dataStream.path("name")));
        for (final JsonNode index : root.path("indices")) {
            final String dataStream = stringOrNull(index.path("data_stream"));
            if (dataStream != null) {
                addIfAbsent(dataStreams, dataStream);
            } else {
                addIfNamed(indices, index.path("name"));
            }
        }
        final List<String> aliasTargets = new ArrayList<>();
        for (final JsonNode alias : root.path("aliases")) {
            addIfNamed(aliases, alias.path("name"));
            alias.path("data_streams").forEach(dataStream -> addIfNamed(dataStreams, dataStream));
            alias.path("indices").forEach(target -> addIfNamed(aliasTargets, target));
        }
        aliasTargets.removeIf(target -> dataStreams.contains(target) || indices.contains(target));
        return new ResolvedNames(dataStreams, indices, aliases, aliasTargets);
    }

    // Creation dates of the concrete indices the index name stands for. Empty if they cannot be read, in
    // which case the newest is picked by name.
    private Map<String, Long> readCreationDates(final String indexName, final ElasticGet elasticGet)
            throws IOException {
        final ElasticGetResponse response = elasticGet.get(
                "/" + encode(indexName) + "/_settings/index.creation_date");
        if (!response.isSuccess()) {
            LOGGER.debug("Unable to read index creation dates for '{}', HTTP {}",
                    indexName, response.statusCode());
            return Map.of();
        }

        final Map<String, Long> creationDates = new HashMap<>();
        try {
            final JsonNode root = JsonUtil.getMapper().readTree(response.body());
            root.properties().forEach(entry -> {
                final OptionalLong creationDate = toLong(
                        entry.getValue().path("settings").path("index").path("creation_date"));
                if (creationDate.isPresent()) {
                    creationDates.put(entry.getKey(), creationDate.getAsLong());
                }
            });
        } catch (final JacksonException e) {
            LOGGER.debug("Unable to parse index creation dates for '{}': {}", indexName, e.getMessage());
            return Map.of();
        }
        return creationDates;
    }

    // The newest candidate by creation date, a data stream dated by its newest backing index. By name
    // order instead if any candidate has no date.
    private String newest(final Map<String, List<String>> candidates, final Map<String, Long> creationDates) {
        final Map<String, Long> candidateDates = new HashMap<>();
        candidates.forEach((name, indices) -> indices.stream()
                .map(creationDates::get)
                .filter(Objects::nonNull)
                .max(Long::compare)
                .ifPresent(date -> candidateDates.put(name, date)));

        final Comparator<String> byName = Comparator.naturalOrder();
        final Comparator<String> order = candidateDates.size() == candidates.size()
                ? Comparator.<String, Long>comparing(candidateDates::get).thenComparing(byName)
                : byName;
        return candidates.keySet()
                .stream()
                .max(order)
                .orElse(null);
    }

    private IndexTemplate readIndexTemplate(final String templateTarget, final ElasticGet elasticGet)
            throws IOException {
        final ElasticGetResponse response = elasticGet.get("/_index_template");
        if (!response.isSuccess()) {
            return IndexTemplate.failed(statusOf(response), errorMessage(response));
        }

        final List<Template> matching = new ArrayList<>();
        try {
            final JsonNode root = JsonUtil.getMapper().readTree(response.body());
            for (final JsonNode entry : root.path("index_templates")) {
                final String name = stringOrNull(entry.path("name"));
                final JsonNode body = entry.path("index_template");
                final List<String> indexPatterns = strings(body.path("index_patterns"));
                if (name != null
                    && indexPatterns.stream().anyMatch(pattern -> matchesIndexPattern(pattern, templateTarget))) {
                    matching.add(new Template(name, indexPatterns, toLong(body.path("priority")).orElse(0), body));
                }
            }
        } catch (final JacksonException e) {
            return IndexTemplate.failed(Status.ERROR, unreadableMessage("_index_template", e));
        }

        if (matching.isEmpty()) {
            return IndexTemplate.failed(
                    Status.NOT_FOUND,
                    LogUtil.message("No index template matches '{}'", templateTarget));
        }

        // Elasticsearch refuses two overlapping templates of the same priority, so the name only breaks a
        // tie it would not allow, to keep the answer stable
        matching.sort(Comparator.comparingLong(Template::priority)
                .reversed()
                .thenComparing(Template::name));
        final Template applied = matching.getFirst();
        final List<OverlappingTemplate> overlapping = matching.subList(1, matching.size())
                .stream()
                .map(template -> new OverlappingTemplate(
                        template.name(),
                        template.indexPatterns(),
                        template.priority()))
                .toList();

        return new IndexTemplate(
                Status.OK,
                applied.name(),
                toJson(applied.body()),
                overlapping,
                null);
    }

    private List<ComponentTemplate> readComponentTemplates(final String indexTemplateBody,
                                                           final ElasticGet elasticGet) throws IOException {
        final List<String> names = strings(JsonUtil.getMapper().readTree(indexTemplateBody).path("composed_of"));
        final List<ComponentTemplate> componentTemplates = new ArrayList<>(names.size());
        for (final String name : names) {
            componentTemplates.add(readComponentTemplate(name, elasticGet));
        }
        return componentTemplates;
    }

    // One call per name, as the API takes a single name or a wildcard, not a list
    private ComponentTemplate readComponentTemplate(final String name, final ElasticGet elasticGet)
            throws IOException {
        final ElasticGetResponse response = elasticGet.get("/_component_template/" + encode(name));
        if (!response.isSuccess()) {
            return new ComponentTemplate(name, statusOf(response), null, errorMessage(response));
        }

        try {
            final JsonNode root = JsonUtil.getMapper().readTree(response.body());
            for (final JsonNode entry : root.path("component_templates")) {
                if (name.equals(stringOrNull(entry.path("name")))) {
                    return new ComponentTemplate(name, Status.OK, toJson(entry.path("component_template")), null);
                }
            }
        } catch (final JacksonException e) {
            return new ComponentTemplate(name, Status.ERROR, null, unreadableMessage("_component_template", e));
        }
        return new ComponentTemplate(
                name,
                Status.NOT_FOUND,
                null,
                LogUtil.message("Component template '{}' was not found", name));
    }

    private static Status statusOf(final ElasticGetResponse response) {
        return switch (response.statusCode()) {
            case HTTP_FORBIDDEN -> Status.FORBIDDEN;
            case HTTP_NOT_FOUND -> Status.NOT_FOUND;
            default -> Status.ERROR;
        };
    }

    // Elasticsearch's own answer that nothing has the name. A 404 alone may come from something in front of the
    // cluster, such as a reverse proxy, and says nothing of what the cluster holds.
    private static boolean isIndexNotFound(final ElasticGetResponse response) {
        if (response.statusCode() != HTTP_NOT_FOUND || NullSafe.isBlankString(response.body())) {
            return false;
        }
        try {
            final JsonNode error = JsonUtil.getMapper().readTree(response.body()).path("error");
            return INDEX_NOT_FOUND_EXCEPTION.equals(stringOrNull(error.path("type")));
        } catch (final JacksonException e) {
            LOGGER.debug("HTTP 404 body is not JSON: {}", e.getMessage());
            return false;
        }
    }

    // Why a _resolve/index request failed: a 404 that isn't Elasticsearch's index-not-found answer is said as such
    private static String resolveFailureMessage(final ElasticGetResponse response) {
        if (response.statusCode() == HTTP_NOT_FOUND) {
            return LogUtil.message("The cluster answered HTTP {}, but not with Elasticsearch's index-not-found "
                                   + "answer, so what the name stands for isn't known: {}",
                    response.statusCode(), errorMessage(response));
        }
        return errorMessage(response);
    }

    // Elasticsearch's own reason, whole, as for want of privileges it names the privilege
    private static String errorMessage(final ElasticGetResponse response) {
        final String body = response.body();
        if (NullSafe.isNonBlankString(body)) {
            try {
                final JsonNode error = JsonUtil.getMapper().readTree(body).path("error");
                if (error.isString()) {
                    return error.asString();
                }
                final String reason = stringOrNull(error.path("reason"));
                if (reason != null) {
                    return reason;
                }
            } catch (final JacksonException e) {
                LOGGER.debug("Elasticsearch error body is not JSON: {}", e.getMessage());
            }
            return body;
        }
        return LogUtil.message("Elasticsearch returned HTTP {}", response.statusCode());
    }

    private static String unreadableMessage(final String api, final JacksonException e) {
        return LogUtil.message("Unable to read the {} response from Elasticsearch: {}", api, e.getOriginalMessage());
    }

    private static String toJson(final JsonNode node) {
        return JsonUtil.getNoIndentMapper().writeValueAsString(node);
    }

    // Index, alias, data stream and template names are all safe in a path once encoded, and '*' is left
    // as it is, so a wildcard stays a wildcard
    private static String encode(final String pathPart) {
        return URLEncoder.encode(pathPart, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String stringOrNull(final JsonNode node) {
        return node.isString()
                ? node.asString()
                : null;
    }

    private static List<String> strings(final JsonNode array) {
        final List<String> strings = new ArrayList<>();
        array.forEach(node -> addIfNamed(strings, node));
        return strings;
    }

    private static void addIfNamed(final List<String> names, final JsonNode node) {
        final String name = stringOrNull(node);
        if (name != null) {
            addIfAbsent(names, name);
        }
    }

    private static void addIfAbsent(final List<String> names, final String name) {
        if (!names.contains(name)) {
            names.add(name);
        }
    }

    private static boolean isBackingIndexOf(final Map<String, List<String>> candidates, final String index) {
        return candidates.entrySet()
                .stream()
                .anyMatch(entry -> !entry.getKey().equals(index) && entry.getValue().contains(index));
    }

    // Elasticsearch gives numbers such as creation_date as strings
    private static OptionalLong toLong(final JsonNode node) {
        if (node.isNumber()) {
            return OptionalLong.of(node.asLong());
        } else if (node.isString()) {
            try {
                return OptionalLong.of(Long.parseLong(node.asString().trim()));
            } catch (final NumberFormatException e) {
                return OptionalLong.empty();
            }
        }
        return OptionalLong.empty();
    }

    private record Resolved(String name, String message) {

    }

    // aliasTargets: what an alias points at that the answer doesn't otherwise say is a data stream or an index.
    private record ResolvedNames(List<String> dataStreams,
                                 List<String> indices,
                                 List<String> aliases,
                                 List<String> aliasTargets) {

        boolean isEmpty() {
            return dataStreams.isEmpty() && indices.isEmpty() && aliases.isEmpty();
        }
    }

    private record Template(String name, List<String> indexPatterns, long priority, JsonNode body) {

    }
}
