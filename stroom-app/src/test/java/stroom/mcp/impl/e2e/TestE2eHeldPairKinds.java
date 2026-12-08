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

import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

/// The kinds of event a source writes as key=value pairs two held levels down, found by the survey and the catalogue
/// without the user naming them, through the REAL tools (a probe, 2026-12-08, of a user's report): JSON records whose
/// `message` holds JSON whose `msg` holds a preamble then pairs, the kind in one key. Until then the survey's kind
/// fields were taken one held level down only and its shapes signed a held text by keys named like kind fields only,
/// so a kind key of another name (`pxEventType`) left the survey with one shape per logger and the catalogue's seed
/// one Unknown-Other; and a syslog header before the pairs (`CaseAudit: user=alice`) was read as a pair.
@SuppressWarnings("unchecked")
class TestE2eHeldPairKinds extends AbstractE2eTest {

    private static final int RECORDS = 48;
    private static final List<String> USERS = List.of("alice", "bob", "carol", "dave");
    private static final Set<String> KINDS = Set.of("login", "logout", "create", "assign", "close", "escalate",
            "transfer");

    @Test
    void aKindKeyNamedLikeOneAfterAPlainPreambleIsFound() {
        surveyedAndSeeded("A", "action", i -> "2026-12-08 10:00:" + String.format("%02d", i % 60) + ","
                                              + (100 + i) + " [exec-" + i % 7 + "] INFO  CaseAudit - ");
    }

    @Test
    void aKindKeyAfterASyslogHeaderIsFoundAndTheHeaderIsNoPair() {
        final Map<String, Object> listed = surveyedAndSeeded("B", "action", i -> "<13>Dec  8 10:00:"
                                                                                 + String.format("%02d", i % 60)
                                                                                 + " pega-app0" + i % 3
                                                                                 + " CaseAudit: ");

        assertThat(list(map(listed, "evidence"), "fields")).extracting(field -> field.get("field"))
                .doesNotContain("CaseAudit");
    }

    @Test
    void aKindKeyOfAnotherNameIsFoundByHowItsValuesPartTheRecords() {
        surveyedAndSeeded("C", "pxEventType", i -> "2026-12-08 10:00:" + String.format("%02d", i % 60) + ","
                                                   + (100 + i) + " [exec-" + i % 7 + "] INFO  CaseAudit - ");
    }

    // The survey's kind fields hold the kind key, its shapes are told apart by the key's every value, and the
    // catalogue's seed has an event type a value.
    private Map<String, Object> surveyedAndSeeded(final String variant,
                                                  final String key,
                                                  final IntFunction<String> preamble) {
        final String feed = "E2E-HELD-PAIRS-" + variant;
        final String build = "held-pairs-" + variant.toLowerCase();
        createFeed(build, feed);
        final long raw = upload(feed, lines(preamble, key));
        json("start_build", args("build", build, "feeds", List.of(feed)));

        final Map<String, Object> survey = json("survey_feed", args("feed", feed, "build", build));

        assertThat(strings(map(survey, "kind_fields"), "fields")).as(variant).contains(key);
        final Set<String> kinds = new TreeSet<>();
        list(survey, "shapes").forEach(shape -> {
            final String signature = (String) shape.get("signature");
            final int at = signature.indexOf(key + "=");
            if (at >= 0) {
                kinds.add(signature.substring(at + key.length() + 1).split("[,> ]", 2)[0]);
            }
        });
        assertThat(kinds).as(variant + " shapes").isEqualTo(new TreeSet<>(KINDS));

        final Map<String, Object> listed = json(CATALOGUE, args("build", build, "stream_ids", List.of(raw)));
        final Set<String> seeded = new TreeSet<>();
        list(map(listed, "evidence"), "seed").forEach(type -> ((List<Map<String, Object>>) type.get("recognised_by"))
                .forEach(way -> ((List<Map<String, Object>>) way.get("when")).stream()
                        .filter(condition -> key.equals(condition.get("field")))
                        .forEach(condition -> seeded.add(String.valueOf(condition.get("equals"))))));
        assertThat(seeded).as(variant + " seed").isEqualTo(new TreeSet<>(KINDS));
        return listed;
    }

    // As the probe's sample: 36 CaseAudit records with pairs (user, case and operator events, the kind in the key
    // given), 12 of two other loggers with none.
    private static String lines(final IntFunction<String> preamble, final String key) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < RECORDS; i++) {
            final String user = USERS.get(i % USERS.size());
            final Map<String, Object> inner = new LinkedHashMap<>();
            inner.put("level", "INFO");
            inner.put("thread", "exec-" + i % 7);
            switch (i % 4) {
                case 0 -> {
                    inner.put("logger", "CaseAudit");
                    inner.put("msg", preamble.apply(i) + "user=" + user + " " + key + "=" + (i % 8 == 0
                            ? "login"
                            : "logout") + " src=10.0.0." + i % 9);
                }
                case 1 -> {
                    inner.put("logger", "CaseAudit");
                    inner.put("msg", preamble.apply(i) + "user=" + user + " case=C-" + (100 + i) + " " + key + "="
                                     + List.of("create", "assign", "close").get(i % 3));
                }
                case 2 -> {
                    inner.put("logger", "CaseAudit");
                    inner.put("msg", preamble.apply(i) + "user=" + user + " case=C-" + (100 + i) + " operator=op"
                                     + i % 5 + " " + key + "=" + (i % 3 == 0
                            ? "escalate"
                            : "transfer"));
                }
                default -> {
                    inner.put("logger", i % 8 == 3
                            ? "Engine"
                            : "Health");
                    inner.put("msg", i % 8 == 3
                            ? "Requestor pool resized to " + (10 + i) + " after load check"
                            : "Heartbeat ok, " + i * 3 + " ms since last check");
                }
            }
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("timestamp", "2026-12-08T10:00:" + String.format("%02d", i % 60) + ".000Z");
            record.put("host", "pega-app0" + i % 3);
            record.put("app", "pega");
            record.put("message", ToolJson.dumps(inner));
            out.append(ToolJson.dumps(record)).append('\n');
        }
        return out.toString();
    }
}
