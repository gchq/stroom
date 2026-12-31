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

package stroom.query.common.v2;

import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.FlatResult;
import stroom.query.api.Format;
import stroom.query.api.ParamUtil;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.ResultRequest.Fetch;
import stroom.query.api.SearchRequest;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.TableSettings;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.util.json.JsonUtil;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class TestFlatResultCreator {

    private static final String COMPONENT_ID = "vis";

    private final ExpressionContext expressionContext = new ExpressionContext();
    private final TableSettings parent = table();
    private final TableSettings child = table();

    @Test
    void durationsAreMilliseconds() {
        final Column column = Column.builder().format(Format.DURATION).build();
        assertThat(FlatResultCreator.convert(column, ValDuration.create(1_500L))).isEqualTo(1_500D);
        assertThat(FlatResultCreator.convert(column, ValLong.create(1_500L))).isEqualTo(1_500D);
        assertThat(FlatResultCreator.convert(column, ValString.create("-1500ms"))).isEqualTo(-1_500D);
        // A period has no fixed length, so no milliseconds.
        assertThat(FlatResultCreator.convert(column, ValPeriod.create(0, 0, 1))).isNull();
        assertThat(FlatResultCreator.convert(column, ValDuration.create(Duration.ofDays(1)))).isEqualTo(86_400_000D);
        assertThat(FlatResultCreator.convert(column, ValString.create("soon"))).isNull();
        assertThat(FlatResultCreator.convert(column, ValNull.INSTANCE)).isNull();
        assertThat(FlatResultCreator.convert(column, ValErr.create("bad"))).isNull();
    }

    // A duration, which is not a number, is still given to a visualisation as a number of milliseconds.
    @Test
    void defaultFormats() {
        assertThat(FlatResultCreator.defaultFormat(ValDuration.create(1_500L))).isEqualTo(Format.DURATION);
        assertThat(FlatResultCreator.defaultFormat(ValDateTime.create(1_500L))).isEqualTo(Format.DATE_TIME);
        assertThat(FlatResultCreator.defaultFormat(ValLong.create(1_500L))).isEqualTo(Format.NUMBER);
        assertThat(FlatResultCreator.defaultFormat(ValString.create("soon"))).isEqualTo(Format.TEXT);
    }

    // A list has the format of its values, and one of text, of values of more than one kind, or JSON has none, so it
    // is given as an array or object rather than as text.
    @Test
    void defaultFormatsOfListsAndJson() {
        assertThat(FlatResultCreator.defaultFormat(ValList.create(Type.DATETIME, List.of(ValDateTime.create(0L)))))
                .isEqualTo(Format.DATE_TIME);
        assertThat(FlatResultCreator.defaultFormat(ValList.create(Type.LONG, List.of(ValLong.create(1L)))))
                .isEqualTo(Format.NUMBER);
        assertThat(FlatResultCreator.defaultFormat(ValList.create(Type.STRING, List.of(ValString.create("a")))))
                .isEqualTo(Format.GENERAL);
        assertThat(FlatResultCreator.defaultFormat(ValList.ofAny(List.of(ValString.create("a"), ValLong.create(1)))))
                .isEqualTo(Format.GENERAL);
        assertThat(FlatResultCreator.defaultFormat(ValJson.parse("{\"a\":1}"))).isEqualTo(Format.GENERAL);
    }

    // A visualisation is given a list as an array of its values, each converted as the column's format says, and
    // JSON as the object or array it holds; a format of text gives their text, as before.
    @Test
    void listsAndJsonForAVisualisation() throws Exception {
        final ValList strings = ValList.create(Type.STRING, Arrays.asList(ValString.create("a"), ValNull.INSTANCE));
        final ValList times = ValList.create(Type.DATETIME, List.of(ValDateTime.create(1_500L)));
        final Val json = ValJson.parse("{\"a\":[1,2.50],\"b\":\"x\"}");
        final Column general = Column.builder().format(Format.GENERAL).build();

        assertThat(FlatResultCreator.convert(general, strings)).isEqualTo(Arrays.asList("a", null));
        assertThat(FlatResultCreator.convert(Column.builder().format(Format.DATE_TIME).build(), times))
                .isEqualTo(List.of(1_500D));
        assertThat(FlatResultCreator.convert(Column.builder().format(Format.TEXT).build(), strings))
                .isEqualTo("['a', null]");
        assertThat(FlatResultCreator.convert(Column.builder().format(Format.TEXT).build(), json))
                .isEqualTo("{\"a\":[1,2.50],\"b\":\"x\"}");
        // Written as JSON, as a visualisation's data is
        assertThat(JsonUtil.writeValueAsString(FlatResultCreator.convert(general, json), false))
                .isEqualTo("{\"a\":[1,2.50],\"b\":\"x\"}");
        assertThat(JsonUtil.writeValueAsString(FlatResultCreator.convert(general,
                ValList.ofAny(List.of(ValLong.create(1), ValJson.parse("{\"c\":true}")))), false))
                .isEqualTo("[1,{\"c\":true}]");
    }

    // Those that are different must stay so, or their rows would be added together.
    @Test
    void durationGroups() {
        final Column column = Column.builder().format(Format.DURATION).build();
        assertThat(FlatResultCreator.convertGroup(column, ValDuration.create(1_500L))).isEqualTo(1_500D);
        assertThat(FlatResultCreator.convertGroup(column, ValLong.create(1_500L))).isEqualTo(1_500D);
        assertThat(FlatResultCreator.convertGroup(column, ValInteger.create(1_500))).isEqualTo(1_500D);
        assertThat(FlatResultCreator.convertGroup(column, ValDouble.create(1_500))).isEqualTo(1_500D);
        assertThat(FlatResultCreator.convertGroup(column, ValDouble.create(1.2))).isEqualTo(1.2);
        assertThat(FlatResultCreator.convertGroup(column, ValDouble.create(1e300))).isEqualTo(1e300);
        assertThat(FlatResultCreator.convertGroup(column, ValFloat.create(1.5F))).isEqualTo(1.5F);
        // Not a number, which would be a long duration.
        assertThat(FlatResultCreator.convertGroup(column, ValDateTime.create(5))).isEqualTo("1970-01-01T00:00:00.005Z");
        assertThat(FlatResultCreator.convertGroup(column, ValBoolean.create(true))).isEqualTo("true");
        assertThat(FlatResultCreator.convertGroup(column, ValErr.create("bad"))).isEqualTo("ERR: bad");
        for (final String text : List.of("1h", "60m", "soon", "later", "1500")) {
            assertThat(FlatResultCreator.convertGroup(column, ValString.create(text))).isEqualTo(text);
        }
        assertThat(FlatResultCreator.convertGroup(column, ValPeriod.create(0, 0, 1))).isEqualTo("P1D");
        assertThat(FlatResultCreator.convertGroup(column, ValNull.INSTANCE)).isNull();
        // Each value of a list is as a group of one value is
        assertThat(FlatResultCreator.convertGroup(column, ValList.ofAny(Arrays.asList(
                ValDuration.create(1_500L), ValString.create("soon"), ValNull.INSTANCE))))
                .isEqualTo(Arrays.asList(1_500D, "soon", null));
    }

    @Test
    void groupsOfOtherFormats() {
        assertThat(FlatResultCreator.convertGroup(
                Column.builder().format(Format.NUMBER).build(), ValString.create("60m"))).isEqualTo(3_600_000D);
        assertThat(FlatResultCreator.convertGroup(
                Column.builder().format(Format.TEXT).build(), ValLong.create(5))).isEqualTo("5");
        assertThat(FlatResultCreator.convertGroup(null, ValLong.create(5))).isEqualTo(5L);
    }

    @Test
    void otherFormats() {
        assertThat(FlatResultCreator.convert(
                Column.builder().format(Format.NUMBER).build(), ValDouble.create(1.5))).isEqualTo(1.5);
        assertThat(FlatResultCreator.convert(
                Column.builder().format(Format.TEXT).build(), ValDuration.create(1_500L))).isEqualTo("1s500ms");
        assertThat(FlatResultCreator.convert(
                Column.builder().format(Format.GENERAL).build(), ValDuration.create(1_500L))).isEqualTo(1_500L);
        assertThat(FlatResultCreator.convert(
                Column.builder().build(), ValString.create("1.5s"))).isEqualTo("1.5s");
    }

    // The same creator is used each time the result is asked for.
    @Test
    void testWarningDoesNotStopLaterResults() {
        final FlatResultCreator creator = create(errorConsumer ->
                errorConsumer.add(Severity.WARNING, () -> "a warning"));
        for (int i = 0; i < 3; i++) {
            final FlatResult result = createResult(creator);
            assertThat(result.getValues()).hasSize(1);
            assertThat(result.getStructure()).isNotEmpty();
            assertThat(result.getErrorMessages()).hasSize(1);
        }
    }

    // Only 100 messages are kept, so the warnings of earlier results must not leave no room for an error.
    @Test
    void testErrorAfterManyWarnings() {
        final AtomicInteger count = new AtomicInteger();
        final FlatResultCreator creator = create(errorConsumer -> {
            errorConsumer.add(Severity.WARNING, () -> "a warning");
            if (count.incrementAndGet() == 151) {
                throw new IllegalStateException("an error");
            }
        });
        for (int i = 0; i < 150; i++) {
            assertThat(createResult(creator).getErrorMessages()).hasSize(1);
        }
        for (int i = 0; i < 3; i++) {
            final FlatResult result = createResult(creator);
            assertThat(result.getValues()).isNullOrEmpty();
            assertThat(result.getErrorMessages().toString()).contains("an error");
        }
        // There was no point in trying again.
        assertThat(count.get()).isEqualTo(151);
    }

    @Test
    void testErrorStopsLaterResults() {
        final FlatResultCreator creator = create(errorConsumer ->
                errorConsumer.add(Severity.ERROR, () -> "an error"));
        assertThat(createResult(creator).getValues()).hasSize(1);
        final FlatResult result = createResult(creator);
        assertThat(result.getValues()).isNullOrEmpty();
        assertThat(result.getErrorMessages()).hasSize(1);
    }

    // A column with no format takes one from its first value, once, so a list of text, which has none, keeps it
    // when a later row has text.
    @Test
    void testDefaultFormatIsDecidedOnce() {
        final FlatResult result = createResult(create(errorConsumer -> {
        }), ValList.create(Type.STRING, List.of(ValString.create("a"), ValString.create("b"))),
                ValString.create("c"));

        assertThat(result.getValues()).extracting(row -> row.getLast())
                .containsExactly(List.of("a", "b"), "c");
        assertThat(result.getStructure().getLast().getFormat()).isEqualTo(Format.GENERAL);
    }

    private FlatResult createResult(final FlatResultCreator creator) {
        return createResult(creator, ValString.create("a"));
    }

    private FlatResult createResult(final FlatResultCreator creator, final Val... rows) {
        final MapDataStore parentStore = store(parent, new ErrorConsumerImpl());
        for (final Val row : rows) {
            parentStore.accept(Val.of(row));
        }
        return (FlatResult) creator.create(parentStore, ResultRequest.builder()
                .componentId(COMPONENT_ID)
                .addMappings(parent)
                .addMappings(child)
                .fetch(Fetch.ALL)
                .build());
    }

    private FlatResultCreator create(final Consumer<ErrorConsumer> onCreateChildStore) {
        final DataStoreFactory dataStoreFactory = Mockito.mock(DataStoreFactory.class);
        Mockito.when(dataStoreFactory.create(
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    final ErrorConsumer errorConsumer = invocation.getArgument(8);
                    onCreateChildStore.accept(errorConsumer);
                    return store(invocation.getArgument(4), errorConsumer);
                });
        return new FlatResultCreator(
                dataStoreFactory,
                new SearchRequest(
                        SearchRequestSource.createBasic(),
                        new QueryKey("test"),
                        Query.builder().build(),
                        null,
                        DateTimeSettings.builder().build(),
                        false),
                COMPONENT_ID,
                expressionContext,
                Map.of(),
                null,
                new ExpressionPredicateFactory(),
                Sizes.unlimited(),
                false,
                () -> Runnable::run);
    }

    private MapDataStore store(final TableSettings tableSettings, final ErrorConsumer errorConsumer) {
        final FieldIndex fieldIndex = new FieldIndex();
        return new MapDataStore(
                COMPONENT_ID,
                tableSettings,
                expressionContext,
                fieldIndex,
                Map.of(),
                DataStoreSettings.createBasicSearchResultStoreSettings(),
                errorConsumer,
                new ResultStoreMapConfig(),
                RowExpander.DEFAULT_MAX_ROWS_PER_EVENT,
                () -> Runnable::run);
    }

    private static TableSettings table() {
        return TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Value")
                        .name("Value")
                        .expression(ParamUtil.create("Value"))
                        .build())
                .build();
    }
}
