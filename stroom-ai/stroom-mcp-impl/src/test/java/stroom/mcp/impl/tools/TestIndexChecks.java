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

import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.tools.query.IndexSearches.Probe;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamReader.Fetched;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.dashboard.shared.TextComponentSettings;
import stroom.docref.DocRef;
import stroom.mcp.impl.BundledKnowledge;
import stroom.mcp.impl.tools.IndexChecks.Dashboard;
import stroom.mcp.impl.tools.IndexChecks.SearchCheck;
import stroom.mcp.impl.tools.IndexChecks.Stepped;
import stroom.query.api.Column;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.Sort;
import stroom.security.api.SecurityContext;
import stroom.util.shared.NullSafe;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;

/// verify_index's checks: the test searches it makes or refuses, each hit traced to its record, the counts, and the
/// time it has.
class TestIndexChecks {

    private static final EcsSchema ECS = EcsSchema.from(new BundledKnowledge()).orElseThrow();
    private static final DocRef WEB = new DocRef("ElasticIndex", "i", "web-v1");
    private static final String STEP_OUTPUT = "<array xmlns=\"http://www.w3.org/2005/xpath-functions\"><map>"
                                              + "<number key=\"StreamId\">9</number><number key=\"EventId\">2</number>"
                                              + "<map key=\"user\"><string key=\"name\">bob</string></map></map>"
                                              + "</array>";

    private final IndexSearches indexSearches = Mockito.mock(IndexSearches.class);
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final IndexingMemory memory = new IndexingMemory(securityContext);
    private final List<Duration> slept = new ArrayList<>();
    private final List<Probe> asked = new ArrayList<>();
    private final List<String> doing = new ArrayList<>();
    private final SteppingWorld steppingWorld = new SteppingWorld();
    private final IndexChecks checks = new IndexChecks(indexSearches, steppingWorld.stepping(), streamReader,
            memory, Mockito.mock(IndexTemplateAgreements.class), slept::add);

    private static SearchCheck search(final String field, final String condition, final String value) {
        return new SearchCheck(field, condition, value, null, null);
    }

    @Test
    void aPromotedVerificationDashboardSearchesTheProductionIndexEveryStreamOverTheLastWeek() {
        final DocRef test = new DocRef("Index", "ti", "ACME-INDEX-MCP-TEST");
        final DashboardConfig verifying = IndexChecks.dashboardConfig(test, List.of("EventTime", "UserId"),
                "EventTime", "2026-09-01T00:00:00.000Z", List.of(41L, 42L));

        final DashboardConfig promoted = IndexChecks.promotedDashboard(verifying, Map.of("ti", "prod-ix"));

        final QueryComponentSettings query = promoted.getComponents().stream()
                .map(ComponentConfig::getSettings)
                .filter(QueryComponentSettings.class::isInstance)
                .map(QueryComponentSettings.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(query.getDataSource().getUuid()).isEqualTo("prod-ix");
        assertThat(query.getExpression().getChildren()).singleElement().satisfies(item -> {
            final ExpressionTerm term = (ExpressionTerm) item;
            assertThat(term.getField()).isEqualTo("EventTime");
            assertThat(term.getValue()).isEqualTo("day()-7d,day()+1d");
        });
        assertThat(query.getAutomate().isOpen()).isTrue();
        assertThat(promoted.getComponents()).anySatisfy(component -> assertThat(component.getSettings())
                .isInstanceOfSatisfying(TableComponentSettings.class, table -> assertThat(
                        table.getDataSourceRef().getUuid()).isEqualTo("prod-ix")));
        // An index the build's own: searched as it is.
        assertThat(IndexChecks.promotedDashboard(verifying, Map.of()).getComponents().stream()
                .map(ComponentConfig::getSettings)
                .filter(QueryComponentSettings.class::isInstance)
                .map(settings -> ((QueryComponentSettings) settings).getDataSource().getUuid())
                .toList()).containsExactly("ti");
    }

    @Test
    void searchesThatWouldMisleadOnElasticsearchAreRefusedWithWhatToUse() {
        assertThatThrownBy(() -> IndexChecks.searchable("elasticsearch", List.of(
                search("user", "STARTS_WITH", "al"), search("msg", "CONTAINS", "err"), search("tags", "IS_NULL", ""),
                search("tags", "IS_NOT_NULL", ""), search("user", "IN", "alice bob")), Set.of(), List.of(), Map.of(),
                null, Map.of(), null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("use EQUALS 'al*'")
                .hasMessageContaining("use EQUALS '*err*'")
                .hasMessageContaining("commas")
                .hasMessageContaining("tags IS_NULL")
                .hasMessageContaining("tags IS_NOT_NULL: Stroom matches every document")
                .hasMessageContaining("EQUALS '*'");
        // On Lucene: STARTS_WITH and ENDS_WITH, CONTAINS on a keyword field, a range on a text field.
        final Map<String, String> text = Map.of("UserId", "KEYWORD", "ClientIPAddress", "KEYWORD", "Description",
                "ALPHA_NUMERIC");
        assertThatThrownBy(() -> IndexChecks.searchable("lucene", List.of(search("UserId", "STARTS_WITH", "ca"),
                search("HostName", "STARTS_WITH", "sw*"), search("UserId", "ENDS_WITH", "ol"),
                search("UserId", "CONTAINS", "aro"), search("ClientIPAddress", "BETWEEN", "10.1.0.0,10.1.255.255")),
                Set.of(), List.of(), text, null, Map.of(), null))
                .hasMessageContaining("use EQUALS 'ca*'")
                .hasMessageContaining("use EQUALS '*ol'")
                .hasMessageContaining("use EQUALS '*aro*'")
                .hasMessageContaining("HostName STARTS_WITH 'sw*': Stroom finds nothing with STARTS_WITH on a Lucene "
                                      + "index; use EQUALS 'sw*'")
                .hasMessageContaining("ClientIPAddress BETWEEN '10.1.0.0,10.1.255.255': ClientIPAddress is a text "
                                      + "field in Lucene");
        assertThatThrownBy(() -> IndexChecks.searchable("lucene", List.of(
                search("Door", "IN", "Main entrance,Server room"), search("Door", "IN", "Main entrance")), Set.of(),
                List.of(), Map.of(), null, Map.of(), null))
                .hasMessageContaining("Door IN 'Main entrance,Server room': Stroom finds nothing with IN on a Lucene "
                                      + "index")
                .hasMessageContaining("Door IN 'Main entrance': separate the values with commas (one value holding a "
                                      + "space is EQUALS 'Main entrance')");
        // Whole words in an analysed text field, and ranges on numbers and dates, work.
        IndexChecks.searchable("lucene", List.of(search("Description", "CONTAINS", "Session"),
                search("EventTime", "BETWEEN", "2026-10-01,2026-10-02"), search("UserId", "EQUALS", "ca*")),
                Set.of(), List.of(), text, null, Map.of(), null);
        IndexChecks.searchable("elasticsearch", List.of(search("user", "EQUALS", "al*"),
                search("status", "BETWEEN", "100,300")), Set.of(), List.of(), Map.of(), null, Map.of(), null);
    }

    @Test
    void aSearchOnAFieldStroomDoesntListSaysWhy() {
        // Without the field listed (Stroom listed no match_only_text field before #5878), message EQUALS
        // '*connection*', MATCHES_REGEX and the rest all find 0, and the agent drops the check after three tries
        // without knowing why. Stroom still lists no geo_point field.
        final Set<String> listed = Set.of("@timestamp", "event.code", "source.ip");
        assertThatThrownBy(() -> IndexChecks.searchable("elasticsearch",
                List.of(search("source.geo.location", "EQUALS", "41*")), Set.of(), List.of(), Map.of(), listed,
                Map.of(), ECS))
                .hasMessageMatching("(?s).*source.geo.location isn't among the index's fields in Stroom: ecs@mappings "
                                    + "maps it as geo_point.*Map it as keyword.*");
        // match_only_text is listed now, so an unlisted message is one no document has brought yet.
        assertThatThrownBy(() -> IndexChecks.searchable("elasticsearch",
                List.of(search("message", "EQUALS", "*connection*")), Set.of(), List.of(), Map.of(), listed, Map.of(),
                ECS))
                .hasMessageContaining("message isn't among the index's fields in Stroom: either no document has it "
                                      + "yet");
        assertThatThrownBy(() -> IndexChecks.searchable("elasticsearch", List.of(), Set.of(),
                List.of(Map.of("field", "acme.ticket", "value", "T-1")), Map.of(), listed, Map.of(),
                ECS))
                .hasMessageContaining("acme.ticket isn't among the index's fields in Stroom: either no document has "
                                      + "it yet");
        IndexChecks.searchable("elasticsearch", List.of(search("event.code", "EQUALS", "TrafficDeny")), Set.of(),
                List.of(), Map.of(), listed, Map.of(), ECS);
    }

    @Test
    void isNotNullIsSearchedAsANonEmptyValueOnAnElasticsearchStringField() {
        // Refused with the advice to use EQUALS '*', the agent would send IS_NOT_NULL again and again. Then, told
        // EQUALS '*' was any value, it would see that passes on empty strings (Stroom searches it as exists), and drop
        // checks of fields that are populated.
        final Map<String, String> types = Map.of("tags", "keyword", "message", "text", "bytes", "long",
                "source.ip", "ip");
        final List<SearchCheck> searched = IndexChecks.asSearched("elasticsearch", List.of(
                search("tags", "IS_NOT_NULL", ""), search("message", "IS_NOT_NULL", ""),
                search("bytes", "IS_NOT_NULL", ""), search("source.ip", "IS_NOT_NULL", ""),
                search("unknown", "IS_NOT_NULL", ""), search("user.name", "EQUALS", "bob")), types);

        assertThat(searched).extracting(SearchCheck::field, SearchCheck::condition, SearchCheck::value)
                .containsExactly(
                        tuple("tags", "MATCHES_REGEX", ".+"),
                        tuple("message", "MATCHES_REGEX", ".+"),
                        tuple("bytes", "EQUALS", "*"),
                        tuple("source.ip", "EQUALS", "*"),
                        tuple("unknown", "EQUALS", "*"),
                        tuple("user.name", "EQUALS", "bob"));
        assertThat(searched.getFirst().searchedAs())
                .isEqualTo("tags MATCHES_REGEX '.+' (a non-empty value), for IS_NOT_NULL: Stroom matches every "
                           + "document with IS_NOT_NULL on Elasticsearch");
        assertThat(searched.get(2).searchedAs()).contains("(any value)");
        // A field whose type isn't known: said honestly.
        assertThat(searched.get(4).searchedAs())
                .contains("(any document holding the field, an empty string included)");
        assertThat(searched.get(5).searchedAs()).isNull();
        // Nothing left to refuse, the ip field included (no wildcard but '*').
        IndexChecks.searchable("elasticsearch", searched, Set.of(), List.of(), Map.of(), null, Map.of(), null);
        final SearchCheck none = IndexChecks.asSearched("elasticsearch",
                List.of(new SearchCheck("tags", "IS_NULL", "", 0L, null)), types).getFirst();
        assertThat(List.of(none.condition(), none.value(), none.expected())).containsExactly("NOT_EQUALS", "*", 0L);
        assertThat(none.searchedAs()).contains("IS_NULL").contains("an empty string counts as a value");
        assertThat(IndexChecks.asSearched("lucene", List.of(search("tags", "IS_NOT_NULL", "")), types).getFirst()
                .condition()).isEqualTo("IS_NOT_NULL");
    }

    @Test
    void aCheckOnAFieldNoSearchFindsIsRefusedSayingWhy() {
        final Map<String, String> unindexed = Map.of("secret", "the index template agreed for it doesn't index it "
                                                               + "(index: false, or an object with enabled: false)");
        assertThatThrownBy(() -> IndexChecks.searchable("elasticsearch", List.of(), Set.of(), List.of(), Map.of(),
                null, unindexed, null))
                .hasMessageMatching("(?s).*secret: the index template agreed .* so no search through Stroom finds "
                                    + "it.*");
    }

    @Test
    void aFieldOfSeveralValuesIsComparedByEachValue() {
        // A dashboard shows a field of several values separated by commas.
        assertThat(IndexChecks.sameValue("80, 443", "443")).isTrue();
        assertThat(IndexChecks.sameValue("80,443", "80")).isTrue();
        assertThat(IndexChecks.sameValue("[80, 443]", "443")).isTrue();
        assertThat(IndexChecks.sameValue("80, 443", "8080")).isFalse();
        assertThat(IndexChecks.sameValue("2026-10-20T08:00:00.000Z, 2026-10-20T09:00:00Z",
                "2026-10-20T09:00:00.000Z")).isTrue();
        assertThat(IndexChecks.sameValue("retry, timeout", "timeout")).isTrue();
        assertThat(IndexChecks.sameValue("Smith, John", "Smith, John")).isTrue();
    }

    @Test
    void aHitIsTracedToItsRecordAndAMismatchFails() {
        final List<long[]> steps = new ArrayList<>();
        final Long[] record = {null};
        final IndexChecks.Stepper stepper = (stream, at) -> {
            steps.add(new long[]{stream, at});
            return new Stepped(record[0], STEP_OUTPUT);
        };
        final Map<String, Object> ok = IndexChecks.traced(Map.of("StreamId", "9", "EventId", "2"),
                Map.of("field", "user.name", "condition", "EQUALS", "value", "bob"), stepper, "xsltFilter");
        final Map<String, Object> wrongValue = IndexChecks.traced(Map.of("StreamId", "9", "EventId", "2"),
                Map.of("field", "user.name", "condition", "EQUALS", "value", "alice"), stepper, "xsltFilter");
        // IS_NOT_NULL searched as MATCHES_REGEX '.+': the hit's document holds a value, which is what was asked.
        final Map<String, Object> present = IndexChecks.traced(Map.of("StreamId", "9", "EventId", "2"),
                Map.of("field", "user.name", "condition", "MATCHES_REGEX", "value", ".+"), stepper, "xsltFilter");
        final Map<String, String> carol = new LinkedHashMap<>();
        carol.put("StreamId", "9");
        carol.put("EventId", "5");
        carol.put("user.name", "carol");
        final Map<String, Object> wrongRecord = IndexChecks.traced(carol, Map.of(), stepper, "xsltFilter");
        record[0] = 7L;
        final Map<String, Object> elsewhere = IndexChecks.traced(Map.of("StreamId", "9", "EventId", "2"), Map.of(),
                stepper, "xsltFilter");

        assertThat(ok).isEqualTo(Map.of("traced", true, "stream", 9L, "event", 2L));
        assertThat(present).isEqualTo(Map.of("traced", true, "stream", 9L, "event", 2L));
        // EventId 2 is the second record, index 1.
        assertThat(steps.getFirst()).containsExactly(9L, 1L);
        assertThat(wrongValue.get("traced")).isEqualTo(false);
        assertThat((String) wrongValue.get("why")).contains("user.name = ['bob'], not alice");
        // What was compared is said: the record stepped, its document's EventId, and the column that differs.
        assertThat(wrongRecord.get("traced")).isEqualTo(false);
        assertThat(wrongRecord.get("why")).isEqualTo("stepping record index 4 of stream 9 (the hit's EventId 5, "
                                                     + "counted from 1) gives one document, numbered EventId 2 by "
                                                     + "stepping, and it isn't the hit's: its user.name is ['bob'], "
                                                     + "where the hit has carol");
        assertThat(elsewhere.get("traced")).isEqualTo(false);
        assertThat((String) elsewhere.get("why")).contains("Stroom stepped record index 7");
    }

    @Test
    void aHitTracesWhenSteppingOneRecordNumbersIt1() {
        // Otherwise verify_index fails every check but the one whose hit was EventId 1, as each record stepped alone
        // comes out as EventId 1, and the agent tells the user the tracer is off by one.
        final Function<Integer, String> output = id -> "<array xmlns=\"http://www.w3.org/2005/xpath-functions\">"
                                                       + "<map><number key=\"StreamId\">9</number><number "
                                                       + "key=\"EventId\">" + id + "</number><string "
                                                       + "key=\"@timestamp\">2026-09-28T22:01:55Z</string><map "
                                                       + "key=\"user\"><string key=\"name\">joe.bloggs</string></map>"
                                                       + "</map></array>";
        final Map<String, String> hit = new LinkedHashMap<>();
        hit.put("@timestamp", "2026-09-28T22:01:55.000Z");
        hit.put("user.name", "joe.bloggs");
        hit.put("source.ip", null);
        hit.put("StreamId", "9");
        hit.put("EventId", "826");
        final List<Long> records = new ArrayList<>();
        final IndexChecks.Stepper first = (stream, at) -> {
            records.add(at);
            return new Stepped(825L, output.apply(1));
        };
        final Map<String, Object> traced = IndexChecks.traced(hit, Map.of("field", "user.name", "value",
                "joe.bloggs"), first, "xsltFilter");
        final Map<String, Object> numbered = IndexChecks.traced(hit, Map.of("field", "user.name", "value",
                "joe.bloggs"), (stream, at) -> new Stepped(825L, output.apply(826)), "xsltFilter");

        assertThat(records).containsExactly(825L);
        assertThat(traced).containsExactly(Map.entry("traced", true), Map.entry("stream", 9L),
                Map.entry("event", 826L), Map.entry("stepped_event_id", "1"),
                Map.entry("matched_on", List.of("@timestamp", "user.name")));
        assertThat(numbered).isEqualTo(Map.of("traced", true, "stream", 9L, "event", 826L));
    }

    @Test
    void aHitMatchedOnAFieldOfSeveralNumbersIsTraced() {
        final String output = "<array xmlns=\"http://www.w3.org/2005/xpath-functions\"><map><number "
                              + "key=\"StreamId\">9</number><number key=\"EventId\">1</number><array key=\"ports\">"
                              + "<number>80</number><number>443</number></array></map></array>";
        final Map<String, Object> traced = IndexChecks.traced(Map.of("StreamId", "9", "EventId", "7", "ports",
                        "80, 443"), Map.of("field", "ports", "condition", "EQUALS", "value", "443"),
                (stream, at) -> new Stepped(6L, output), "xsltFilter");
        assertThat(traced.get("traced")).isEqualTo(true);
        assertThat(traced.get("matched_on")).isEqualTo(List.of("ports"));
    }

    @Test
    void hitsOfALongStreamAreTracedInOneSteppingSession() {
        // Otherwise verifying a long stream takes over five minutes, 'Tracing the first hit' check after check: each
        // trace stepped in a session of its own, and Stroom captures the whole stream for every session.
        steppingWorld.stepper = (stream, at) -> SteppingWorld.step(stream, 0, at.getRecordIndex(),
                "<array xmlns=\"http://www.w3.org/2005/xpath-functions\"><map><number key=\"StreamId\">6</number>"
                + "<number key=\"EventId\">" + (at.getRecordIndex() + 1) + "</number><string key=\"user.name\">"
                + "alice</string></map></array>");
        final List<Map<String, Object>> found = List.of(
                check("a", Map.of(), List.of(Map.of("StreamId", "6", "EventId", "9000"),
                        Map.of("StreamId", "6", "EventId", "40"))),
                check("b", Map.of("field", "user.name", "condition", "EQUALS", "value", "alice"),
                        List.of(Map.of("StreamId", "6", "EventId", "40"))),
                check("c", Map.of(), List.of(Map.of("StreamId", "6", "EventId", "7"))));
        final ToolCallContext context = steppingWorld.context();

        final List<String> untraced = checks.traceChecks(context, SteppingWorld.UUID, found, () -> false);

        // One session for the stream; each record once (the lowest EventId of each check's hits), in order.
        assertThat(steppingWorld.opened).hasSize(1);
        assertThat(steppingWorld.steps).containsExactly("REFRESH 0:6", "REFRESH 0:39");
        assertThat(untraced).isEmpty();
        assertThat(found).allSatisfy(check -> {
            assertThat(check.get("pass")).isEqualTo(true);
            assertThat(((Map<?, ?>) check.get("trace")).get("traced")).isEqualTo(true);
        });
        assertThat(steppingWorld.said.getLast()).isEqualTo("Tracing hits back to their records: record 39 of stream "
                                                           + "6 (2 of 2)");
        // Out of time: nothing more stepped, the check left untraced and said so.
        steppingWorld.steps.clear();
        final List<Map<String, Object>> one = List.of(check("a", Map.of(),
                List.of(Map.of("StreamId", "6", "EventId", "7"))));
        assertThat(checks.traceChecks(context, SteppingWorld.UUID, one, () -> true)).containsExactly("a");
        assertThat(steppingWorld.steps).isEmpty();
        assertThat(((Map<?, ?>) one.getFirst().get("trace")).get("traced")).isNull();
        assertThat(one.getFirst().get("pass")).isEqualTo(false);
    }

    @Test
    void exactMatchesAndSearchesAreCountedFromTheEventsNotTheAgent() {
        // Otherwise the agent's asserted counts may be wrong, then it takes every expected count from the index itself,
        // and the index is verified against itself.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "web", "@timestamp", List.of(
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("message", "text", "EventDetail/Description")));
        final List<String> records = List.of(user("alice"), user("alice"), user("bob"));
        final EventsExpectations.Sample sample = new EventsExpectations.Sample(plan, List.of(
                new EventsExpectations.Part(6L, 3, true, PlannedValues.of(plan, records))), List.of());
        // The index holds alice twice and bob once, as the Events do; it finds nothing for carol.
        answer(probe -> {
            if (counting(probe)) {
                return found(List.of(Map.of("All", "all", "Count", "3")), true);
            }
            final ExpressionItem last = probe.expression().getChildren().getLast();
            final String value = last instanceof final ExpressionTerm term && "user.name".equals(term.getField())
                    ? term.getValue()
                    : "";
            final int n = switch (value) {
                case "alice" -> 2;
                case "bob" -> 1;
                default -> 0;
            };
            final List<Map<String, String>> rows = new ArrayList<>();
            for (int i = 1; i <= n; i++) {
                rows.add(Map.of("StreamId", "6", "EventId", String.valueOf(i), "user.name", value));
            }
            return found(rows, true);
        });
        events(Map.of(6L, 3L));
        final Map<String, String> exact = new LinkedHashMap<>();
        exact.put("field", "user.name");
        exact.put("value", "alice");
        exact.put("expected", "5");

        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L),
                3, List.of(exact), null, 0, List.of(new SearchCheck("user.name", "EQUALS", "bob", 7L, null),
                        search("message", "CONTAINS", "denied")), null, sample);

        final List<?> made = (List<?>) result.get("checks");
        final Map<?, ?> alice = (Map<?, ?>) made.get(1);
        assertThat(alice.get("expected")).isEqualTo(2L);
        assertThat(alice.get("returned")).isEqualTo(2L);
        assertThat(alice.get("pass")).isEqualTo(true);
        assertThat(String.valueOf(alice.get("expected_from"))).isEqualTo("the Events: EventSource/User/Id, in "
                                                                         + "stream 6 (3 events read)");
        // The count given was wrong, not the index.
        assertThat(String.valueOf(alice.get("assertion"))).startsWith("the expected 5 given was wrong: the Events "
                                                                      + "hold 2.");
        final Map<?, ?> bob = (Map<?, ?>) made.get(2);
        assertThat(bob.get("pass")).isEqualTo(true);
        assertThat(String.valueOf(bob.get("assertion"))).startsWith("the expected 7 given was wrong");
        // A search the Events can't count doesn't count either way.
        final Map<?, ?> message = (Map<?, ?>) made.get(3);
        assertThat(message.get("independent")).isEqualTo(false);
        assertThat(message.get("pass")).isEqualTo(false);
        assertThat(String.valueOf(message.get("not_independent"))).contains("CONTAINS isn't counted");
        assertThat(result.get("passed")).isEqualTo(true);

        // An index that holds fewer than the Events fails, whatever was asserted.
        final Map<String, String> carol = Map.of("field", "user.name", "value", "carol");
        final Map<String, Object> missing = checks.runTestSearches(steppingWorld.context(), dashboard(),
                List.of(6L), 3, List.of(carol), null, 0, List.of(), null, sample);
        assertThat(missing.get("passed")).isEqualTo(false);
        assertThat(String.valueOf(((Map<?, ?>) ((List<?>) missing.get("checks")).get(1)).get("why")))
                .contains("'carol' is in none of the Events read")
                // What the Events do hold, so the agent can choose a value without searching for one.
                .endsWith("; the Events hold: `alice` (2), `bob` (1)");
    }

    @Test
    void aStringCutShortInTheResultsIsANoteNotAnError() {
        // Stroom cuts a string past 1,000 characters in a search's results, with a warning: the counts matching, the
        // check passes, the warning given as a note.
        final String cut = "Truncating string to 1000 characters: Login failed for kiosk03";

        final Map<String, Object> result = exactAliceWarned(List.of(cut));

        final Map<?, ?> alice = (Map<?, ?>) ((List<?>) result.get("checks")).get(1);
        assertThat(alice.get("pass")).isEqualTo(true);
        assertThat((List<?>) alice.get("errors")).isEmpty();
        assertThat((List<?>) alice.get("notes")).first().isEqualTo(cut);
        assertThat(result.get("passed")).isEqualTo(true);
    }

    @Test
    void aSearchErrorBesideAStringCutShortStillFailsTheCheck() {
        final Map<String, Object> result = exactAliceWarned(List.of(
                "Truncating string to 1000 characters: Login failed for kiosk03",
                "Field not found in index: user.name"));

        final Map<?, ?> alice = (Map<?, ?>) ((List<?>) result.get("checks")).get(1);
        assertThat(alice.get("pass")).isEqualTo(false);
        assertThat((List<Object>) alice.get("errors")).containsExactly("Field not found in index: user.name");
        assertThat(result.get("passed")).isEqualTo(false);
    }

    @Test
    void manyStringsCutShortAreNotedByTheFirstFew() {
        final Map<String, Object> check = new LinkedHashMap<>();
        IndexChecks.putErrors(check, List.of("Truncating string to 1000 characters: a",
                "Truncating string to 1000 characters: b", "Truncating string to 1000 characters: c",
                "Truncating string to 1000 characters: d", "Truncating string to 1000 characters: e", "boom"));

        assertThat((List<Object>) check.get("errors")).containsExactly("boom");
        assertThat((List<Object>) check.get("notes")).hasSize(5).contains("... 2 more");
        assertThat(IndexChecks.failing(List.of("Truncating string to 10 characters: x"))).isEmpty();
    }

    private static String user(final String id) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventSource><User><Id>" + id + "</Id></User>"
               + "</EventSource></Event></Events>";
    }

    @Test
    void documentsAreCountedNotTheRowsOfOnePage() {
        // Otherwise 32,000 indexed events are verified as 100, the first page of a search, and the index fails
        // verification.
        answer(probe -> counting(probe)
                ? found(List.of(Map.of("All", "all", "Count", "32000")), true)
                : found(rows(100), true));
        final Map<Long, Long> raw = new LinkedHashMap<>();
        raw.put(706L, null);
        raw.put(707L, null);
        events(raw);

        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(706L,
                707L), 32000, List.of(), null, 0, List.of(), null);

        assertThat(result.get("passed")).isEqualTo(true);
        final Map<?, ?> first = (Map<?, ?>) ((List<?>) result.get("checks")).getFirst();
        assertThat(first.get("returned")).isEqualTo(32000L);
        assertThat((List<?>) first.get("sample")).hasSize(3);
    }

    @Test
    void verificationChecksOnlyTheSampleUnsortedAndALargeStreamWhole() {
        // An index of millions of documents, a stream of 100,000. Otherwise checks of the whole index answer for other
        // streams' documents, and sorted searches read every match.
        answer(probe -> {
            if (counting(probe)) {
                final long n = streamsOf(probe.expression()).equals(List.of("6"))
                        ? 100_000
                        : 7;
                return found(List.of(Map.of("All", "all", "Count", String.valueOf(n))), true);
            }
            return found(List.of(Map.of("StreamId", "6", "EventId", "1", "user.name", "alice")), true);
        });
        events(Map.of(6L, 100_000L, 8L, 7L));

        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L,
                8L), 100_007, List.of(Map.of("field", "user.name", "value", "alice")), null, 0, List.of(), null);

        assertThat(result.get("passed")).isEqualTo(true);
        final List<?> parts = (List<?>) ((Map<?, ?>) ((List<?>) result.get("checks")).getFirst()).get("parts");
        assertThat(parts.stream().map(part -> List.of(((Map<?, ?>) part).get("streams"),
                String.valueOf(((Map<?, ?>) part).get("of")), ((Map<?, ?>) part).get("expected"))).toList())
                .containsExactly(List.of(List.of(8L), "null", 7L), List.of(List.of(6L), "every event", 100_000L));
        // Every search of the sample's streams, and none sorted.
        final ExpressionOperator streams = IndexChecks.byStream(List.of(6L, 8L));
        assertThat(asked).allSatisfy(probe -> {
            assertThat(probe.columns()).allSatisfy(column -> assertThat(column.getSort()).isNull());
            final ExpressionItem firstChild = probe.expression().getChildren().getFirst();
            assertThat(probe.expression().equals(streams)
                       || ((ExpressionOperator) firstChild).getOp() == ExpressionOperator.Op.OR).isTrue();
        });
        assertThat(asked.getLast().expression()).isEqualTo(ExpressionOperator.builder().addOperator(streams)
                .addTerm(IndexChecks.term("user.name", ExpressionTerm.Condition.EQUALS, "alice")).build());
    }

    @Test
    void aLargeStreamMissingMostOfItsMiddleFailsCountedWhole() {
        // Counted by its first and last 1,000 and none past its last, an index holding 2,000 of a stream's 50,000
        // documents passed.
        final FakeIndex index = new FakeIndex();
        index.answer(indexSearches);
        LongStream.rangeClosed(1, 50_000).filter(id -> id <= 1_000 || id > 49_000).forEach(id -> index.docs.add(
                Map.of("StreamId", List.of("9"), "EventId", List.of(String.valueOf(id)))));
        events(Map.of(9L, 50_000L));

        final Map<?, ?> lucene = largeDocumentsCheck();

        assertThat(lucene.get("pass")).isEqualTo(false);
        assertThat((List<?>) lucene.get("parts")).singleElement().satisfies(part -> assertThat(List.of(
                ((Map<?, ?>) part).get("of"), ((Map<?, ?>) part).get("expected"), ((Map<?, ?>) part).get("returned")))
                .isEqualTo(List.of("every event", 50_000L, 2_000L)));
        // On Elasticsearch, counted by ES|QL in one query.
        final ElasticEsql esql = Mockito.mock(ElasticEsql.class);
        Mockito.when(esql.query(Mockito.any())).thenReturn(ElasticEsql.Result.builder()
                .columns(List.of(new ElasticEsql.Column("n", "long"), new ElasticEsql.Column("StreamId", "long")))
                .rows(List.of(List.of(2_000L, 9L)))
                .build());
        checks.setEsql(esql);
        final Map<?, ?> elastic = largeDocumentsCheck();
        assertThat(elastic.get("pass")).isEqualTo(false);
        assertThat(String.valueOf(elastic.get("how"))).contains("each counted whole by Elasticsearch (ES|QL)");
        assertThat((List<?>) elastic.get("parts")).singleElement().satisfies(part -> assertThat(List.of(
                ((Map<?, ?>) part).get("of"), ((Map<?, ?>) part).get("returned")))
                .isEqualTo(List.of("every event, counted by Elasticsearch", 2_000L)));
        Mockito.when(esql.query(Mockito.any())).thenReturn(ElasticEsql.Result.builder()
                .columns(List.of(new ElasticEsql.Column("n", "long"), new ElasticEsql.Column("StreamId", "long")))
                .rows(List.of(List.of(50_000L, 9L)))
                .build());
        assertThat(largeDocumentsCheck().get("pass")).isEqualTo(true);
    }

    private Map<?, ?> largeDocumentsCheck() {
        return (Map<?, ?>) ((List<?>) checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(9L),
                50_000, List.of(), null, 0, List.of(), null).get("checks")).getFirst();
    }

    // The streams a search's StreamId terms name.
    private static List<String> streamsOf(final ExpressionItem item) {
        if (item instanceof final ExpressionOperator operator) {
            return NullSafe.list(operator.getChildren()).stream().flatMap(child -> streamsOf(child).stream()).toList();
        }
        final ExpressionTerm term = (ExpressionTerm) item;
        return "StreamId".equals(term.getField())
                ? List.of(term.getValue())
                : List.of();
    }

    @Test
    void aCountStroomHadNotFinishedIsUnprovenNotMissingDocuments() {
        answer(probe -> counting(probe)
                ? found(List.of(Map.of("All", "all", "Count", "4000")), false)
                : found(List.of(), true));
        events(Map.of(6L, 9000L));

        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L),
                9000, List.of(), null, 0, List.of(), null);

        final Map<?, ?> check = (Map<?, ?>) ((List<?>) result.get("checks")).getFirst();
        // Unproven, neither passing nor failing: it doesn't count towards passing, nor can it be the pass that one
        // needs besides the documents.
        assertThat(check.get("pass")).isEqualTo(false);
        assertThat(check.get(IndexChecks.INDEPENDENT)).isEqualTo(false);
        assertThat(check.get("returned")).isEqualTo(4000L);
        assertThat((String) check.get("unproven")).contains("not missing documents");
        assertThat(result.get("passed")).isEqualTo(true);
        assertThat(IndexChecks.independentPass(check)).isFalse();
        final Map<String, Object> verified = new LinkedHashMap<>(result);
        VerifyIndexTool.partial(verified);
        assertThat(verified.get("passed")).isEqualTo(false);
        assertThat(verified).containsKey("partial");
    }

    @Test
    void aLongStreamStroomHadNotFinishedCountingWholeIsUnprovenNotAFailure() {
        // On Lucene, or where ES|QL can't be used, a long stream is counted whole through Stroom.
        answer(probe -> counting(probe)
                ? found(List.of(Map.of("All", "all", "Count", "30000")), false)
                : found(List.of(), true));
        events(Map.of(9L, 50_000L));

        final Map<?, ?> check = largeDocumentsCheck();

        assertThat(check.get("pass")).isEqualTo(false);
        assertThat(check.get(IndexChecks.INDEPENDENT)).isEqualTo(false);
        assertThat((String) check.get("unproven")).contains("at least 30000 so far");
        assertThat((List<?>) check.get("parts")).singleElement().satisfies(part -> assertThat(
                ((Map<?, ?>) part).get("of")).isEqualTo("every event"));
    }

    @Test
    void anUnfinishedCountThatAlreadyFoundTooManyFails() {
        answer(probe -> counting(probe)
                ? found(List.of(Map.of("All", "all", "Count", "60000")), false)
                : found(List.of(), true));
        events(Map.of(9L, 50_000L));

        final Map<?, ?> tooMany = largeDocumentsCheck();

        assertThat(tooMany.get("pass")).isEqualTo(false);
        assertThat(tooMany.containsKey("unproven")).isFalse();
        assertThat(tooMany.containsKey(IndexChecks.INDEPENDENT)).isFalse();
    }

    @Test
    void anUnfinishedCountBesideOneThatFailedStillFails() {
        // Stream 6 (short) counted complete and short of documents; stream 9 (long) unfinished.
        answer(probe -> {
            if (!counting(probe)) {
                return found(List.of(), true);
            }
            return streamsOf(probe.expression()).contains("9")
                    ? found(List.of(Map.of("All", "all", "Count", "30000")), false)
                    : found(List.of(Map.of("All", "all", "Count", "2")), true);
        });
        events(Map.of(6L, 5L, 9L, 50_000L));

        final Map<?, ?> check = (Map<?, ?>) ((List<?>) checks.runTestSearches(steppingWorld.context(), dashboard(),
                List.of(6L, 9L), 50_005, List.of(), null, 0, List.of(), null).get("checks")).getFirst();

        assertThat(check.get("pass")).isEqualTo(false);
        assertThat(check.containsKey(IndexChecks.INDEPENDENT)).isFalse();
    }

    @Test
    void verificationOutOfTimeSaysWhatIsLeftAndTheNextCallRunsOnlyThat() {
        // Otherwise, on a long stream, verification outlasts the user's token, and the call fails part way.
        answer(probe -> {
            if (counting(probe)) {
                return found(List.of(Map.of("All", "all", "Count", "3")), true);
            }
            if (doing.getLast() != null && doing.getLast().contains("user.name")) {
                // The call's time runs out during this search.
                pauseMs(400);
            }
            return found(List.of(Map.of("user.name", "alice")), true);
        });
        events(Map.of(6L, 3L));
        final List<Map<String, String>> exact = List.of(Map.of("field", "user.name", "value", "alice"),
                Map.of("field", "host.name", "value", "ws01"));

        final Map<String, Object> first = ToolDeadline.run(Duration.ofMillis(300), () -> checks.runTestSearches(
                steppingWorld.context(), dashboard(), List.of(6L), 3, exact, null, 0, List.of(), "p"));
        assertThat(first.get("passed")).isEqualTo(false);
        assertThat(first.get("unfinished")).isEqualTo(List.of("exact host.name=ws01"));
        assertThat((String) first.get("next")).contains("call verify_index again with the same arguments");
        doing.clear();
        final Map<String, Object> second = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L),
                3, exact, null, 0, List.of(), "p");

        assertThat(second.get("passed")).isEqualTo(true);
        assertThat(second).doesNotContainKey("unfinished");
        // Only host.name searched again: user.name passed in the first call, and the documents, counted in it, are
        // carried on from (the first call ran out of time).
        assertThat(doing.stream().filter(said -> said != null && said.contains("Searching")).toList())
                .containsExactly("Searching web-v1: host.name = ws01");
        assertThat(doing).noneSatisfy(said -> assertThat(said).startsWith("Counting the documents"));
        assertThat(checked(second)).containsExactly("counted in this verification's last call, which ran out of time",
                "earlier in this session", null);
        // That call finished: a third counts the documents again.
        doing.clear();
        assertThat(checked(checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L), 3, exact, null,
                0, List.of(), "p"))).containsExactly(null, "earlier in this session", "earlier in this session");
        assertThat(doing).anySatisfy(said -> assertThat(said).startsWith("Counting the documents of streams [6]"));
    }

    @Test
    void passedChecksAreKeptForTheSessionAndTheIndexingPipelineButNeverTheDocuments() {
        // Kept per user on the node, passes crossed chats for an hour; the documents check kept passed after the index
        // was emptied; and with no pipeline the key had no code, so an XSLT changed since kept its passes.
        answer(probe -> counting(probe)
                ? found(List.of(Map.of("All", "all", "Count", "3")), true)
                : found(List.of(Map.of("user.name", "alice")), true));
        events(Map.of(6L, 3L));
        final List<Map<String, String>> exact = List.of(Map.of("field", "user.name", "value", "alice"));
        checks.runTestSearches(session("s1"), dashboard(), List.of(6L), 3, exact, null, 0, List.of(), "p");
        doing.clear();

        final Map<String, Object> again = checks.runTestSearches(session("s1"), dashboard(), List.of(6L), 3, exact,
                null, 0, List.of(), "p");

        assertThat(checked(again)).containsExactly(null, "earlier in this session");
        assertThat(doing).anySatisfy(said -> assertThat(said).startsWith("Counting the documents of streams [6]"));
        // Another session, or no pipeline to key the code by, runs every check again.
        assertThat(checked(checks.runTestSearches(session("s2"), dashboard(), List.of(6L), 3, exact, null, 0,
                List.of(), "p"))).containsExactly(null, null);
        checks.runTestSearches(session("s1"), dashboard(), List.of(6L), 3, exact, null, 0, List.of(), null);
        assertThat(checked(checks.runTestSearches(session("s1"), dashboard(), List.of(6L), 3, exact, null, 0,
                List.of(), null))).containsExactly(null, null);
    }

    @Test
    void aDropWhenStreamLongerThanReadIsCountedUpToTheEventsReadSoAnEmptyIndexFails() {
        // Left unproven, a drop_when stream longer than the events read passed on an empty index.
        final FakeIndex index = new FakeIndex();
        index.answer(indexSearches);
        events(Map.of(7L, 50_000L));
        final List<EventsExpectations.ReadPart> partial = List.of(new EventsExpectations.ReadPart(7L, 1_000, 600L,
                50_000L));

        final Map<?, ?> empty = documentsCheck(partial);

        assertThat(empty.get("pass")).isEqualTo(false);
        assertThat(empty.containsKey("unproven")).isFalse();
        // The 600 events read that drop_when keeps, and none past the stream's last event: passed.
        for (int id = 1; id <= 600; id++) {
            index.docs.add(Map.of("StreamId", List.of("7"), "EventId", List.of(String.valueOf(id))));
        }
        assertThat(documentsCheck(partial).get("pass")).isEqualTo(true);
        index.docs.add(Map.of("StreamId", List.of("7"), "EventId", List.of("50001")));
        assertThat(documentsCheck(partial).get("pass")).isEqualTo(false);
    }

    @Test
    void documentsCountedBeforehandByStreamAreTakenRatherThanCountingEachStream() {
        // Each long stream was counted in a search of its own, on Lucene about 3 s for each 100,000 documents, after
        // the by-type table's search had already read every one of them.
        final AtomicInteger counts = new AtomicInteger();
        answer(probe -> {
            if (counting(probe)) {
                counts.incrementAndGet();
                return found(List.of(Map.of("All", "all", "Count", streamsOf(probe.expression()).contains("9")
                        ? "50000"
                        : "3")), true);
            }
            return found(List.of(), true);
        });
        events(Map.of(6L, 3L, 9L, 50_000L));

        final Map<?, ?> check = groupedDocumentsCheck(Map.of(6L, 3L, 9L, 50_000L), 0);

        assertThat(check.get("pass")).isEqualTo(true);
        assertThat(counts.get()).isZero();
        assertThat(String.valueOf(check.get("how"))).contains("each counted whole by the search grouped by stream");
        final List<Object> countedBy = new ArrayList<>();
        ((List<?>) check.get("parts")).forEach(part -> countedBy.add(((Map<?, ?>) part).get("counted")));
        assertThat(countedBy).containsOnly("by the search grouped by stream and event type (by_type's)");
        // A stream with no documents isn't among the groups: none counted, so the check fails.
        assertThat(groupedDocumentsCheck(Map.of(6L, 3L), 0).get("pass")).isEqualTo(false);
        assertThat(counts.get()).isZero();
        // Short of documents: counted again by Stroom while the index catches up.
        final Map<?, ?> caughtUp = groupedDocumentsCheck(Map.of(6L, 3L, 9L, 49_000L), 1);
        assertThat(caughtUp.get("pass")).isEqualTo(true);
        assertThat(counts.get()).isEqualTo(2);
        assertThat(slept).containsExactly(IndexChecks.CATCH_UP);
    }

    private Map<?, ?> groupedDocumentsCheck(final Map<Long, Long> wholeCounts, final int retries) {
        return (Map<?, ?>) ((List<?>) checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L, 9L),
                50_003, List.of(), null, retries, List.of(), null, null, null, List.of(), wholeCounts)
                .get("checks")).getFirst();
    }

    @Test
    void aDocumentsCountStroomHadNotFinishedIsNeverCarriedToTheNextCall() {
        // Unproven is neither a pass nor a failure: carried, it would pass the next call without being counted.
        final AtomicInteger counts = new AtomicInteger();
        answer(probe -> {
            if (counting(probe)) {
                counts.incrementAndGet();
                return found(List.of(Map.of("All", "all", "Count", "1")), false);
            }
            if (doing.getLast() != null && doing.getLast().contains("host.name")) {
                pauseMs(400);
            }
            return found(List.of(), true);
        });
        events(Map.of(6L, 3L));
        final List<Map<String, String>> exact = List.of(Map.of("field", "user.name", "value", "alice"),
                Map.of("field", "host.name", "value", "ws01"), Map.of("field", "source.ip", "value", "10.0.0.1"));

        final Map<String, Object> first = ToolDeadline.run(Duration.ofMillis(300), () -> checks.runTestSearches(
                steppingWorld.context(), dashboard(), List.of(6L), 3, exact, null, 0, List.of(), "p"));
        assertThat(first).containsKey("unfinished");
        final Map<String, Object> second = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L),
                3, exact, null, 0, List.of(), "p");

        assertThat(counts.get()).isEqualTo(2);
        assertThat(checked(second).getFirst()).isNull();
        assertThat(((Map<?, ?>) ((List<?>) second.get("checks")).getFirst()).get("unproven")).isNotNull();
    }

    @Test
    void whatAVerificationCarriesIsKeptForItsSessionUntilACallOfItFinishes() {
        checks.carried(session("s1"), "i", List.of(6L, 7L), 9, "p").put("part", "done");

        assertThat(checks.carried(session("s1"), "i", List.of(7L, 6L), 9, "p")).containsEntry("part", "done");
        assertThat(checks.carried(session("s2"), "i", List.of(6L, 7L), 9, "p")).isEmpty();
        assertThat(checks.carried(session("s1"), "i", List.of(6L, 7L), 10, "p")).isEmpty();
        checks.finished(session("s1"), "i", List.of(6L, 7L), 9, "p");
        assertThat(checks.carried(session("s1"), "i", List.of(6L, 7L), 9, "p")).isEmpty();
        // Without a pipeline, there is no code to key it by: nothing is kept.
        checks.carried(session("s1"), "i", List.of(6L), 9, null).put("part", "done");
        assertThat(checks.carried(session("s1"), "i", List.of(6L), 9, null)).isEmpty();
    }

    @Test
    void theEarliestEventIsFoundBySearchesEachStoppingAtItsFirstHit() {
        // Sorted oldest first, the search read every document of the streams to sort them: over 30 s for a million.
        final FakeIndex index = new FakeIndex();
        index.answer(indexSearches);
        final List<String> times = List.of("2026-11-20T10:00:00.000Z", "2026-06-03T08:00:00.000Z",
                "2024-02-29T23:59:59.000Z", "2025-12-31T00:00:00.000Z", "2026-12-01T00:00:00.000Z");
        for (int i = 0; i < times.size(); i++) {
            index.docs.add(Map.of("StreamId", List.of("6"), "EventId", List.of(String.valueOf(i + 1)), "@timestamp",
                    List.of(times.get(i))));
        }
        // Another stream's earlier event is no part of the window.
        index.docs.add(Map.of("StreamId", List.of("99"), "EventId", List.of("1"), "@timestamp",
                List.of("2019-01-01T00:00:00.000Z")));

        final String window = checks.earliestWindow(steppingWorld.context(), dashboard().oldestFirst(), List.of(6L),
                "@timestamp", "web-v1");

        assertThat(window).isEqualTo(IndexChecks.windowStart(times)).isEqualTo("2024-02-17T00:00:00.000Z");
        // A few searches, every one for a document before a boundary: none sorted over every document.
        assertThat(index.searched).hasSizeBetween(2, 12).allSatisfy(expression -> assertThat(
                timeBound(expression)).isNotNull());
        // No document with a time: none.
        assertThat(checks.earliestWindow(steppingWorld.context(), dashboard().oldestFirst(), List.of(7L),
                "@timestamp", "web-v1")).isNull();
        assertThat(checks.earliestWindow(steppingWorld.context(), dashboard().oldestFirst(), List.of(6L), null,
                "web-v1")).isNull();
    }

    @Test
    void theEarliestEventIsSearchedOldestFirstWhereASearchCantTell() {
        answer(probe -> probe.columns().stream().anyMatch(column -> column.getSort() != null)
                ? found(List.of(Map.of("@timestamp", "2026-03-05T00:00:00.000Z")), true)
                : found(List.of(), false));

        final String window = checks.earliestWindow(steppingWorld.context(), dashboard().oldestFirst(), List.of(6L),
                "@timestamp", "web-v1");

        assertThat(window).isEqualTo("2026-02-06T00:00:00.000Z");
        assertThat(asked.getLast().columns().stream()
                .map(Column::getSort)
                .filter(sort -> sort != null)
                .map(Sort::getDirection)
                .toList()).containsExactly(Sort.SortDirection.ASCENDING);
    }

    @Test
    void onElasticsearchTheEarliestEventIsEsqlsMinElseFoundByStroomsSearches() {
        final ElasticEsql esql = Mockito.mock(ElasticEsql.class);
        final List<ElasticEsql.Request> queried = new ArrayList<>();
        Mockito.when(esql.query(Mockito.any())).thenAnswer(inv -> {
            queried.add(inv.getArgument(0));
            return ElasticEsql.Result.builder()
                    .columns(List.of(new ElasticEsql.Column("earliest", "date")))
                    .rows(List.of(List.of("2025-07-04T12:00:00.000Z")))
                    .build();
        });
        checks.setEsql(esql);
        final FakeIndex index = new FakeIndex();
        index.answer(indexSearches);
        index.docs.add(Map.of("StreamId", List.of("6"), "EventId", List.of("1"), "@timestamp",
                List.of("2026-01-10T00:00:00.000Z")));

        assertThat(checks.earliestWindow(steppingWorld.context(), dashboard().oldestFirst(), List.of(6L),
                "@timestamp", "web-v1")).isEqualTo(IndexChecks.windowStart(List.of("2025-07-04T12:00:00.000Z")));
        assertThat(queried.getFirst().pipeline()).isEqualTo("| STATS earliest = MIN(`@timestamp`)");
        assertThat(index.searched).isEmpty();
        // ES|QL refused: found by Stroom's searches.
        Mockito.when(esql.query(Mockito.any())).thenThrow(new ElasticEsql.Refusal(ElasticEsql.Reason.CLUSTER_TOO_OLD,
                "too old"));
        assertThat(checks.earliestWindow(steppingWorld.context(), dashboard().oldestFirst(), List.of(6L),
                "@timestamp", "web-v1")).isEqualTo(IndexChecks.windowStart(List.of("2026-01-10T00:00:00.000Z")));
        assertThat(index.searched).isNotEmpty();
    }

    // The time a search's @timestamp LESS_THAN term bounds it by, or null for none.
    private static String timeBound(final ExpressionItem item) {
        if (item instanceof final ExpressionOperator operator) {
            return NullSafe.list(operator.getChildren()).stream()
                    .map(TestIndexChecks::timeBound)
                    .filter(bound -> bound != null)
                    .findFirst()
                    .orElse(null);
        }
        final ExpressionTerm term = (ExpressionTerm) item;
        return "@timestamp".equals(term.getField()) && term.getCondition() == ExpressionTerm.Condition.LESS_THAN
                ? term.getValue()
                : null;
    }

    private Map<?, ?> documentsCheck(final List<EventsExpectations.ReadPart> partial) {
        return (Map<?, ?>) ((List<?>) checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(7L), 0,
                List.of(), null, 0, List.of(), "p", null, null, partial).get("checks")).getFirst();
    }

    @Test
    void aTimeRangeIsCountedFromTheEventsAndOneHoldingNoneProvesNothing() {
        // A time range given no expected count passed on 0 documents and counted towards passing.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "web", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated")));
        final List<String> records = List.of(timed("2026-10-11T08:00:00.000Z"), timed("2026-10-12T08:00:00.000Z"));
        final EventsExpectations.Sample sample = new EventsExpectations.Sample(plan, List.of(
                new EventsExpectations.Part(6L, 2, true, PlannedValues.of(plan, records))), List.of());
        final AtomicInteger held = new AtomicInteger(1);
        answer(probe -> found(List.of(Map.of("All", "all", "Count", counting(probe) && probe.expression()
                .getChildren().size() > 1
                ? String.valueOf(held.get())
                : "2")), true));
        events(Map.of(6L, 2L));

        final Map<?, ?> short1 = timeCheck(sample, "2026-10-01T00:00:00.000Z", "2026-10-31T00:00:00.000Z");
        assertThat(short1.get("expected")).isEqualTo(2L);
        assertThat(short1.get("returned")).isEqualTo(1L);
        assertThat(short1.get("pass")).isEqualTo(false);
        assertThat(String.valueOf(short1.get("why"))).contains("the Events hold 2");
        held.set(0);
        final Map<?, ?> none = timeCheck(sample, "2030-01-01T00:00:00.000Z", "2030-02-01T00:00:00.000Z");
        assertThat(none.get("expected")).isEqualTo(0L);
        assertThat(none.get("pass")).isEqualTo(true);
        assertThat(none.get("independent")).isEqualTo(false);
        assertThat(IndexChecks.independentPass(none)).isFalse();
    }

    private Map<?, ?> timeCheck(final EventsExpectations.Sample sample, final String from, final String to) {
        final Map<String, Object> range = new LinkedHashMap<>();
        range.put("field", "@timestamp");
        range.put("from", from);
        range.put("to", to);
        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(),
                List.of(6L), 2, List.of(), range, 0, List.of(), null, sample);
        return (Map<?, ?>) ((List<?>) result.get("checks")).get(1);
    }

    private static String timed(final String time) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>" + time + "</TimeCreated></EventTime>"
               + "</Event></Events>";
    }

    private static ToolCallContext session(final String id) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, id,
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .build();
    }

    private static List<Object> checked(final Map<String, Object> result) {
        final List<Object> checked = new ArrayList<>();
        ((List<?>) result.get("checks")).forEach(check -> checked.add(((Map<?, ?>) check).get("checked")));
        return checked;
    }

    @Test
    void waitingForTheIndexStopsWhenTheCountStopsMoving() {
        final AtomicInteger counted = new AtomicInteger();
        answer(probe -> {
            if (counting(probe)) {
                counted.incrementAndGet();
                return found(List.of(Map.of("All", "all", "Count", "2")), true);
            }
            return found(List.of(), true);
        });
        events(Map.of(6L, 3L));

        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L),
                3, List.of(), null, 6, List.of(), null);

        // Counted twice (2, then 2 again), not seven times.
        assertThat(result.get("passed")).isEqualTo(false);
        assertThat(slept).hasSize(1);
        assertThat(counted.get()).isEqualTo(2);
    }

    @Test
    void anExactValueOfSeveralValuesSaysToSearchOne() {
        answer(probe -> {
            if (counting(probe)) {
                return found(List.of(Map.of("All", "all", "Count", "3")), true);
            }
            return found(doing.getLast() != null && doing.getLast().contains("tags")
                    ? List.of()
                    : List.of(Map.of("StreamId", "6", "EventId", "1")), true);
        });
        events(Map.of(6L, 3L));

        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L),
                3, List.of(Map.of("field", "tags", "value", "retry, timeout")), null, 0, List.of(), null);

        final Map<?, ?> check = (Map<?, ?>) ((List<?>) result.get("checks")).get(1);
        assertThat(check.get("pass")).isEqualTo(false);
        assertThat((String) check.get("why")).contains("search one of them, e.g. 'retry'");
    }

    @Test
    void theDashboardsQuerySelectsTheStreamsVerified() {
        // Otherwise the -VERIFY dashboard has no stream term, so an index several feeds feed shows every feed's events.
        final DashboardConfig config = IndexChecks.dashboardConfig(WEB, List.of("user.name"), "@timestamp",
                "2026-09-01T00:00:00.000Z", List.of(7L, 9L));
        final QueryComponentSettings query = (QueryComponentSettings) config.getComponents().get(0).getSettings();

        assertThat(query.getExpression().getChildren()).containsExactly(IndexChecks.term("@timestamp",
                ExpressionTerm.Condition.BETWEEN, "2026-09-01T00:00:00.000Z,day()+1d"), IndexChecks.byStream(
                List.of(7L, 9L)));
        assertThat(IndexChecks.design(List.of("user.name"), "@timestamp", "x", List.of(7L, 9L)))
                .containsEntry("streams", "StreamId one of [7, 9] (the streams verified)");
        // Past the most terms: no stream term, as before.
        final List<Long> many = LongStream.rangeClosed(1, IndexChecks.MAX_STREAM_TERMS + 1)
                .boxed()
                .toList();
        final QueryComponentSettings wide = (QueryComponentSettings) IndexChecks.dashboardConfig(WEB,
                List.of("user.name"), "@timestamp", "2026-09-01T00:00:00.000Z", many).getComponents().get(0)
                .getSettings();
        assertThat(wide.getExpression().getChildren()).hasSize(1);
        assertThat(IndexChecks.design(List.of("user.name"), "@timestamp", "x", many)).doesNotContainKey("streams");
    }

    @Test
    void theDashboardIsLaidOutAsStroomsUiMakesIt() {
        final DashboardConfig config = IndexChecks.dashboardConfig(WEB, List.of("user.name", "StreamId"),
                "@timestamp", "2026-09-01T00:00:00.000Z");
        final List<ComponentConfig> components = config.getComponents();
        assertThat(components.stream().map(ComponentConfig::getType)).containsExactly("query", "table", "text");
        final QueryComponentSettings query = (QueryComponentSettings) components.get(0).getSettings();
        assertThat(query.getExpression().getChildren()).containsExactly(IndexChecks.term("@timestamp",
                ExpressionTerm.Condition.BETWEEN, "2026-09-01T00:00:00.000Z,day()+1d"));
        assertThat(query.getAutomate().isOpen()).isTrue();
        final TableComponentSettings table = (TableComponentSettings) components.get(1).getSettings();
        assertThat(table.getColumns().stream().map(Column::getName))
                .containsExactly("user.name", "@timestamp", "StreamId", "EventId");
        assertThat(table.getColumns().stream().map(Column::isVisible)).containsExactly(true, false, false, false);
        assertThat(table.getColumns().get(1).getSort().getDirection().name()).isEqualTo("DESCENDING");
        final TextComponentSettings text = (TextComponentSettings) components.get(2).getSettings();
        assertThat(text.getStreamIdField().getId()).isEqualTo(table.getColumns().get(2).getId());
        assertThat(config.getLayoutConstraints()).isNotNull();
        assertThat(IndexChecks.windowStart(List.of("2026-10-11T08:00:00.000Z", "not a time")))
                .isEqualTo("2026-10-04T00:00:00.000Z");
    }

    // An exact check of 'alice', which the Events and the index hold twice, its searches giving these errors.
    private Map<String, Object> exactAliceWarned(final List<String> errors) {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "web", "@timestamp", List.of(
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        final List<String> records = List.of(user("alice"), user("alice"), user("bob"));
        final EventsExpectations.Sample sample = new EventsExpectations.Sample(plan, List.of(
                new EventsExpectations.Part(6L, 3, true, PlannedValues.of(plan, records))), List.of());
        answer(probe -> {
            if (counting(probe)) {
                return found(List.of(Map.of("All", "all", "Count", "3")), true);
            }
            final List<Map<String, String>> rows = new ArrayList<>();
            rows.add(Map.of("StreamId", "6", "EventId", "1", "user.name", "alice"));
            rows.add(Map.of("StreamId", "6", "EventId", "2", "user.name", "alice"));
            return new Found(rows, errors, true);
        });
        events(Map.of(6L, 3L));
        return checks.runTestSearches(steppingWorld.context(), dashboard(), List.of(6L), 3,
                List.of(Map.of("field", "user.name", "value", "alice")), null, 0, List.of(), null, sample);
    }

    @Test
    void documentsTheEventsCantCountAreCountedButUnprovenNotFailed() {
        // drop_when over a stream longer than read: Stroom can't say how many documents there should be, so the
        // documents found are said, and neither pass nor fail the run.
        answer(probe -> counting(probe)
                ? found(List.of(Map.of("All", "all", "Count", "4")), true)
                : found(rows(1), true));
        events(Map.of(706L, 50_000L));

        final Map<String, Object> result = checks.runTestSearches(steppingWorld.context(), dashboard(),
                List.of(706L), 0, List.of(), null, 0, List.of(), null, null, "not counted from the Events: "
                                                                            + "stream 706 (longer than read)");

        final Map<?, ?> documents = (Map<?, ?>) ((List<?>) result.get("checks")).getFirst();
        assertThat(documents.get("returned")).isEqualTo(4L);
        assertThat(documents.get("independent")).isEqualTo(false);
        assertThat(String.valueOf(documents.get("unproven"))).contains("stream 706 (longer than read)");
        assertThat(documents.containsKey("expected")).isFalse();
        assertThat(result.get("passed")).isEqualTo(true);
    }

    private Dashboard dashboard() {
        return IndexChecks.Dashboard.of("d", "V", IndexChecks.dashboardConfig(WEB, List.of("user.name"),
                "@timestamp", null));
    }

    private void answer(final Function<Probe, Found> answer) {
        Mockito.when(indexSearches.search(any(), any(), anyInt(), any())).thenAnswer(inv -> {
            final Probe probe = inv.getArgument(1);
            asked.add(probe);
            doing.add(inv.getArgument(3));
            return answer.apply(probe);
        });
        Mockito.when(indexSearches.count(any(), any(), any())).thenCallRealMethod();
    }

    private void events(final Map<Long, Long> sizes) {
        Mockito.when(streamReader.fetch(anyLong(), anyLong(), Mockito.nullable(String.class))).thenAnswer(inv -> {
            final Long size = sizes.get((Long) inv.getArgument(0));
            return new Fetched("ACME", "Events", "", size != null, size, List.of(), List.of());
        });
    }

    private static boolean counting(final Probe probe) {
        return probe.columns().stream().map(Column::getName).toList().equals(List.of("All", "Count"));
    }

    private static Found found(final List<Map<String, String>> rows, final boolean complete) {
        return new Found(rows, List.of(), complete);
    }

    private static List<Map<String, String>> rows(final int n) {
        final List<Map<String, String>> rows = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            rows.add(Map.of("StreamId", "706", "EventId", String.valueOf(i)));
        }
        return rows;
    }

    private static Map<String, Object> check(final String name,
                                             final Map<String, String> spec,
                                             final List<Map<String, String>> rows) {
        final Map<String, Object> check = new LinkedHashMap<>();
        check.put("check", name);
        check.put("pass", true);
        check.put("_spec", spec);
        check.put("_rows", rows);
        return check;
    }

    private static void pauseMs(final long ms) {
        try {
            Thread.sleep(ms);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
