/*
 * Copyright 2016-2026 Crown Copyright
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

package stroom.index.lucene;

import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.query.Query;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Scores texts for relevance to a query by asking a chat model.
///
/// The model is asked for a JSON array of `{"id": n, "score": x}`, one item per text. Each score is
/// matched to its text by `id`, never by its place in the reply. A reply that is not valid JSON is
/// scanned for the id and score pairs it does hold, so one broken character does not lose the rest.
/// Texts the model did not score are asked about once more, in halves when there are more than
/// [#RETRY_SPLIT_SIZE]. If some are still not scored, a [PartialRerankException] carries the scores
/// that were found.
public class AiAdvancedReranker implements ContentAggregator {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AiAdvancedReranker.class);
    private static final JsonMapper MAPPER = JsonUtil.getNoIndentMapper();

    /// A retry with more texts than this is split into two calls, as a long reply is more likely
    /// to be broken.
    static final int RETRY_SPLIT_SIZE = 10;

    private static final String NUMBER = "(-?\\d+(?:\\.\\d+)?(?:[eE][-+]?\\d+)?)";
    // An id and score pair, in either order, with or without quotes around the numbers.
    private static final Pattern ID_THEN_SCORE = Pattern.compile(
            "\"id\"\\s*:\\s*\"?(\\d+)\"?\\s*,\\s*\"score\"\\s*:\\s*\"?" + NUMBER + "\"?");
    private static final Pattern SCORE_THEN_ID = Pattern.compile(
            "\"score\"\\s*:\\s*\"?" + NUMBER + "\"?\\s*,\\s*\"id\"\\s*:\\s*\"?(\\d+)\"?");

    private static final String OUT_OF_RANGE_PROBLEM = "the reply had scores outside 0 to 1";

    private final ChatModel scoringModel;
    private final double minScore;

    /// @param scoringModel The model that scores the texts.
    /// @param minScore     The lowest score a text can have and still be returned, as the other
    ///                     rerankers do with the field's rerank score minimum.
    public AiAdvancedReranker(final ChatModel scoringModel,
                              final double minScore) {
        this.scoringModel = scoringModel;
        this.minScore = minScore;
    }

    /// Scores every distinct text against the first query.
    ///
    /// @return The texts the model scored at or above the minimum score, in the order given, each
    /// with its score in its metadata.
    /// @throws PartialRerankException If some texts are still not scored after the retry.
    @Override
    public List<Content> aggregate(final Map<Query, Collection<List<Content>>> queryToContents) {
        // queryToContents maps each Query to a Collection of result lists from different retrievers
        final List<Content> candidates = queryToContents.values().stream()
                .flatMap(Collection::stream)
                .flatMap(List::stream)
                .distinct()
                .toList();
        if (candidates.isEmpty()) {
            return Collections.emptyList();
        }
        final Query query = queryToContents.keySet().iterator().next();

        // Scores by the candidate's position.
        final Map<Integer, Double> scores = new LinkedHashMap<>();
        final CallOutcome firstCall = score(query, candidates, allPositions(candidates.size()), scores);
        String firstProblem = firstCall.problem();

        List<Integer> missing = missingPositions(candidates.size(), scores);
        // Only a reply that could not be read in full is retried. A call that failed, such as one
        // that timed out or was refused, would most likely fail again, and costs as long each time.
        // A reply with scores outside 0 to 1 shows the model uses another scale, so none of its scores
        // are used and it is not retried either, as the retry would use that scale too.
        if (!missing.isEmpty() && !firstCall.callFailed() && !firstCall.wrongScale()) {
            final int missingCount = missing.size();
            LOGGER.debug("Retrying {} texts the rerank model did not score", missingCount);
            for (final List<Integer> part : split(missing)) {
                final CallOutcome retry = score(query, candidates, part, scores);
                if (firstProblem == null) {
                    firstProblem = retry.problem();
                } else if (retry.wrongScale()) {
                    // Say so even when the first call had another problem, as it is why the retry stopped.
                    firstProblem = firstProblem + ", and the retry: " + retry.problem();
                }
                if (retry.callFailed() || retry.wrongScale()) {
                    break;
                }
            }
            missing = missingPositions(candidates.size(), scores);
        }

        final List<Content> result = new ArrayList<>(scores.size());
        for (int position = 0; position < candidates.size(); position++) {
            final Double score = scores.get(position);
            if (score != null && score >= minScore) {
                final Content candidate = candidates.get(position);
                result.add(Content.from(candidate.textSegment(), Map.of(ContentMetadata.RERANKED_SCORE, score)));
            }
        }

        if (!missing.isEmpty()) {
            final String reason = firstProblem != null
                    ? firstProblem
                    : "the reply had no score for them";
            throw new PartialRerankException(
                    "The rerank model did not score " + missing.size() + " of " + candidates.size()
                    + " texts: " + reason,
                    result,
                    missing.stream().map(candidates::get).toList());
        }
        return result;
    }

    /// Asks the model to score the candidates at the given positions, and adds each score it gives
    /// to the map, by position. A score already in the map is kept.
    ///
    /// @return Whether the call failed, and what went wrong if the call failed or its reply was not
    /// valid JSON.
    private CallOutcome score(final Query query,
                         final List<Content> candidates,
                         final List<Integer> positions,
                         final Map<Integer, Double> scores) {
        final String prompt = writeJsonPrompt(query, candidates, positions);
        LOGGER.debug("rerank prompt = {}", prompt);
        final String response;
        try {
            response = scoringModel.chat(prompt);
        } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
            throw e;
        } catch (final RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            LOGGER.debug(() -> LogUtil.message("Rerank model call failed: {}", e.getMessage()), e);
            return new CallOutcome(true, false, "the call to the model failed: " + e.getMessage());
        }
        LOGGER.debug("rerank response = {}", response);

        final ParsedReply reply = readReply(response);
        // Ids in the prompt count from 1 within this call.
        reply.scores().forEach((id, score) -> {
            if (id >= 1 && id <= positions.size()) {
                scores.putIfAbsent(positions.get(id - 1), score);
            }
        });
        return new CallOutcome(false, reply.wrongScale(), reply.problem());
    }

    private String writeJsonPrompt(final Query query,
                                   final List<Content> candidates,
                                   final List<Integer> positions) {
        final ObjectNode root = MAPPER.createObjectNode();
        root.put("task", "relevance_scoring");
        root.put("instructions", "Score each document for relevance to the query. " +
                                 "Use the full 0.0–1.0 range — do not cluster scores. " +
                                 "Give every document id exactly once. " +
                                 "Respond ONLY with a JSON array, no preamble or markdown fences.");

        final ArrayNode outputFormat = root.putArray("output_format");
        final ObjectNode example = outputFormat.addObject();
        example.put("id", 1);
        example.put("score", 0.92);

        root.put("query", query.text());

        final ArrayNode documents = root.putArray("documents");
        for (int i = 0; i < positions.size(); i++) {
            final ObjectNode doc = documents.addObject();
            doc.put("id", i + 1);
            doc.put("text", candidates.get(positions.get(i)).textSegment().text());
        }

        try {
            return MAPPER.writeValueAsString(root);
        } catch (final JacksonException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
    }

    /// Reads the id and score pairs from a reply. The reply is read as JSON first: a bare array, or
    /// an object holding one, either of which may be in a markdown fence. If it is not valid JSON, it
    /// is scanned for the pairs it holds.
    ///
    /// A pair is left out if its score is not a number, or is outside 0 to 1, as the model has then
    /// used some other scale and its scores cannot be compared with the minimum. The first pair for an
    /// id wins. A reply that is not valid JSON is scanned from its first `[`.
    ///
    /// @param response The model's reply.
    /// @return The scores read, by the id given in the prompt, and what went wrong reading them.
    static ParsedReply readReply(final String response) {
        final Map<Integer, Double> scores = new LinkedHashMap<>();
        if (response == null || response.isBlank()) {
            return new ParsedReply(scores, "the reply was empty", false);
        }
        final String text = stripFence(response.trim());
        try {
            final JsonNode root = MAPPER.readTree(text);
            final JsonNode items = findArray(root);
            boolean outOfRange = false;
            if (items != null) {
                for (final JsonNode item : items) {
                    if (item.isObject()
                        && !addScore(scores, toNumber(item.get("id")), toNumber(item.get("score")))) {
                        outOfRange = true;
                    }
                }
            }
            if (outOfRange) {
                return wrongScale(OUT_OF_RANGE_PROBLEM);
            }
            return new ParsedReply(scores, null, false);
        } catch (final JacksonException e) {
            LOGGER.debug(() -> LogUtil.message("Rerank reply is not valid JSON, so scanning it: {}",
                    e.getOriginalMessage()));
            // Scan from the start of the array, so text before it, such as the example from the
            // prompt, is not taken as a score.
            final int arrayStart = text.indexOf('[');
            final String scanned = arrayStart == -1
                    ? text
                    : text.substring(arrayStart);
            final boolean idThenScoreInRange = scan(ID_THEN_SCORE, scanned, 1, 2, scores);
            final boolean scoreThenIdInRange = scan(SCORE_THEN_ID, scanned, 2, 1, scores);
            if (!idThenScoreInRange || !scoreThenIdInRange) {
                return wrongScale("the reply could not be read and " + OUT_OF_RANGE_PROBLEM + ": "
                                  + e.getOriginalMessage());
            }
            return new ParsedReply(scores, "the reply could not be read: " + e.getOriginalMessage(), false);
        }
    }

    /// A score outside 0 to 1 shows the model used another scale, so none of the reply's scores can be
    /// compared with the minimum, not even those that happen to be inside 0 to 1.
    ///
    /// @return A reply with no scores.
    private static ParsedReply wrongScale(final String problem) {
        return new ParsedReply(new LinkedHashMap<>(), problem, true);
    }

    private static String stripFence(final String text) {
        if (text.startsWith("```")) {
            final int firstLineEnd = text.indexOf('\n');
            final int lastFence = text.lastIndexOf("```");
            if (firstLineEnd != -1 && lastFence > firstLineEnd) {
                return text.substring(firstLineEnd + 1, lastFence).trim();
            }
        }
        return text;
    }

    /// @return The node if it is an array, else the first array the object holds with an id and score
    /// item in it, else the object itself as the one item if its id and score are numbers, as a model
    /// may reply that way when asked about one document, else the first array the object holds, else
    /// `null`.
    private static JsonNode findArray(final JsonNode root) {
        if (root == null) {
            return null;
        }
        if (root.isArray()) {
            return root;
        }
        if (root.isObject()) {
            for (final JsonNode value : root) {
                if (value.isArray() && holdsScoreItem(value)) {
                    return value;
                }
            }
            if (isScoreItem(root)) {
                return MAPPER.createArrayNode().add(root);
            }
            for (final JsonNode value : root) {
                if (value.isArray()) {
                    return value;
                }
            }
        }
        return null;
    }

    private static boolean holdsScoreItem(final JsonNode array) {
        for (final JsonNode item : array) {
            if (isScoreItem(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isScoreItem(final JsonNode node) {
        return node.isObject()
               && toNumber(node.get("id")) != null
               && toNumber(node.get("score")) != null;
    }

    private static Double toNumber(final JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isNumber()) {
            return node.asDouble();
        }
        if (node.isString()) {
            return parseNumber(node.asString());
        }
        return null;
    }

    private static Double parseNumber(final String text) {
        try {
            return Double.parseDouble(text.trim());
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    /// @return `false` if any score found was outside 0 to 1.
    private static boolean scan(final Pattern pattern,
                                final String text,
                                final int idGroup,
                                final int scoreGroup,
                                final Map<Integer, Double> scores) {
        boolean allInRange = true;
        final Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            if (!addScore(scores, parseNumber(matcher.group(idGroup)), parseNumber(matcher.group(scoreGroup)))) {
                allInRange = false;
            }
        }
        return allInRange;
    }

    /// Adds the score for an id, unless the pair is not usable.
    ///
    /// @return `false` if the score was left out for being outside 0 to 1, else `true`.
    private static boolean addScore(final Map<Integer, Double> scores,
                                    final Double id,
                                    final Double score) {
        if (id == null || score == null || score.isNaN() || id != Math.rint(id)) {
            return true;
        }
        if (score < 0.0 || score > 1.0) {
            return false;
        }
        scores.putIfAbsent(id.intValue(), score);
        return true;
    }

    private static List<Integer> allPositions(final int size) {
        final List<Integer> positions = new ArrayList<>(size);
        for (int position = 0; position < size; position++) {
            positions.add(position);
        }
        return positions;
    }

    private static List<Integer> missingPositions(final int size,
                                                  final Map<Integer, Double> scores) {
        final List<Integer> missing = new ArrayList<>();
        for (int position = 0; position < size; position++) {
            if (!scores.containsKey(position)) {
                missing.add(position);
            }
        }
        return missing;
    }

    private static List<List<Integer>> split(final List<Integer> positions) {
        if (positions.size() <= RETRY_SPLIT_SIZE) {
            return List.of(positions);
        }
        final int half = positions.size() / 2;
        return List.of(positions.subList(0, half), positions.subList(half, positions.size()));
    }

    /// The scores read from a reply, by the id given in the prompt, and what went wrong reading it.
    ///
    /// @param scores     The score for each id.
    /// @param problem    What went wrong reading the reply, or `null` if it was read in full.
    /// @param wrongScale `true` if the reply had scores outside 0 to 1, which were left out.
    record ParsedReply(Map<Integer, Double> scores,
                       String problem,
                       boolean wrongScale) {

    }

    /// What came of one call to the model.
    ///
    /// @param callFailed `true` if the call itself failed, so there was no reply.
    /// @param wrongScale `true` if the reply had scores outside 0 to 1, which were left out.
    /// @param problem    What went wrong, or `null` if the reply was read in full.
    private record CallOutcome(boolean callFailed,
                               boolean wrongScale,
                               String problem) {

    }
}
