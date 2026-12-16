/*
 * Copyright 2024 Crown Copyright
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

import stroom.dashboard.shared.ValidateExpressionResult;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenErrorUtil;
import stroom.query.api.token.TokenException;
import stroom.query.common.v2.ConditionFields;
import stroom.query.common.v2.DataSourceFieldTypes;
import stroom.query.common.v2.ExpressionValidationException;
import stroom.query.common.v2.ExpressionValidator;
import stroom.query.language.filter.FieldProviderImpl;
import stroom.query.language.filter.QuickFilter;
import stroom.query.language.filter.QuickFilterPrintException;
import stroom.query.language.filter.QuickFilterPrinter;
import stroom.query.language.filter.SimpleStringExpressionParser.FieldProvider;
import stroom.query.shared.ExpressionResource;
import stroom.query.shared.FormatQuickFilterRequest;
import stroom.query.shared.FormatQuickFilterResult;
import stroom.query.shared.ParseQuickFilterRequest;
import stroom.query.shared.ParseQuickFilterResult;
import stroom.query.shared.ReadConditionRequest;
import stroom.query.shared.ReadConditionResult;
import stroom.query.shared.ValidateExpressionRequest;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@AutoLogged
public class ExpressionResourceImpl implements ExpressionResource {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ExpressionResourceImpl.class);

    private final Provider<DataSourceFieldTypes> dataSourceFieldTypesProvider;

    /// @param dataSourceFieldTypesProvider Gives the fields of a data source, that a condition is checked against.
    @Inject
    public ExpressionResourceImpl(final Provider<DataSourceFieldTypes> dataSourceFieldTypesProvider) {
        this.dataSourceFieldTypesProvider = dataSourceFieldTypesProvider;
    }

    @Override
    // No need to log a validation as it will be prior to the user actually doing the thing
    @AutoLogged(OperationType.UNLOGGED)
    public ValidateExpressionResult validate(final ValidateExpressionRequest request) {
        Objects.requireNonNull(request);
        final ExpressionValidator expressionValidator = new ExpressionValidator(
                request.getFields(),
                request.getDateTimeSettings());
        try {
            expressionValidator.validate(request.getExpressionItem());
            return ValidateExpressionResult.ok();
        } catch (final ExpressionValidationException e) {
            return ValidateExpressionResult.failed(e);
        }
    }

    @Override
    @AutoLogged(OperationType.UNLOGGED)
    public ParseQuickFilterResult parseQuickFilter(final ParseQuickFilterRequest request) {
        Objects.requireNonNull(request);
        try {
            return ParseQuickFilterResult.of(QuickFilter.parse(
                    request.getText(),
                    request.getDefaultFields(),
                    request.getQualifiedFields()));
        } catch (final TokenException e) {
            // Positional, so the dialog can say which token rather than just that something is
            // wrong. The same conversion the DAOs use for ResultPage.filterError.
            return ParseQuickFilterResult.failed(TokenErrorUtil.toTokenError(e));
        }
    }

    @Override
    // As validate, it is before the user does anything with it
    @AutoLogged(OperationType.UNLOGGED)
    public ReadConditionResult readCondition(final ReadConditionRequest request) {
        Objects.requireNonNull(request);
        if (request.getExpression() == null || request.getExpression().isBlank()) {
            return ReadConditionResult.failed("Must have a condition, written in StroomQL, as lowerCase(Feed) = 'x'");
        }
        final List<String> fields;
        try {
            fields = ConditionFields.fieldsOf(request.getExpression());
        } catch (final IllegalArgumentException e) {
            LOGGER.debug("Can't read the condition", e);
            return ReadConditionResult.failed(e.getMessage());
        }
        // The fields named, as a receipt rule's, else the data source's. A data source whose fields can't be found,
        // as one whose fields depend on its query, takes any.
        final Set<String> names = request.getFieldNames() != null
                ? Set.copyOf(request.getFieldNames())
                : dataSourceFieldTypesProvider.get().fieldsOf(request.getDataSource()).stream()
                        .map(QueryField::getFldName)
                        .collect(Collectors.toSet());
        if (request.getFieldNames() != null || !names.isEmpty()) {
            final String whose = request.getFieldNames() != null
                    ? "which isn't one of the fields here"
                    : "which the data source hasn't";
            for (final String field : fields) {
                if (!names.contains(field)) {
                    return ReadConditionResult.failed("The condition uses the field '" + field + "', " + whose);
                }
            }
        }
        return ReadConditionResult.read(fields);
    }

    @Override
    @AutoLogged(OperationType.UNLOGGED)
    public FormatQuickFilterResult formatQuickFilter(final FormatQuickFilterRequest request) {
        Objects.requireNonNull(request);
        try {
            final FieldProvider fieldProvider = new FieldProviderImpl(
                    request.getDefaultFields(),
                    request.getQualifiedFields());
            return FormatQuickFilterResult.of(QuickFilterPrinter.print(request.getExpression(), fieldProvider));
        } catch (final QuickFilterPrintException e) {
            return FormatQuickFilterResult.failed(e.getMessage());
        }
    }
}
