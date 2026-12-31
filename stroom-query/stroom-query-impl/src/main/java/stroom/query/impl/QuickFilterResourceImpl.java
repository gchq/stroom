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

package stroom.query.impl;

import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenErrorUtil;
import stroom.query.api.token.TokenException;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.ValueFunctionFactoriesImpl;
import stroom.query.language.filter.FieldProviderImpl;
import stroom.quickfilter.shared.QuickFilterResource;
import stroom.quickfilter.shared.QuickFilterRowsRequest;
import stroom.quickfilter.shared.QuickFilterRowsResult;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.ws.rs.BadRequestException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/// Filters rows that only the browser has, as every quick filter is read. Nothing is logged, as the rows are what
/// the browser already shows the user.
@AutoLogged(OperationType.UNLOGGED)
public class QuickFilterResourceImpl implements QuickFilterResource {

    private final Provider<ExpressionPredicateFactory> expressionPredicateFactoryProvider;

    @Inject
    QuickFilterResourceImpl(final Provider<ExpressionPredicateFactory> expressionPredicateFactoryProvider) {
        this.expressionPredicateFactoryProvider = expressionPredicateFactoryProvider;
    }

    @Override
    public QuickFilterRowsResult filter(final QuickFilterRowsRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.getRows().size() > MAX_ROWS) {
            throw new BadRequestException("A quick filter can filter at most " + MAX_ROWS + " rows");
        }
        return filter(request, expressionPredicateFactoryProvider.get());
    }

    /// Says which rows match a quick filter, every field being text that may have several values, which a term
    /// matches where it matches any of them.
    ///
    /// @param request                    The text of the filter, the list's fields and its rows.
    /// @param expressionPredicateFactory Reads and works out the filter.
    /// @return The indexes of the rows that match, or the mistake in the filter, with none.
    static QuickFilterRowsResult filter(final QuickFilterRowsRequest request,
                                        final ExpressionPredicateFactory expressionPredicateFactory) {
        final List<Map<String, List<String>>> rows = request.getRows();
        if (NullSafe.isBlankString(request.getFilter())) {
            return new QuickFilterRowsResult(allIndexes(rows.size()), null);
        }
        final List<QueryField> defaultFields = request.getDefaultFields()
                .stream()
                .map(QueryField::createUiText)
                .toList();
        final List<QueryField> fields = request.getFields()
                .stream()
                .map(QueryField::createUiText)
                .toList();
        final ValueFunctionFactoriesImpl<Map<String, List<String>>> values = new ValueFunctionFactoriesImpl<>();
        for (final String field : request.getFields()) {
            values.putTexts(field, row -> NullSafe.list(row.get(field)));
        }

        final AtomicReference<TokenException> mistake = new AtomicReference<>();
        final Predicate<Map<String, List<String>>> predicate = expressionPredicateFactory.create(
                request.getFilter(),
                new FieldProviderImpl(defaultFields, fields),
                values,
                DateTimeSettings.builder().build(),
                mistake::set);
        if (mistake.get() != null) {
            return new QuickFilterRowsResult(List.of(), TokenErrorUtil.toTokenError(mistake.get()));
        }

        final List<Integer> matches = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            if (predicate.test(NullSafe.map(rows.get(i)))) {
                matches.add(i);
            }
        }
        return new QuickFilterRowsResult(matches, null);
    }

    private static List<Integer> allIndexes(final int size) {
        final List<Integer> indexes = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            indexes.add(i);
        }
        return indexes;
    }
}
