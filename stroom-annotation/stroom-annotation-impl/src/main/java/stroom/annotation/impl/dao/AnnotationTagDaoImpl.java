/*
 * Copyright 2025 Crown Copyright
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

package stroom.annotation.impl.dao;

import stroom.annotation.impl.AnnotationTagDao;
import stroom.annotation.impl.db.AnnotationDbConnProvider;
import stroom.annotation.shared.AnnotationTag;
import stroom.annotation.shared.AnnotationTagFields;
import stroom.annotation.shared.AnnotationTagType;
import stroom.annotation.shared.CreateAnnotationTagRequest;
import stroom.annotation.shared.FindAnnotationTagCriteria;
import stroom.db.util.ExpressionMapper;
import stroom.db.util.ExpressionMapperFactory;
import stroom.db.util.JooqUtil;
import stroom.db.util.JooqUtil.BooleanOperator;
import stroom.query.api.ConditionalFormattingStyle;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.token.TokenErrorUtil;
import stroom.query.api.token.TokenException;
import stroom.query.language.filter.QuickFilter;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Clearable;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.PageResponse;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.jooq.impl.DSL;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

import static stroom.annotation.impl.db.jooq.tables.AnnotationTag.ANNOTATION_TAG;
import static stroom.annotation.impl.db.jooq.tables.AnnotationTagLink.ANNOTATION_TAG_LINK;

// Make this a singleton so we don't keep recreating the mappers.
@Singleton
class AnnotationTagDaoImpl implements AnnotationTagDao, Clearable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AnnotationTagDaoImpl.class);

    private final AnnotationDbConnProvider connectionProvider;
    private final ExpressionMapper expressionMapper;

    @Inject
    AnnotationTagDaoImpl(final AnnotationDbConnProvider connectionProvider,
                         final ExpressionMapperFactory expressionMapperFactory) {
        this.connectionProvider = connectionProvider;
        this.expressionMapper = createExpressionMapper(expressionMapperFactory);
    }

    public Optional<AnnotationTag> load(final int id) {
        return JooqUtil.contextResult(connectionProvider, context -> context
                .select(ANNOTATION_TAG.ID,
                        ANNOTATION_TAG.UUID,
                        ANNOTATION_TAG.TYPE_ID,
                        ANNOTATION_TAG.NAME,
                        ANNOTATION_TAG.STYLE_ID,
                        ANNOTATION_TAG.TAG_TEXT)
                .from(ANNOTATION_TAG)
                .where(ANNOTATION_TAG.ID.eq(id))
                .fetchOptional(this::mapToAnnotationTag));
    }

    private ExpressionMapper createExpressionMapper(final ExpressionMapperFactory expressionMapperFactory) {
        final ExpressionMapper expressionMapper = expressionMapperFactory.create();

        // Direct fields
        expressionMapper.map(AnnotationTagFields.ID_FIELD, ANNOTATION_TAG.ID, Integer::valueOf);
        expressionMapper.map(AnnotationTagFields.UUID_FIELD, ANNOTATION_TAG.UUID, value -> value);
        expressionMapper.map(AnnotationTagFields.NAME_FIELD, ANNOTATION_TAG.NAME, value -> value);
        expressionMapper.map(AnnotationTagFields.TYPE_ID_FIELD, ANNOTATION_TAG.TYPE_ID, AnnotationTagDaoImpl::typeId,
                AnnotationTagDaoImpl::exactTypeId);

        return expressionMapper;
    }

    // The type of a name, ignoring case, or null if there is none.
    private static Byte typeId(final String value) {
        try {
            return NullSafe.get(value,
                    String::toUpperCase,
                    AnnotationTagType::valueOf,
                    AnnotationTagType::getPrimitiveValue);
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
        }
        return null;
    }

    // The type of exactly the name a row shows, or null if there is none.
    private static Byte exactTypeId(final String displayValue) {
        for (final AnnotationTagType type : AnnotationTagType.values()) {
            if (type.getDisplayValue().equals(displayValue)) {
                return type.getPrimitiveValue();
            }
        }
        return null;
    }

    @Override
    public AnnotationTag createAnnotationTag(final CreateAnnotationTagRequest request) {
        return JooqUtil.transactionResult(connectionProvider, context -> {
            // Check a tag with the same type and name already exists.
            final Optional<AnnotationTag> existing = context
                    .select(ANNOTATION_TAG.ID,
                            ANNOTATION_TAG.UUID,
                            ANNOTATION_TAG.TYPE_ID,
                            ANNOTATION_TAG.NAME,
                            ANNOTATION_TAG.STYLE_ID,
                            ANNOTATION_TAG.TAG_TEXT)
                    .from(ANNOTATION_TAG)
                    .where(ANNOTATION_TAG.TYPE_ID.eq(request.getType().getPrimitiveValue()))
                    .and(ANNOTATION_TAG.NAME.eq(request.getName()))
                    .limit(1)
                    .fetchOptional()
                    .map(this::mapToAnnotationTag);

            if (existing.isPresent()) {
                context
                        .update(ANNOTATION_TAG)
                        .set(ANNOTATION_TAG.DELETED, false)
                        .set(ANNOTATION_TAG.TAG_TEXT, request.getTagText())
                        .where(ANNOTATION_TAG.ID.eq(existing.get().getId()))
                        .execute();
                return existing.get().copy().tagText(request.getTagText()).build();
            }

            // Insert a new tag.
            final String uuid = UUID.randomUUID().toString();
            final Integer id = context
                    .insertInto(ANNOTATION_TAG,
                            ANNOTATION_TAG.UUID,
                            ANNOTATION_TAG.TYPE_ID,
                            ANNOTATION_TAG.NAME,
                            ANNOTATION_TAG.TAG_TEXT)
                    .values(uuid,
                            request.getType().getPrimitiveValue(),
                            request.getName(),
                            request.getTagText())
                    .returning(ANNOTATION_TAG.ID)
                    .fetchOne(ANNOTATION_TAG.ID);
            return AnnotationTag.builder()
                    .id(id)
                    .uuid(uuid)
                    .type(request.getType())
                    .name(request.getName())
                    .tagText(request.getTagText())
                    .build();
        });
    }

    @Override
    public AnnotationTag updateAnnotationTag(final AnnotationTag annotationTag) {
        JooqUtil.transaction(connectionProvider, context -> {
            checkNameIsFree(context, annotationTag);
            context
                    .update(ANNOTATION_TAG)
                    .set(ANNOTATION_TAG.NAME, annotationTag.getName())
                    .set(ANNOTATION_TAG.STYLE_ID,
                            NullSafe.get(annotationTag.getStyle(), ConditionalFormattingStyle::getPrimitiveValue))
                    .set(ANNOTATION_TAG.TAG_TEXT, annotationTag.getTagText())
                    .where(ANNOTATION_TAG.UUID.eq(annotationTag.getUuid()))
                    .execute();
        });
        return annotationTag;
    }

    // Deleted tags keep their name, as creating a tag of that name restores them, so a rename must not take
    // the name of another tag of the same type, deleted or not. The lookup uses the column's collation, so it
    // matches names the same way the unique index does.
    private void checkNameIsFree(final DSLContext context, final AnnotationTag annotationTag) {
        final Byte typeId = context
                .select(ANNOTATION_TAG.TYPE_ID)
                .from(ANNOTATION_TAG)
                .where(ANNOTATION_TAG.UUID.eq(annotationTag.getUuid()))
                .fetchOne(ANNOTATION_TAG.TYPE_ID);
        if (typeId == null) {
            return;
        }
        final Optional<Boolean> otherTagDeleted = context
                .select(ANNOTATION_TAG.DELETED)
                .from(ANNOTATION_TAG)
                .where(ANNOTATION_TAG.TYPE_ID.eq(typeId))
                .and(ANNOTATION_TAG.NAME.eq(annotationTag.getName()))
                .and(ANNOTATION_TAG.UUID.ne(annotationTag.getUuid()))
                .limit(1)
                .fetchOptional(ANNOTATION_TAG.DELETED);
        if (otherTagDeleted.isPresent()) {
            final String name = annotationTag.getName();
            if (otherTagDeleted.get()) {
                throw new RuntimeException(LogUtil.message(
                        "A deleted tag is called '{}'. Create a tag called '{}' to restore it, "
                        + "or choose another name.", name, name));
            }
            throw new RuntimeException(LogUtil.message("A tag called '{}' already exists.", name));
        }
    }

    @Override
    public Boolean deleteAnnotationTag(final AnnotationTag annotationTag) {
        return JooqUtil.contextResult(connectionProvider, context -> context
                .update(ANNOTATION_TAG)
                .set(ANNOTATION_TAG.DELETED, true)
                .where(ANNOTATION_TAG.UUID.eq(annotationTag.getUuid()))
                .execute()) > 0;
    }

    public ResultPage<AnnotationTag> findAnnotationTags(final FindAnnotationTagCriteria request) {
        return findAnnotationTags(request, uuid -> true);
    }

    @Override
    public ResultPage<AnnotationTag> findAnnotationTags(final FindAnnotationTagCriteria request,
                                                        final Predicate<String> uuidPredicate) {
        final long offset = NullSafe.getOrElse(
                request,
                FindAnnotationTagCriteria::getPageRequest,
                PageRequest::getOffset,
                0);
        final int length = NullSafe.getOrElse(
                request,
                FindAnnotationTagCriteria::getPageRequest,
                PageRequest::getLength,
                Integer.MAX_VALUE);
        final long maxPos = offset + length;

        final Condition condition;
        try {
            // The type is a structural constraint applied here, not something the filter can
            // reach - see FindAnnotationTagCriteria. The user's text can only narrow within it.
            final Condition typeCondition = NullSafe.getOrElseGet(
                    request.getType(),
                    type -> ANNOTATION_TAG.TYPE_ID.eq(type.getPrimitiveValue()),
                    DSL::trueCondition);
            final ExpressionOperator quickFilter = QuickFilter.parse(
                    request.getQuickFilter(),
                    AnnotationTagFields.QUICK_FILTER_DEFAULT_FIELDS,
                    AnnotationTagFields.QUICK_FILTER_FIELDS);
            condition = quickFilter == null
                    ? typeCondition
                    : typeCondition.and(expressionMapper.applyQuickFilter(quickFilter));
        } catch (final TokenException e) {
            // Debounced filter - match nothing and say why rather than erroring at the user
            // mid-keystroke. See ResultPage.filterError.
            LOGGER.debug(e::getMessage, e);
            return ResultPage.emptyWithFilterError(TokenErrorUtil.toTokenError(e));
        }
        final List<AnnotationTag> list = new ArrayList<>();
        final AtomicLong count = new AtomicLong();
        JooqUtil.context(connectionProvider, context -> context
                .select(ANNOTATION_TAG.ID,
                        ANNOTATION_TAG.UUID,
                        ANNOTATION_TAG.TYPE_ID,
                        ANNOTATION_TAG.NAME,
                        ANNOTATION_TAG.STYLE_ID,
                        ANNOTATION_TAG.TAG_TEXT)
                .from(ANNOTATION_TAG)
                .where(ANNOTATION_TAG.DELETED.isFalse())
                .and(condition)
                .stream()
                .forEach(record -> {
                    final AnnotationTag annotationTag = mapToAnnotationTag(record);
                    if (uuidPredicate.test(annotationTag.getUuid())) {
                        final long pos = count.getAndIncrement();
                        if (pos >= offset && pos < maxPos) {
                            list.add(annotationTag);
                        }
                    }
                }));
        return new ResultPage<>(list, PageResponse
                .builder()
                .offset(offset)
                .length(list.size())
                .total(count.get())
                .exact(true)
                .build());
    }

    @Override
    public Optional<AnnotationTag> findAnnotationTag(final AnnotationTagType annotationTagType, final String name) {
        if (NullSafe.isBlankString(name)) {
            return Optional.empty();
        }

        return JooqUtil.contextResult(connectionProvider, context -> context
                        .select(ANNOTATION_TAG.ID,
                                ANNOTATION_TAG.UUID,
                                ANNOTATION_TAG.TYPE_ID,
                                ANNOTATION_TAG.NAME,
                                ANNOTATION_TAG.STYLE_ID,
                                ANNOTATION_TAG.TAG_TEXT)
                        .from(ANNOTATION_TAG)
                        .where(ANNOTATION_TAG.TYPE_ID.eq(annotationTagType.getPrimitiveValue()))
                        .and(ANNOTATION_TAG.NAME.eq(name))
                        .and(ANNOTATION_TAG.DELETED.isFalse())
                        .limit(1)
                        .fetchOptional())
                .map(this::mapToAnnotationTag);
    }

    AnnotationTag mapToAnnotationTag(final Record record) {
        return AnnotationTag
                .builder()
                .id(record.get(ANNOTATION_TAG.ID))
                .uuid(record.get(ANNOTATION_TAG.UUID))
                .type(AnnotationTagType.PRIMITIVE_VALUE_CONVERTER
                        .fromPrimitiveValue(record.get(ANNOTATION_TAG.TYPE_ID)))
                .name(record.get(ANNOTATION_TAG.NAME))
                .style(ConditionalFormattingStyle.PRIMITIVE_VALUE_CONVERTER
                        .fromPrimitiveValue(record.get(ANNOTATION_TAG.STYLE_ID)))
                .tagText(record.get(ANNOTATION_TAG.TAG_TEXT))
                .build();
    }

    @Override
    public void clear() {
        JooqUtil.context(connectionProvider, context -> context.deleteFrom(ANNOTATION_TAG_LINK).execute());
        JooqUtil.context(connectionProvider, context -> context.deleteFrom(ANNOTATION_TAG).execute());
    }

    /// Finds the tags of a type of some names, which may have wildcards, each with its id.
    ///
    /// @param annotationTagType The type of the tags.
    /// @param wildCardedNames   The names.
    /// @return Each name found, with its id.
    public List<Map.Entry<String, Integer>> findNamed(final AnnotationTagType annotationTagType,
                                                      final List<String> wildCardedNames) {
        if (NullSafe.isEmptyCollection(wildCardedNames)) {
            return List.of();
        }
        final Condition condition = JooqUtil.createWildCardedStringsCondition(
                ANNOTATION_TAG.NAME, wildCardedNames, true, BooleanOperator.OR);
        return JooqUtil.contextResult(connectionProvider, context -> context
                .select(ANNOTATION_TAG.NAME, ANNOTATION_TAG.ID)
                .from(ANNOTATION_TAG)
                .where(condition)
                .and(ANNOTATION_TAG.TYPE_ID.eq(annotationTagType.getPrimitiveValue()))
                .fetch(r -> Map.entry(r.value1(), r.value2())));
    }

    public List<Integer> getIds(final AnnotationTagType annotationTagType,
                                final List<String> wildCardedTypeNames) {
        if (NullSafe.isEmptyCollection(wildCardedTypeNames)) {
            return Collections.emptyList();
        }
        return find(annotationTagType, wildCardedTypeNames);
    }

    private List<Integer> find(final AnnotationTagType annotationTagType,
                               final List<String> wildCardedNames) {
        if (NullSafe.isEmptyCollection(wildCardedNames)) {
            return Collections.emptyList();
        }

        return fetchWithWildCards(annotationTagType, wildCardedNames).stream().toList();
    }

    private Set<Integer> fetchWithWildCards(final AnnotationTagType annotationTagType,
                                            final List<String> wildCardedTypeNames) {
        final Condition condition = JooqUtil.createWildCardedStringsCondition(
                ANNOTATION_TAG.NAME, wildCardedTypeNames, true, BooleanOperator.OR);

        return JooqUtil.contextResult(connectionProvider, context -> context
                .select(ANNOTATION_TAG.NAME, ANNOTATION_TAG.ID)
                .from(ANNOTATION_TAG)
                .where(condition)
                .and(ANNOTATION_TAG.TYPE_ID.eq(annotationTagType.getPrimitiveValue()))
                .fetchSet(ANNOTATION_TAG.ID));
    }
}
