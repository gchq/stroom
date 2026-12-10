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

import stroom.ai.impl.tools.FeedDocNames;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.List;

/// The feed a build's own shared documents are named for ([FeedDocNames]): its source notes, the reference documents
/// kept beside them and the user's example index template. Never the free text a tool was given, nor the build's
/// name (decided by the user, 2026-12-01).
final class BuildDocFeed {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(BuildDocFeed.class);

    private BuildDocFeed() {
        // Static only.
    }

    /// @param plan  The build plan.
    /// @param build The build.
    /// @return The first feed the build is for ([BuildPlan#buildFeeds]), else the first it reads
    /// ([BuildPlan#inputFeeds]: its own feed, for a new source); empty text when it has none yet.
    static String of(final BuildPlan plan, final String build) {
        if (plan == null || NullSafe.isBlankString(build)) {
            return "";
        }
        try {
            final List<String> named = plan.buildFeeds(build);
            final List<String> feeds = named.isEmpty()
                    ? plan.inputFeeds(build)
                    : named;
            return feeds.isEmpty()
                    ? ""
                    : NullSafe.string(feeds.getFirst());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No feed read for the documents of build {}: {}", build,
                    e.getMessage()), e);
            return "";
        }
    }
}
