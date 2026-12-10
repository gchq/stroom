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

package stroom.openai.client.view;

import com.google.gwt.user.client.ui.MultiWordSuggestOracle.MultiWordSuggestion;
import com.google.gwt.user.client.ui.SuggestOracle;

import java.util.ArrayList;
import java.util.List;

/// Suggests model IDs for an AI model's model ID field: those its endpoint lists, containing what has been typed
/// (ignoring case), in the order given. Suggestions only: the field takes any text.
public class ModelIdSuggestOracle extends SuggestOracle {

    private List<String> modelIds = new ArrayList<>();
    private boolean showAllOnce;

    /// Sets the model IDs to suggest.
    ///
    /// @param modelIds The model IDs, in the order to suggest them; null for none.
    public void setModelIds(final List<String> modelIds) {
        this.modelIds = modelIds == null
                ? new ArrayList<>()
                : new ArrayList<>(modelIds);
    }

    /// @return The model IDs suggested from.
    public List<String> getModelIds() {
        return modelIds;
    }

    /// Makes the next request suggest every model ID, whatever has been typed, as when the list is first shown
    /// for a field already holding an ID. Later requests filter by what is typed.
    public void showAllOnce() {
        this.showAllOnce = true;
    }

    /// The model IDs containing a query, ignoring case.
    ///
    /// @param modelIds The model IDs, in order.
    /// @param query    What has been typed; null or blank for every ID.
    /// @param limit    The most to give.
    /// @return The matching IDs, in order.
    public static List<String> matching(final List<String> modelIds, final String query, final int limit) {
        final String lowerQuery = query == null
                ? ""
                : query.trim().toLowerCase();
        final List<String> matches = new ArrayList<>();
        for (final String modelId : modelIds) {
            if (matches.size() >= limit) {
                break;
            }
            if (lowerQuery.isEmpty() || modelId.toLowerCase().contains(lowerQuery)) {
                matches.add(modelId);
            }
        }
        return matches;
    }

    @Override
    public void requestDefaultSuggestions(final Request request, final Callback callback) {
        respond(request, callback, null);
    }

    @Override
    public void requestSuggestions(final Request request, final Callback callback) {
        final String query = showAllOnce
                ? null
                : request.getQuery();
        respond(request, callback, query);
    }

    @Override
    public boolean isDisplayStringHTML() {
        return false;
    }

    private void respond(final Request request, final Callback callback, final String query) {
        showAllOnce = false;
        final int limit = request.getLimit() > 0
                ? request.getLimit()
                : Integer.MAX_VALUE;
        final List<Suggestion> suggestions = new ArrayList<>();
        for (final String modelId : matching(modelIds, query, limit)) {
            suggestions.add(new MultiWordSuggestion(modelId, modelId));
        }
        callback.onSuggestionsReady(request, new Response(suggestions));
    }
}
