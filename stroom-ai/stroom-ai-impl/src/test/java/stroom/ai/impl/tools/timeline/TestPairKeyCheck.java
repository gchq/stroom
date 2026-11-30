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

package stroom.ai.impl.tools.timeline;

import stroom.ai.api.ElasticEsql;
import stroom.ai.api.ElasticEsql.Column;
import stroom.ai.api.ElasticEsql.Reason;
import stroom.ai.api.ElasticEsql.Refusal;
import stroom.ai.api.ElasticEsql.Request;
import stroom.ai.api.ElasticEsql.Result;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.timeline.PairInference.Verdict;
import stroom.docref.DocRef;
import stroom.query.api.TimeRange;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestPairKeyCheck {

    private static final TimeRange PERIOD = new TimeRange(null, "2026-11-10T00:00:00Z", "2026-11-12T00:00:00Z");
    private static final List<TimelineReader.Source> SOURCES = List.of(new TimelineReader.Source("Mail",
            new DocRef("ElasticIndex", "mail-uuid", "Mail"), "user.name", JoinKeys.Kind.TEXT, List.of(), null, null,
            null, null, null, null, true, List.of(), true, List.of(), List.of("sam"), PersonScope.By.LOGON));

    private final ElasticEsql esql = Mockito.mock(ElasticEsql.class);

    @Test
    void theIndexIsAskedHowManyPeopleUsedEachOfThePersonsValues() {
        Mockito.when(esql.query(Mockito.any())).thenReturn(result(List.of(List.of(8L, "198.51.100.7"),
                List.of(3L, "198.51.100.8"), List.of(1L, "198.51.100.9"))));

        final Verdict verdict = check(Map.of("EventSource/Client/IPAddress", "source.ip"))
                .check(0, "EventSource/Client/IPAddress", List.of("198.51.100.7", "198.51.100.8", "198.51.100.9"));

        assertThat(verdict).isEqualTo(Verdict.SHARED);
        final ArgumentCaptor<Request> asked = ArgumentCaptor.forClass(Request.class);
        Mockito.verify(esql).query(asked.capture());
        assertThat(asked.getValue().pipeline()).isEqualTo("| EVAL stroom_pair_key = TO_STRING(`source.ip`) "
                                                          + "| WHERE stroom_pair_key IN (\"198.51.100.7\", "
                                                          + "\"198.51.100.8\", \"198.51.100.9\") "
                                                          + "| STATS stroom_people = COUNT_DISTINCT(`user.name`) "
                                                          + "BY stroom_pair_key");
        assertThat(asked.getValue().timeRange()).isEqualTo(PERIOD);
        assertThat(asked.getValue().index().getUuid()).isEqualTo("mail-uuid");
    }

    @Test
    void thePersonsOwnValuesAreAKey() {
        Mockito.when(esql.query(Mockito.any())).thenReturn(result(List.of(List.of(1L, "4120"), List.of(1L, "4188"))));

        assertThat(check(Map.of("ProcessId", "process.pid")).check(0, "ProcessId", List.of("4120", "4188")))
                .isEqualTo(Verdict.SEPARATE);
    }

    @Test
    void whereTheCheckCantRunTheKeyIsKeptSayingWhy() {
        assertThat(new PairKeyCheck(null, SOURCES, (s, p) -> "source.ip", PERIOD, Instant.now().plusSeconds(60),
                null).check(0, "ip", List.of("a")).note()).contains("ES|QL can't be used here");
        assertThat(check(Map.of()).check(0, "Data[SessionId]", List.of("s1")))
                .satisfies(verdict -> {
                    assertThat(verdict.shared()).isFalse();
                    assertThat(verdict.note()).contains("the index of Mail has no field known to hold "
                                                        + "Data[SessionId]");
                });
        Mockito.when(esql.query(Mockito.any())).thenThrow(new Refusal(Reason.REFUSED, "no"));
        assertThat(check(Map.of("ip", "source.ip")).check(0, "ip", List.of("a")).note())
                .contains("Elasticsearch refused the check: refused");
        Mockito.reset(esql);
        Mockito.when(esql.query(Mockito.any())).thenReturn(result(List.of()));
        assertThat(check(Map.of("ip", "source.ip")).check(0, "ip", List.of("a")).note())
                .contains("none of its values was found in source.ip");
    }

    @Test
    void aStoppedCheckStopsTheTimeline() {
        Mockito.when(esql.query(Mockito.any())).thenThrow(new Refusal(Reason.STOPPED, "stopped"));

        assertThatThrownBy(() -> check(Map.of("ip", "source.ip")).check(0, "ip", List.of("a")))
                .isInstanceOf(TaskTerminatedException.class);
    }

    @Test
    void aValueIsQuotedAsAnEsqlString() {
        assertThat(PairKeyCheck.pipeline("a`b", "user", List.of("x\"y\\z")))
                .contains("TO_STRING(`a``b`)")
                .contains("IN (\"x\\\"y\\\\z\")");
    }

    private PairKeyCheck check(final Map<String, String> fields) {
        return new PairKeyCheck(esql, SOURCES, (source, path) -> fields.get(path), PERIOD,
                Instant.now().plusSeconds(60), null);
    }

    private static Result result(final List<List<Object>> rows) {
        return new Result("FROM mail", "mail", List.of(new Column("stroom_people", "long"),
                new Column("stroom_pair_key", "keyword")), rows, 1, rows.size(), null, false, true, null, null,
                "9.5.3", List.of(), null, List.of());
    }
}
