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

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/// The name a new Elasticsearch index is given by the field naming convention its plan follows, where the name an
/// agent gave doesn't look like one: the ECS convention's indexes are named `stroom-ecs-<source>-v<n>` (e.g.
/// `stroom-ecs-secretserver-v1`), Stroom's flat names' `stroom-<source>-v<n>`. A name with a trailing `-vN`
/// (a site's own scheme, e.g. `ecs-fortios-v1`) or with variables is left as it is; so is one of any other
/// convention. Otherwise an agent passes the build's name (`azure-audit-v1.0`) and the form offers it.
final class ConventionalIndexNames {

    // Each convention's prefix before the source's words.
    private static final Map<String, String> PREFIXES = Map.of(
            "ecs", "stroom-ecs-",
            "stroom-flat", "stroom-");
    // A version at the end of a name, e.g. -v1.0, _V2, v3.
    private static final Pattern TRAILING_VERSION = Pattern.compile("[-_. ]*v?[0-9]+([._][0-9]+)*$");
    private static final Pattern NOT_WORD = Pattern.compile("[^a-z0-9]+");

    private ConventionalIndexNames() {
        // Static only.
    }

    /// @param indexName  The index name given, e.g. `azure-audit-v1.0`.
    /// @param convention The naming convention the index's plan follows, e.g. `ecs`, or null.
    /// @return The conventional name, its version `v1` (the next free one is worked out from it), and why; empty
    /// where the name is left as it is.
    static Optional<Proposal> proposal(final String indexName, final String convention) {
        final String prefix = convention == null
                ? null
                : PREFIXES.get(convention.strip().toLowerCase(Locale.ROOT));
        if (prefix == null || indexName == null || indexName.isBlank() || indexName.contains("{")
            || IndexVersions.base(indexName) != null) {
            return Optional.empty();
        }
        final String source = source(indexName, prefix);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        final String name = prefix + source + "-v1";
        return Optional.of(new Proposal(name, "'" + indexName.strip() + "' isn't named as the " + convention.strip()
                                              + " convention names indexes (" + prefix + "<source>-v<n>, e.g. '"
                                              + name + "')"));
    }

    // The source's words of a name: lower case, without its version, and without the prefix's own words where it
    // starts with them.
    private static String source(final String indexName, final String prefix) {
        final String unversioned = TRAILING_VERSION.matcher(indexName.strip().toLowerCase(Locale.ROOT)).replaceAll("");
        final List<String> words = Arrays.stream(NOT_WORD.split(unversioned))
                .filter(word -> !word.isEmpty())
                .toList();
        final List<String> prefixWords = Arrays.stream(NOT_WORD.split(prefix)).filter(word -> !word.isEmpty())
                .toList();
        int start = 0;
        while (start < words.size() && start < prefixWords.size() && words.get(start).equals(prefixWords.get(start))) {
            start++;
        }
        return String.join("-", words.subList(start, words.size()));
    }


    // --------------------------------------------------------------------------------


    /// A conventional name proposed.
    ///
    /// @param name The name, at version 1.
    /// @param why  Why it is proposed, said for the user.
    record Proposal(String name, String why) {

    }
}
