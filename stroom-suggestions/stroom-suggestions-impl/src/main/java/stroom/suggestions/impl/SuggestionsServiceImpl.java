/*
 * Copyright 2020 Crown Copyright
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

package stroom.suggestions.impl;

import stroom.query.common.v2.DataSourceFieldTypes;
import stroom.query.common.v2.FieldParamLiterals;
import stroom.query.shared.FetchFieldValuesRequest;
import stroom.query.shared.FetchSuggestionsRequest;
import stroom.query.shared.FieldValues;
import stroom.query.shared.Suggestions;
import stroom.security.api.SecurityContext;
import stroom.suggestions.api.SuggestionsQueryHandler;
import stroom.suggestions.api.SuggestionsService;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;

@Singleton
@SuppressWarnings("unused")
public class SuggestionsServiceImpl implements SuggestionsService {

    private static final Logger LOGGER = LoggerFactory.getLogger(SuggestionsServiceImpl.class);

    private final Map<String, Provider<SuggestionsQueryHandler>> providerMap;
    private final SecurityContext securityContext;
    private final DataSourceFieldTypes dataSourceFieldTypes;

    @Inject
    SuggestionsServiceImpl(
            final Map<String, Provider<SuggestionsQueryHandler>> providerMap,
            final SecurityContext securityContext,
            final DataSourceFieldTypes dataSourceFieldTypes) {
        this.providerMap = providerMap;
        this.securityContext = securityContext;
        this.dataSourceFieldTypes = dataSourceFieldTypes;
    }

    @Override
    public Suggestions fetch(final FetchSuggestionsRequest request) throws RuntimeException {
        final String dataSourceType = request.getDataSource().getType();

        return securityContext.secureResult(() -> {
            if (dataSourceType != null) {
                if (providerMap.containsKey(dataSourceType)) {
                    final SuggestionsQueryHandler queryHandler = providerMap.get(dataSourceType).get();
                    return queryHandler.getSuggestions(request);
                } else {
                    LOGGER.debug("Suggestions provider not registered for type: {}", dataSourceType);
                    return Suggestions.EMPTY;
                }
            } else {
                throw new RuntimeException("Data source type not defined");
            }
        });
    }

    // The request with the parameters that the browser left in its expression written in, each read as the type
    // of its field, as a search's are. One whose value can't be read leaves the expression out, so the values are
    // counted across the time range alone, as a search would refuse it.
    private FetchFieldValuesRequest withParameters(final FetchFieldValuesRequest request) {
        if (request.getParams() == null || request.getExpression() == null) {
            return request;
        }
        try {
            return request.withExpression(FieldParamLiterals.replaceParameters(
                    request.getExpression(),
                    request.getParams(),
                    dataSourceFieldTypes.fieldsOf(request.getDataSource()),
                    request.getDateTimeSettings()));
        } catch (final IllegalArgumentException e) {
            LOGGER.debug("The scope of the values of {} is left out: {}", request.getField(), e.getMessage(), e);
            return request.withExpression(null);
        }
    }

    @Override
    public FieldValues fetchFieldValues(final FetchFieldValuesRequest request) {
        final String dataSourceType = request.getDataSource().getType();

        return securityContext.secureResult(() -> {
            if (dataSourceType != null) {
                if (providerMap.containsKey(dataSourceType)) {
                    final SuggestionsQueryHandler queryHandler = providerMap.get(dataSourceType).get();
                    return queryHandler.getFieldValues(withParameters(request));
                } else {
                    LOGGER.debug("Suggestions provider not registered for type: {}", dataSourceType);
                    return FieldValues.EMPTY;
                }
            } else {
                throw new RuntimeException("Data source type not defined");
            }
        });
    }
}
