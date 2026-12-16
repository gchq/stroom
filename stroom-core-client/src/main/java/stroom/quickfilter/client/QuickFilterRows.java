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

package stroom.quickfilter.client;

import stroom.dispatch.client.RestFactory;
import stroom.quickfilter.shared.QuickFilterResource;
import stroom.quickfilter.shared.QuickFilterRowsRequest;
import stroom.quickfilter.shared.QuickFilterRowsResult;
import stroom.util.shared.NullSafe;
import stroom.util.shared.TokenError;
import stroom.widget.component.client.HasControllerNode;

import com.google.gwt.core.client.GWT;
import com.google.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/// Filters the rows of a list that only the browser has by the text of its quick filter, which the server reads as
/// it reads every quick filter, so `name:`, `and`, `or`, `not` and the match types are the same everywhere. Each
/// list has its own, as only the reply to the last text that it was given is passed on.
public class QuickFilterRows {

    private static final QuickFilterResource RESOURCE = GWT.create(QuickFilterResource.class);

    private final RestFactory restFactory;
    // Counts the requests, so a reply to text that has since changed is dropped
    private int last;

    /// Made by GIN, one for each list.
    ///
    /// @param restFactory Makes the request.
    @Inject
    public QuickFilterRows(final RestFactory restFactory) {
        this.restFactory = restFactory;
    }

    /// Filters rows. With nothing typed every row is given at once, without a request.
    ///
    /// @param owner         The controller the reply is for, so none is given once it is disposed, or null.
    /// @param filter        The text of the quick filter.
    /// @param defaultFields The fields that a term with no name looks in.
    /// @param fields        Every field that a term may name.
    /// @param rows          The rows.
    /// @param toFields      Gives the texts of the fields of a row, by name.
    /// @param onResult      Given the rows that match, in order, and the mistake in the filter, or null for none. If
    ///                      the server can't be asked, it is given every row and why, rather than an alert.
    /// @param <T>           The type of the rows.
    public <T> void filter(final HasControllerNode owner,
                           final String filter,
                           final List<String> defaultFields,
                           final List<String> fields,
                           final List<T> rows,
                           final Function<T, Map<String, List<String>>> toFields,
                           final BiConsumer<List<T>, String> onResult) {
        final int request = ++last;
        if (NullSafe.isBlankString(filter)) {
            onResult.accept(rows, null);
            return;
        }
        final List<Map<String, List<String>>> fieldsOfRows = new ArrayList<>(rows.size());
        for (final T row : rows) {
            fieldsOfRows.add(toFields.apply(row));
        }
        final QuickFilterRowsRequest rowsRequest = new QuickFilterRowsRequest(
                filter, defaultFields, fields, fieldsOfRows);
        final RestFactory.MethodExecutor<QuickFilterResource, QuickFilterRowsResult> executor =
                restFactory
                        .create(RESOURCE)
                        .method(resource -> resource.filter(rowsRequest))
                        .onSuccess(result -> {
                            if (request == last) {
                                final List<T> matches = new ArrayList<>(result.getMatches().size());
                                for (final Integer index : result.getMatches()) {
                                    matches.add(rows.get(index));
                                }
                                onResult.accept(matches, NullSafe.get(result.getFilterError(), TokenError::getText));
                            }
                        })
                        .onFailure(error -> {
                            if (request == last) {
                                onResult.accept(rows, "The filter couldn't be applied: " + error.getMessage());
                            }
                        });
        if (owner != null) {
            executor.owner(owner);
        }
        executor.exec();
    }

    /// A filter of texts, each a row of one field, which a term with no name looks in.
    ///
    /// @param owner The controller the replies are for, or null.
    /// @param field The name of the field, as a term may name it, e.g. `name` or `tag`.
    /// @return The filter.
    public TextFilter textFilter(final HasControllerNode owner, final String field) {
        return (filter, texts, onResult) -> filter(owner,
                filter,
                List.of(field),
                List.of(field),
                texts,
                text -> fields(field, text),
                onResult);
    }

    /// The texts of a row's fields, for a row with one text in each field.
    ///
    /// @param namesAndTexts The name of each field followed by its text, which may be null for none.
    /// @return The texts of the fields, by name.
    public static Map<String, List<String>> fields(final String... namesAndTexts) {
        final Map<String, List<String>> fields = new HashMap<>();
        for (int i = 0; i + 1 < namesAndTexts.length; i += 2) {
            final String text = namesAndTexts[i + 1];
            fields.put(namesAndTexts[i], text == null
                    ? List.of()
                    : List.of(text));
        }
        return fields;
    }
}
