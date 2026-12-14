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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.sample.KindValues;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.sample.ToolJson;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/// Groups records no event type recognises by their kind of event (decided by the user, 2026-12-14): by the values of
/// their kind fields (`Operation=Set-Mailbox`), not by every field they have, so records of one kind with different
/// optional fields are one group. The kind fields are the build's known ones (the survey's, and those the catalogue's
/// event types are recognised by), else those [Shapes] takes by their names; a record with no kind value is grouped
/// by its fields, as before.
///
/// Each group says the fields its records always have, beyond those every record has (said once, apart), and those
/// they sometimes have, with how many have each.
///
/// A group's key ([Group#key]) is what the catch-all's `caught` keeps ([Catalogue.CatchAll]): a kind key
/// (`Operation=Set-Mailbox`, its pairs sorted, `, ` between them), or for a record with no kind value its fields'
/// signature ([Shapes]), its fields digested past [#LONGEST_KEY] characters so a wide record's aren't kept whole.
public final class KindGroups {

    /// The most of a list of fields said before the rest are counted (`and 12 others`).
    public static final int FIELDS_SHOWN = 10;
    /// The longest key kept whole: a longer field signature is cut and digested.
    public static final int LONGEST_KEY = 200;

    // The kept start of a digested signature.
    private static final int DIGESTED_HEAD = 120;
    // A message field's content after a structured record's own signature (`> message: json:...`).
    private static final String MESSAGE_PART = " > ";
    // The pairs of a kind key, each starting `name=`.
    private static final Pattern PAIRS = Pattern.compile(", (?=[^,=\\s]+=)");
    private static final Pattern PAIR = Pattern.compile("[^,=\\s]+=.*");

    private KindGroups() {
        // Static only.
    }

    /// Groups records by their kind.
    ///
    /// @param texts      The records' texts.
    /// @param views      The records' fields, flattened, as the check reads them.
    /// @param kindFields The build's known kind fields, as the records spell them (none to take them by name).
    /// @return The fields every record has, and the groups, the most records first (in the order first met when as
    /// many).
    public static Grouped of(final List<String> texts,
                             final List<Map<String, Object>> views,
                             final Collection<String> kindFields) {
        if (views.isEmpty()) {
            return new Grouped(List.of(), List.of());
        }
        final RecordSplitter.Chunk chunk = new RecordSplitter.Chunk(SampleProfiler.JSON_LINES, texts, views, null,
                null, List.of());
        final Shapes signer = new Shapes();
        if (kindFields != null && !kindFields.isEmpty()) {
            signer.useKindFields(List.copyOf(kindFields));
        }
        final Map<String, List<Integer>> byKey = new LinkedHashMap<>();
        final Map<String, Boolean> byKind = new LinkedHashMap<>();
        for (int n = 0; n < views.size(); n++) {
            final String signature = signer.signature(chunk, n);
            final String kind = kindKey(signature);
            final String key = kind == null
                    ? fieldsKey(signature)
                    : kind;
            byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(n);
            byKind.put(key, kind != null);
        }
        final List<String> common = commonFields(views);
        final List<Group> groups = new ArrayList<>();
        byKey.forEach((key, members) -> groups.add(group(key, byKind.get(key), members, views, common)));
        groups.sort(Comparator.comparingInt((Group group) -> group.members().size()).reversed());
        return new Grouped(common, groups);
    }

    /// The kind of one record, as [#of] groups it: its kind key.
    ///
    /// @param record     The record's fields, flattened.
    /// @param kindFields The build's known kind fields (none to take them by name).
    /// @return Its kind key, or null where it has no kind value.
    public static String kindKeyOf(final Map<String, Object> record, final Collection<String> kindFields) {
        final Group group = of(List.of(ToolJson.dumps(record)), List.of(record), kindFields).groups().getFirst();
        return group.byKind()
                ? group.key()
                : null;
    }

    /// The kind key of a record's signature ([Shapes]): its kind pairs, and those of the structured data a message
    /// field holds (each named by the field and the key: `event.logger_name=x`), sorted, `, ` between them.
    ///
    /// @param signature A structured record's signature.
    /// @return Its kind key, or null where it has no kind pair (or isn't structured).
    public static String kindKey(final String signature) {
        final List<String> pairs = new ArrayList<>();
        pairsOf(signature, "", pairs);
        if (pairs.isEmpty()) {
            return null;
        }
        final List<String> sorted = new ArrayList<>(new LinkedHashSet<>(pairs));
        sorted.sort(ToolText::compare);
        return String.join(", ", sorted);
    }

    /// Whether a key the catch-all kept covers a key found now: the same key, or kind keys where the kept key's pairs
    /// hold all of the key now's (decided by the user 2026-12-15). So a kept key covers a coarser key now (a kind
    /// field taken away from the build's), never a finer one: a kept `Workload=Exchange` doesn't cover
    /// `Operation=New-InboxRule, Workload=Exchange`, whose Operation value the user wasn't asked about. A kind field
    /// added to the build's gives the keys now an extra pair, so their kinds are asked again, once. Signatures of
    /// fields cover only themselves.
    ///
    /// @param kept A key the catch-all kept.
    /// @param now  A key found now.
    /// @return True if the kept key covers the key now.
    public static boolean covers(final String kept, final String now) {
        if (kept.equals(now)) {
            return true;
        }
        final List<String> keptPairs = pairs(kept);
        final List<String> nowPairs = pairs(now);
        return !keptPairs.isEmpty() && !nowPairs.isEmpty() && keptPairs.containsAll(nowPairs);
    }

    /// A list of fields said, at most [#FIELDS_SHOWN] of them, the rest counted: `a, b, c and 12 others`.
    ///
    /// @param fields The fields.
    /// @return Them said.
    public static String listed(final List<String> fields) {
        if (fields.size() <= FIELDS_SHOWN) {
            return String.join(", ", fields);
        }
        return String.join(", ", fields.subList(0, FIELDS_SHOWN)) + " and " + (fields.size() - FIELDS_SHOWN)
               + " others";
    }

    /// Fields with how many records have each, said as [#listed(List)] says them: `ClientIP (3), Folder (1)`.
    ///
    /// @param counts The fields and their records, in order.
    /// @return Them said.
    public static String counted(final Map<String, Integer> counts) {
        return listed(counts.entrySet().stream()
                .map(entry -> entry.getKey() + " (" + entry.getValue() + ")")
                .toList());
    }

    // A kind key's pairs, or none where it isn't one.
    private static List<String> pairs(final String key) {
        if (key.startsWith("fields:") || key.startsWith("json:") || key.startsWith("row:")
            || key.startsWith("text:") || key.startsWith("cef:") || key.startsWith("kv:")) {
            return List.of();
        }
        final List<String> out = List.of(PAIRS.split(key));
        return out.stream().allMatch(pair -> PAIR.matcher(pair).matches())
                ? out
                : List.of();
    }

    // The kind pairs of a signature and of what its message field holds, named under the prefix.
    private static void pairsOf(final String signature, final String prefix, final List<String> into) {
        if (!(signature.startsWith("fields:") || signature.startsWith("json:") || signature.startsWith("kv:"))) {
            return;
        }
        final String naming = KindValues.namingPart(signature);
        if (naming != null) {
            for (final String pair : naming.split(", ")) {
                final int eq = pair.indexOf('=');
                if (eq > 0) {
                    into.add(prefix + pair);
                }
            }
        }
        if (signature.startsWith("kv:")) {
            return;
        }
        final int message = signature.indexOf(MESSAGE_PART);
        if (message < 0) {
            return;
        }
        final String held = signature.substring(message + MESSAGE_PART.length());
        final int colon = held.indexOf(": ");
        if (colon > 0) {
            pairsOf(held.substring(colon + 2), prefix + held.substring(0, colon) + ".", into);
        }
    }

    // A record with no kind value is grouped by its signature, its fields digested when long (what its message field
    // holds kept as it is).
    private static String fieldsKey(final String signature) {
        final int message = signature.indexOf(MESSAGE_PART);
        final String fields = message < 0
                ? signature
                : signature.substring(0, message);
        if (ToolText.len(fields) <= LONGEST_KEY) {
            return signature;
        }
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(fields.getBytes(StandardCharsets.UTF_8));
            return fields.substring(0, DIGESTED_HEAD) + "...#" + HexFormat.of().formatHex(digest, 0, 8) + (message < 0
                    ? ""
                    : signature.substring(message));
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // The fields every record has, in name order.
    private static List<String> commonFields(final List<Map<String, Object>> views) {
        final Set<String> common = new LinkedHashSet<>(views.getFirst().keySet());
        views.forEach(view -> common.retainAll(view.keySet()));
        final List<String> out = new ArrayList<>(common);
        out.sort(ToolText::compare);
        return out;
    }

    private static Group group(final String key,
                               final boolean byKind,
                               final List<Integer> members,
                               final List<Map<String, Object>> views,
                               final List<String> common) {
        // The kind fields the key names are said by it.
        final Set<String> named = new LinkedHashSet<>();
        if (byKind) {
            pairs(key).forEach(pair -> named.add(pair.substring(0, pair.indexOf('='))));
        }
        final Map<String, Integer> counts = new TreeMap<>(ToolText::compare);
        for (final int member : members) {
            views.get(member).keySet().stream()
                    .filter(field -> !common.contains(field) && !named.contains(field))
                    .forEach(field -> counts.merge(field, 1, Integer::sum));
        }
        final List<String> always = new ArrayList<>();
        final List<Map.Entry<String, Integer>> sometimes = new ArrayList<>();
        counts.forEach((field, records) -> {
            if (records == members.size()) {
                always.add(field);
            } else {
                sometimes.add(Map.entry(field, records));
            }
        });
        // The commonest first, then by name.
        sometimes.sort(Map.Entry.<String, Integer>comparingByValue().reversed());
        final Map<String, Integer> sometimesOrdered = new LinkedHashMap<>();
        sometimes.forEach(entry -> sometimesOrdered.put(entry.getKey(), entry.getValue()));
        return new Group(key, byKind, List.copyOf(members), always, sometimesOrdered);
    }


    // --------------------------------------------------------------------------------


    /// Records grouped by kind.
    ///
    /// @param common The fields every record has, in name order.
    /// @param groups The groups, the most records first.
    public record Grouped(List<String> common, List<Group> groups) {

        /// Copies the lists.
        public Grouped {
            common = List.copyOf(common);
            groups = List.copyOf(groups);
        }
    }


    // --------------------------------------------------------------------------------


    /// One group of records.
    ///
    /// @param key       Its key: its kind key, or its fields' signature where its records have no kind value.
    /// @param byKind    True if grouped by kind value; false by fields.
    /// @param members   Its records' indexes, in order.
    /// @param always    The fields each of its records has, beyond those every record has, in name order.
    /// @param sometimes The fields some of its records have, with how many, the commonest first.
    public record Group(String key,
                        boolean byKind,
                        List<Integer> members,
                        List<String> always,
                        Map<String, Integer> sometimes) {

        /// Copies the lists.
        public Group {
            members = List.copyOf(members);
            always = List.copyOf(always);
            sometimes = Collections.unmodifiableMap(new LinkedHashMap<>(sometimes));
        }
    }
}
