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

import stroom.meta.api.StandardHeaderArguments;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// The stream meta headers a sender set on the sample streams' parts (what `stroom:meta('Key')` reads), as candidates
/// for EventSource's values (decided by the user 2026-12-11): each header with its values and how many parts carry
/// each. Stroom's own receipt headers are skipped, named from Stroom's own constants ([StandardHeaderArguments]),
/// never a hand list of a source's names; the sender's own descriptive headers Stroom also names (System, Environment,
/// Classification, Component) are kept, as their values are the sender's. RemoteHost and RemoteAddress name the
/// sender or a relay, not the device where the events happened, so they are skipped too.
final class EventSourceHeaders {

    /// The headers Stroom (or its proxies) sets itself on receipt or upload, lower case: never a candidate.
    static final Set<String> OWN = Stream.concat(Stream.of(
                    StandardHeaderArguments.GUID,
                    StandardHeaderArguments.COMPRESSION,
                    StandardHeaderArguments.CONTENT_LENGTH,
                    StandardHeaderArguments.CONTENT_ENCODING,
                    StandardHeaderArguments.USER_AGENT,
                    StandardHeaderArguments.REMOTE_ADDRESS,
                    StandardHeaderArguments.REMOTE_HOST,
                    StandardHeaderArguments.RECEIVED_TIME,
                    StandardHeaderArguments.RECEIVED_TIME_HISTORY,
                    StandardHeaderArguments.RECEIVED_PATH,
                    StandardHeaderArguments.EFFECTIVE_TIME,
                    StandardHeaderArguments.REMOTE_DN,
                    StandardHeaderArguments.REMOTE_CERT_EXPIRY,
                    StandardHeaderArguments.REMOTE_FILE,
                    StandardHeaderArguments.RECEIPT_ID,
                    StandardHeaderArguments.RECEIPT_ID_PATH,
                    StandardHeaderArguments.DATA_RECEIPT_RULE,
                    StandardHeaderArguments.SQS_MESSAGE_ID,
                    StandardHeaderArguments.UPLOAD_USER_ID,
                    StandardHeaderArguments.UPLOAD_USERNAME,
                    StandardHeaderArguments.STREAM_SIZE,
                    StandardHeaderArguments.STROOM_STATUS,
                    StandardHeaderArguments.STROOM_ERROR,
                    StandardHeaderArguments.ACCOUNT_ID,
                    StandardHeaderArguments.ACCOUNT_NAME,
                    StandardHeaderArguments.FEED,
                    StandardHeaderArguments.HOST,
                    StandardHeaderArguments.TYPE,
                    StandardHeaderArguments.FORMAT,
                    StandardHeaderArguments.CONTEXT_FORMAT,
                    StandardHeaderArguments.SCHEMA,
                    StandardHeaderArguments.SCHEMA_VERSION,
                    StandardHeaderArguments.ENCODING,
                    StandardHeaderArguments.CONTEXT_ENCODING,
                    StandardHeaderArguments.X_FORWARDED_FOR,
                    // Set by Stroom on upload, spelt as a literal there with no constant (seen in a Haiku eval,
                    // 2026-12-12: offered as the Environment's and the Generator's value).
                    FeedUploads.UPLOADED_BY),
                    StandardHeaderArguments.HEADER_CLONE_EXCLUDE_SET.stream())
            .map(name -> name.toLowerCase(Locale.ROOT))
            .collect(Collectors.toUnmodifiableSet());

    private EventSourceHeaders() {
        // Static only.
    }

    /// @param name A header's name, in any case.
    /// @return True where Stroom sets it itself ([#OWN]): never a candidate for an EventSource value.
    static boolean isOwn(final String name) {
        return name == null || OWN.contains(name.strip().toLowerCase(Locale.ROOT));
    }

    /// The headers the parts carry, Stroom's own left out: each spelt as the first part carrying it spells it (headers
    /// are told apart in any case), with its values, most parts first, and the parts carrying it.
    ///
    /// @param parts Each part's headers, as read (a part carrying none: an empty map).
    /// @return The headers, in the order first seen, and how many parts were read.
    static Headers of(final List<Map<String, String>> parts) {
        final Map<String, String> spelt = new LinkedHashMap<>();
        final Map<String, Map<String, Integer>> values = new LinkedHashMap<>();
        final Map<String, Integer> carried = new LinkedHashMap<>();
        for (final Map<String, String> part : NullSafe.list(parts)) {
            NullSafe.map(part).forEach((name, value) -> {
                if (isOwn(name) || NullSafe.isBlankString(value)) {
                    return;
                }
                final String key = name.strip().toLowerCase(Locale.ROOT);
                spelt.putIfAbsent(key, name.strip());
                values.computeIfAbsent(key, ignored -> new LinkedHashMap<>()).merge(value.strip(), 1, Integer::sum);
                carried.merge(key, 1, Integer::sum);
            });
        }
        final List<Header> headers = new ArrayList<>();
        spelt.forEach((key, name) -> {
            final Map<String, Integer> byCount = new LinkedHashMap<>();
            values.get(key).entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder()))
                    .forEach(entry -> byCount.put(entry.getKey(), entry.getValue()));
            headers.add(new Header(name, byCount, carried.get(key)));
        });
        return new Headers(List.copyOf(headers), NullSafe.list(parts).size());
    }


    // --------------------------------------------------------------------------------


    /// The sample parts' headers.
    ///
    /// @param headers Each header, in the order first seen.
    /// @param parts   How many parts were read.
    record Headers(List<Header> headers, int parts) {

        /// @param name A header's name, in any case.
        /// @return The header, as the parts spell it; empty where no part carries it.
        Optional<Header> named(final String name) {
            return headers.stream()
                    .filter(header -> header.name().equalsIgnoreCase(NullSafe.trim(name)))
                    .findFirst();
        }

        /// @param name A header's name, in any case, or null.
        /// @return These headers without it (e.g. the build's source type field, never an EventSource value:
        /// decided by the user 2026-12-15); these where it is null or no part carries it.
        Headers without(final String name) {
            if (NullSafe.isBlankString(name) || named(name).isEmpty()) {
                return this;
            }
            return new Headers(headers.stream()
                    .filter(header -> !header.name().equalsIgnoreCase(name.strip()))
                    .toList(), parts);
        }

        /// Reads the headers back as [#toJson] gives them, e.g. as kept with the build.
        ///
        /// @param json  The headers, as [#toJson] gives them.
        /// @param parts How many parts were read.
        /// @return The headers; one that can't be read, or one Stroom sets itself ([#isOwn], kept before it was
        /// known as Stroom's), is left out.
        static Headers fromJson(final Object json, final int parts) {
            final List<Header> headers = new ArrayList<>();
            for (final Object each : NullSafe.list(json instanceof final List<?> list
                    ? list
                    : null)) {
                if (!(each instanceof final Map<?, ?> header) || !(header.get("name") instanceof final String name)
                    || name.isBlank() || isOwn(name)) {
                    continue;
                }
                final Map<String, Integer> values = new LinkedHashMap<>();
                if (header.get("values") instanceof final List<?> given) {
                    for (final Object one : given) {
                        if (one instanceof final Map<?, ?> value && value.get("value") != null) {
                            values.put(String.valueOf(value.get("value")), count(value.get("parts")));
                        }
                    }
                }
                headers.add(new Header(name, values, count(header.get("parts"))));
            }
            return new Headers(List.copyOf(headers), parts);
        }

        private static int count(final Object value) {
            return value instanceof final Number number
                    ? number.intValue()
                    : 0;
        }

        /// @return The headers as the draft's result gives them (`meta_headers`): each one's `name`, `values` (each
        /// `value` and `parts`), `parts` carrying it and `of` those read.
        List<Map<String, Object>> toJson() {
            return headers.stream().map(header -> {
                final Map<String, Object> out = new LinkedHashMap<>();
                out.put("name", header.name());
                final List<Map<String, Object>> each = new ArrayList<>();
                header.values().forEach((value, count) -> each.add(Map.of("value", value, "parts", count)));
                out.put("values", each);
                out.put("parts", header.parts());
                out.put("of", parts);
                return out;
            }).toList();
        }
    }


    /// One header.
    ///
    /// @param name   Its name, as the first part carrying it spells it.
    /// @param values Its values, each with how many parts carry it, most first.
    /// @param parts  How many parts carry it.
    record Header(String name, Map<String, Integer> values, int parts) {

    }
}
