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

import stroom.ai.impl.tools.sample.StroomInput;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/// One sentinel per build for each field separator (decided by the user 2026-12-02): the pipeline's one reader
/// (a FindReplaceFilter before the parser) writes the same sentinel for every stream, so every tool reads the build's
/// samples with it ([StroomInput#within]). The first chosen for the build is recorded
/// ([BuildRecords#SEPARATOR_SENTINELS]) by profile_sample, survey_feed and build_data_splitter; a later sample whose
/// values hold it is warned of ([StroomInput#sentinelsInValues]), never read with another.
final class SeparatorSentinels {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SeparatorSentinels.class);

    private SeparatorSentinels() {
        // Static only.
    }

    /// @param named   The build a call names, or null.
    /// @param current The build the session is on, if any.
    /// @return The build the call's samples are read for: the one named, else the session's; null for neither.
    static String buildOf(final String named, final Optional<String> current) {
        return NullSafe.isNonBlankString(named)
                ? named
                : current.orElse(null);
    }

    /// Does work reading with the sentinels the build recorded; any chosen in it are not recorded.
    ///
    /// @param records The build records, or null (none: the work is done as it is).
    /// @param build   The build, or null (the work is done as it is).
    /// @param work    The work.
    /// @param <T>     The type of the result.
    /// @return The work's result.
    static <T> T reading(final Provider<BuildRecords> records, final String build, final Supplier<T> work) {
        if (records == null || NullSafe.isBlankString(build)) {
            return work.get();
        }
        return StroomInput.within(new StroomInput.Sentinels(recorded(records, build)), work);
    }

    /// Does work reading with the sentinels the build recorded, and records those first chosen in it: chosen across
    /// all the texts given first, so a first choice is one none of them holds.
    ///
    /// @param records The build records, or null (none: the work is done as it is).
    /// @param build   The build, or null (the work is done as it is).
    /// @param feeds   The feeds the texts are of; none for sample text given as such.
    /// @param texts   The texts the work reads, as far as they are known before it.
    /// @param work    The work.
    /// @param <T>     The type of the result.
    /// @return The work's result.
    static <T> T recording(final Provider<BuildRecords> records,
                           final String build,
                           final List<String> feeds,
                           final List<String> texts,
                           final Supplier<T> work) {
        if (records == null || NullSafe.isBlankString(build)) {
            return work.get();
        }
        final StroomInput.Sentinels sentinels = new StroomInput.Sentinels(recorded(records, build));
        final T result = StroomInput.within(sentinels, () -> {
            if (!texts.isEmpty()) {
                StroomInput.separators(texts);
            }
            return work.get();
        });
        final Map<Integer, Integer> chosen = sentinels.chosen();
        if (!chosen.isEmpty()) {
            final List<String> keys = feeds.isEmpty()
                    ? List.of(BuildRecords.SAMPLE_TEXT)
                    : feeds;
            try {
                keys.forEach(feed -> records.get().rememberSeparatorSentinels(build, feed, chosen));
            } catch (final RuntimeException e) {
                // Advice: the work's result stands; a later call chooses again.
                LOGGER.debug(() -> LogUtil.message("The sentinels chosen for build {} weren't recorded: {}", build,
                        e.getMessage()), e);
            }
        }
        return result;
    }

    // The sentinels the build recorded; none when its record can't be read.
    private static Map<Integer, Integer> recorded(final Provider<BuildRecords> records, final String build) {
        try {
            return records.get().separatorSentinels(build);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The sentinels of build {} weren't read: {}", build, e.getMessage()),
                    e);
            return Map.of();
        }
    }
}
