/*
 * Copyright 2023 Crown Copyright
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

package stroom.db.util;

import stroom.collection.api.CollectionService;
import stroom.db.util.ExpressionMapper.MultiConverter;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.meta.shared.MetaFields;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.datasource.QueryField;
import stroom.test.common.TestUtil;

import com.google.inject.Provider;
import io.vavr.Tuple;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
class TestTermHandler {

    private static final QueryField DOC_REF_FIELD = MetaFields.FEED;
    private static final QueryField TEXT_FIELD = MetaFields.TYPE;
    private static final QueryField ID_FIELD = MetaFields.ID;

    private static final Field<String> DOC_REF_DB_FIELD = DSL.field(DOC_REF_FIELD.getFldName(), String.class);
    private static final Field<String> TEXT_DB_FIELD = DSL.field(TEXT_FIELD.getFldName(), String.class);
    private static final Field<Long> ID_DB_FIELD = DSL.field(ID_FIELD.getFldName(), Long.class);
    private static final DocRef A_DOC_REF = DocRef.builder()
            .type(DOC_REF_FIELD.getDocRefType())
            .uuid("MyUUID")
            .name("MyName")
            .build();

    private static final DocRef A_FOLDER_DOC_REF = DocRef.builder()
            .type("Folder")
            .uuid("MyFolderUUID")
            .name("MyFolderName")
            .build();

    @Mock
    private WordListProvider wordListProviderMock;
    @Mock
    private CollectionService collectionServiceMock;
    @Mock
    private DocFinder docFinder;

    @Test
    void name() {
        final TermHandler<String> termHandler = getDocRefTermHandler(false);
//        termHandler.apply(E)
    }

    @TestFactory
    Stream<DynamicTest> testIdField() {
        Mockito.when(wordListProviderMock.getWords(Mockito.any()))
                .thenReturn(new String[]{"1", "2", "3", "4"});

        final TermHandler<Long> termHandler = getIdTermHandler(false);
        return TestUtil.buildDynamicTestStream()
                .withInputType(ExpressionTerm.class)
                .withOutputType(Condition.class)
                .withTestFunction(testCase ->
                        termHandler.apply(testCase.getInput()))
                .withSimpleEqualityAssertion()

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.EQUALS)
                                .value("123")
                                .build(),
                        ID_DB_FIELD.eq(123L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.EQUALS)
                                .value("")
                                .build(),
                        ID_DB_FIELD.isNull()) // Empty value

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.EQUALS)
                                .build(),
                        ID_DB_FIELD.isNull()) // Empty value

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.BETWEEN)
                                .value("1,3")
                                .build(),
                        ID_DB_FIELD.between(1L, 3L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IS_NULL)
                                .build(),
                        ID_DB_FIELD.isNull())

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IS_NOT_NULL)
                                .build(),
                        ID_DB_FIELD.isNotNull())

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.LESS_THAN)
                                .value("123")
                                .build(),
                        ID_DB_FIELD.lessThan(123L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.LESS_THAN_OR_EQUAL_TO)
                                .value("123")
                                .build(),
                        ID_DB_FIELD.lessOrEqual(123L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.GREATER_THAN)
                                .value("123")
                                .build(),
                        ID_DB_FIELD.greaterThan(123L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.GREATER_THAN_OR_EQUAL_TO)
                                .value("123")
                                .build(),
                        ID_DB_FIELD.greaterOrEqual(123L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IN)
                                .value("1,2,3,4")
                                .build(),
                        ID_DB_FIELD.in(1L, 2L, 3L, 4L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IN)
                                .value("1")
                                .build(),
                        ID_DB_FIELD.in(1L))

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IN)
                                .value("")
                                .build(),
                        DSL.falseCondition()) // Empty in list, so always false

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IN)
                                .build(),
                        DSL.falseCondition())

                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IN_DICTIONARY)
                                .value("1,2,3,4")
                                .docRef(A_DOC_REF)
                                .build(),
                        ID_DB_FIELD.in(1L, 2L, 3L, 4L))

                // An un-supported field, so ought to return DSL.falseCondition
                // though that is the same as 'in ()'
                .addCase(ExpressionTerm.builder()
                                .field(ID_FIELD.getFldName())
                                .condition(ExpressionTerm.Condition.IN_FOLDER)
                                .value("1")
                                .build(),
                        ID_DB_FIELD.in(Collections.emptyList()))

                .build();
    }

    @TestFactory
    Stream<DynamicTest> testDocRefField() {
        Mockito.when(docFinder.getName(Mockito.eq(A_DOC_REF)))
                .thenReturn(Optional.of(A_DOC_REF.getName()));

        Mockito.when(collectionServiceMock.getDescendants(
                        Mockito.any(),
                        Mockito.any()))
                .thenReturn(Set.of(A_DOC_REF));

        return TestUtil.buildDynamicTestStream()
                .withInputTypes(ExpressionTerm.class, boolean.class)
                .withOutputType(Condition.class)
                .withTestFunction(testCase -> {
                    final ExpressionTerm term = testCase.getInput()._1;
                    final Boolean useValues = testCase.getInput()._2;
                    final TermHandler<String> termHandler = getDocRefTermHandler(useValues);
                    return termHandler.apply(term);
                })
                .withSimpleEqualityAssertion()

                .addCase(Tuple.of(
                                ExpressionTerm.builder()
                                        .field(DOC_REF_FIELD.getFldName())
                                        .condition(ExpressionTerm.Condition.EQUALS)
                                        .value(A_DOC_REF.getUuid())
                                        .build(),
                                false),
                        DOC_REF_DB_FIELD.eq(A_DOC_REF.getUuid()))

                .addCase(Tuple.of(
                                ExpressionTerm.builder()
                                        .field(DOC_REF_FIELD.getFldName())
                                        .condition(ExpressionTerm.Condition.IS_DOC_REF)
                                        .docRef(A_DOC_REF)
                                        .build(),
                                true),
                        DOC_REF_DB_FIELD.eq(A_DOC_REF.getName()))

                .addCase(Tuple.of(
                                ExpressionTerm.builder()
                                        .field(DOC_REF_FIELD.getFldName())
                                        .condition(ExpressionTerm.Condition.IS_DOC_REF)
                                        .docRef(A_DOC_REF)
                                        .build(),
                                false),
                        DOC_REF_DB_FIELD.eq(A_DOC_REF.getUuid()))

                .addCase(Tuple.of(
                                ExpressionTerm.builder()
                                        .field(DOC_REF_FIELD.getFldName())
                                        .condition(ExpressionTerm.Condition.IN_FOLDER)
                                        .docRef(A_FOLDER_DOC_REF)
                                        .build(),
                                true),
                        DOC_REF_DB_FIELD.in(A_DOC_REF.getName()))
                .build();
    }


    // A typed term on text compares it exactly, by its bytes, beside the comparison the column's index is used for, and
    // reads a `*` as itself.
    @Test
    void typedTextIsComparedExactly() {
        final TermHandler<String> termHandler = textTermHandler(MultiConverter.wrapConverter(value -> value));

        assertThat(termHandler.apply(typed(ExpressionTerm.Condition.EQUALS, "'a*'")).toString())
                .contains("= 'a*'")
                .contains("cast(Type as binary) = cast('a*' as binary)")
                .doesNotContain("like");
        assertThat(termHandler.apply(typed(ExpressionTerm.Condition.EQUALS, "''")).toString())
                .contains("cast(Type as binary) = cast('' as binary)");
    }

    // != is true only for a value that is none of them.
    @Test
    void typedNotEqualsIsAValueNoneEqual() {
        final TermHandler<String> termHandler = textTermHandler(MultiConverter.wrapConverter(value -> value));

        assertThat(termHandler.apply(typed(ExpressionTerm.Condition.NOT_EQUALS, "'a'")).toString())
                .contains("Type is not null")
                .contains("not (")
                .contains("cast(Type as binary) = cast('a' as binary)");
    }

    // Text is ordered by its bytes, which are in the order of its code points.
    @Test
    void typedTextIsOrderedByItsBytes() {
        final TermHandler<String> termHandler = textTermHandler(MultiConverter.wrapConverter(value -> value));

        assertThat(termHandler.apply(typed(ExpressionTerm.Condition.LESS_THAN, "'B'")).toString())
                .contains("cast(Type as binary) < cast('B' as binary)");
    }

    // A number is compared as before, as it is exact.
    @Test
    void typedNumberIsComparedAsBefore() {
        final TermHandler<Long> termHandler = getIdTermHandler(false);

        assertThat(termHandler.apply(ExpressionTerm.builder()
                .field(ID_FIELD.getFldName())
                .condition(ExpressionTerm.Condition.EQUALS)
                .literal("5")
                .build())).isEqualTo(ID_DB_FIELD.eq(5L));
    }

    // A converter that looks names up keeps, for a typed term, only those that are exactly its values.
    @Test
    void byNameKeepsTheExactNamesOfATypedTerm() {
        final MultiConverter<Integer> converter = MultiConverter.byName(names ->
                List.of(Map.entry("Apple", 1), Map.entry("apple", 2), Map.entry("apple pie", 3)));

        assertThat(converter.apply(List.of("apple*"))).containsExactly(1, 2, 3);
        assertThat(converter.applyExactly(List.of("apple"))).containsExactly(2);
        assertThat(converter.applyExactly(List.of("apple*"))).isEmpty();
    }

    // A converter with its own exact lookup gives an untyped term's values as it did, as from a cache, and a typed
    // term's by the names as they are stored.
    @Test
    void byNameWithAnExactLookupUsesItForATypedTerm() {
        final MultiConverter<Integer> converter = MultiConverter.byName(
                names -> List.of(7),
                names -> List.of(Map.entry("TEST1", 1)));

        assertThat(converter.apply(List.of("test1"))).containsExactly(7);
        assertThat(converter.applyExactly(List.of("test1"))).isEmpty();
        assertThat(converter.applyExactly(List.of("TEST1"))).containsExactly(1);
    }

    // A converter with an exact one uses it for a typed term, which keeps an empty value.
    @Test
    void wrappedConverterUsesItsExactConverter() {
        final MultiConverter<String> converter = MultiConverter.wrapConverter(
                value -> value.toUpperCase(),
                value -> "Locked".equals(value)
                        ? "LOCKED"
                        : null);

        assertThat(converter.apply(List.of("locked", ""))).containsExactly("LOCKED");
        assertThat(converter.applyExactly(List.of("locked"))).isEmpty();
        assertThat(converter.applyExactly(List.of("Locked"))).containsExactly("LOCKED");
        assertThat(MultiConverter.wrapConverter(value -> value).applyExactly(List.of(""))).containsExactly("");
    }

    // A quick filter's text that contains, starts, ends or equals is compared as well in a collation that has
    // accents, beside the column's own, which may ignore them
    @Test
    void quickFilterTextIsComparedWithAccents() {
        final TermHandler<String> termHandler = textTermHandler(MultiConverter.wrapConverter(value -> value));
        for (final ExpressionTerm.Condition condition : List.of(
                ExpressionTerm.Condition.CONTAINS,
                ExpressionTerm.Condition.STARTS_WITH,
                ExpressionTerm.Condition.ENDS_WITH,
                ExpressionTerm.Condition.EQUALS)) {
            final ExpressionTerm term = ExpressionTerm.builder()
                    .field(TEXT_FIELD.getFldName())
                    .condition(condition)
                    .value("café")
                    .build();
            final Condition plain = termHandler.apply(term);
            final Condition quickFilter = termHandler.applyQuickFilter(term);
            assertThat(plain.toString())
                    .describedAs("%s", condition)
                    .doesNotContain("collate");
            assertThat(quickFilter.toString())
                    .describedAs("%s", condition)
                    .startsWith("(")
                    .contains("collate utf8mb4_0900_as_ci");
        }
    }

    // A column whose collation has case is compared without it by a quick filter's equals, as by its contains
    @Test
    void quickFilterEqualsIgnoresCaseOfACaseSensitiveColumn() {
        final TermHandler<String> termHandler = new TermHandler<>(
                TEXT_FIELD,
                TEXT_DB_FIELD,
                MultiConverter.wrapConverter(value -> value),
                new MockProviderImpl<>(wordListProviderMock),
                new MockProviderImpl<>(collectionServiceMock),
                new MockProviderImpl<>(docFinder),
                false,
                true);
        for (final String value : List.of("MyFeed", "My*")) {
            final ExpressionTerm term = ExpressionTerm.builder()
                    .field(TEXT_FIELD.getFldName())
                    .condition(ExpressionTerm.Condition.EQUALS)
                    .value(value)
                    .build();
            assertThat(termHandler.applyQuickFilter(term).toString())
                    .describedAs(value)
                    .contains("lower(")
                    .contains(value.toLowerCase(Locale.ROOT).replace("*", "%"));
        }
    }

    // Other conditions, typed terms and fields that aren't text are as they are anywhere else
    @Test
    void quickFilterOtherwiseIsAsAnyTerm() {
        final TermHandler<String> termHandler = textTermHandler(MultiConverter.wrapConverter(value -> value));
        final ExpressionTerm regex = ExpressionTerm.builder()
                .field(TEXT_FIELD.getFldName())
                .condition(ExpressionTerm.Condition.MATCHES_REGEX)
                .value("caf.")
                .build();
        assertThat(termHandler.applyQuickFilter(regex)).isEqualTo(termHandler.apply(regex));

        final TermHandler<Long> idTermHandler = getIdTermHandler(false);
        final ExpressionTerm id = ExpressionTerm.builder()
                .field(ID_FIELD.getFldName())
                .condition(ExpressionTerm.Condition.EQUALS)
                .value("123")
                .build();
        assertThat(idTermHandler.applyQuickFilter(id)).isEqualTo(idTermHandler.apply(id));
    }

    private TermHandler<String> textTermHandler(final MultiConverter<String> converter) {
        return new TermHandler<>(
                TEXT_FIELD,
                TEXT_DB_FIELD,
                converter,
                new MockProviderImpl<>(wordListProviderMock),
                new MockProviderImpl<>(collectionServiceMock),
                new MockProviderImpl<>(docFinder),
                false,
                false);
    }

    private static ExpressionTerm typed(final ExpressionTerm.Condition condition, final String literal) {
        return ExpressionTerm.builder().field(TEXT_FIELD.getFldName()).condition(condition).literal(literal).build();
    }

    TermHandler<String> getDocRefTermHandler(final boolean useName) {
        return new TermHandler<>(
                DOC_REF_FIELD,
                DSL.field(DOC_REF_FIELD.getFldName(), String.class),
                values -> values,
                new MockProviderImpl<>(wordListProviderMock),
                new MockProviderImpl<>(collectionServiceMock),
                new MockProviderImpl<>(docFinder),
                useName,
                false);
    }

    TermHandler<Long> getIdTermHandler(final boolean useName) {
        return new TermHandler<>(
                ID_FIELD,
                DSL.field(ID_FIELD.getFldName(), Long.class),
                MultiConverter.wrapConverter(Long::parseLong),
                new MockProviderImpl<>(wordListProviderMock),
                new MockProviderImpl<>(collectionServiceMock),
                new MockProviderImpl<>(docFinder),
                useName,
                false);
    }

    /**
     * Mock Provider to wrap an object with a Provider so we can pass it into the StoreImpl.
     * Not a true provider as it always returns the same object.
     */
    private static class MockProviderImpl<T> implements Provider<T> {

        private final T provided;

        public MockProviderImpl(final T provided) {
            this.provided = provided;
        }

        @Override
        public T get() {
            return provided;
        }
    }
}
