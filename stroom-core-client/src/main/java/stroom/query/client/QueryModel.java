/*
 * Copyright 2016 Crown Copyright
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

package stroom.query.client;

import stroom.dashboard.shared.DashboardSearchResponse;
import stroom.dispatch.client.RestFactory;
import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.DestroyReason;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.GroupSelection;
import stroom.query.api.OffsetRange;
import stroom.query.api.Param;
import stroom.query.api.QueryKey;
import stroom.query.api.Result;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.SearchRequestSource.SourceType;
import stroom.query.api.TimeRange;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.query.client.model.ResultStoreModel;
import stroom.query.shared.QueryContext;
import stroom.query.shared.QueryResource;
import stroom.query.shared.QuerySearchRequest;
import stroom.query.shared.QueryTablePreferences;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;
import stroom.util.shared.TokenError;
import stroom.widget.task.client.DefaultTaskMonitorFactory;
import stroom.widget.task.client.TaskMonitorFactory;
import stroom.widget.util.client.Console;

import com.google.gwt.core.client.GWT;
import com.google.gwt.event.shared.GwtEvent;
import com.google.gwt.event.shared.HasHandlers;
import com.google.web.bindery.event.shared.EventBus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class QueryModel implements HasHandlers {

    private static final QueryResource QUERY_RESOURCE = GWT.create(QueryResource.class);

    public static final String TABLE_COMPONENT_ID = "table";
    public static final String VIS_COMPONENT_ID = "vis";

    private final EventBus eventBus;
    private final RestFactory restFactory;
    private DocRef queryDocRef;
    private final DateTimeSettingsFactory dateTimeSettingsFactory;
    private final ResultStoreModel resultStoreModel;
    private TaskMonitorFactory taskMonitorFactory = new DefaultTaskMonitorFactory(this);

    private String currentNode;
    private QueryKey currentQueryKey;
    private QuerySearchRequest currentSearch;
    private boolean searching;
    private boolean polling;
    private final SourceType sourceType = SourceType.QUERY_UI;
    private Set<String> currentHighlights;
    private final Supplier<QueryTablePreferences> queryTablePreferencesSupplier;

    // Without a timeout every search is built with QuerySearchRequest's 1-second default. The
    // floor map's baseline read is a whole-store scan that routinely exceeds that, which would
    // mean late results and poll churn.
    private Long timeout;

    // Gives the zone of the rule or the report whose query this is, where it is one's. Null for a query of a user's.
    private Supplier<UserTimeZone> ruleTimeZone;
    // Says that the zone of the rule or the report was not used by the search that last started, and why. Null where
    // it was used.
    private String ruleZoneWarning;

    private final List<SearchStateListener> searchStateListeners = new ArrayList<>();
    private final List<SearchErrorListener> errorListeners = new ArrayList<>();
    private final List<TokenErrorListener> tokenErrorListeners = new ArrayList<>();
    private final Map<String, QueryResultConsumer> resultComponents = new HashMap<>();

    public QueryModel(final EventBus eventBus,
                      final RestFactory restFactory,
                      final DateTimeSettingsFactory dateTimeSettingsFactory,
                      final ResultStoreModel resultStoreModel,
                      final Supplier<QueryTablePreferences> queryTablePreferencesSupplier) {
        this.eventBus = eventBus;
        this.restFactory = restFactory;
        this.dateTimeSettingsFactory = dateTimeSettingsFactory;
        this.resultStoreModel = resultStoreModel;
        this.queryTablePreferencesSupplier = queryTablePreferencesSupplier;
    }

    /// Makes this the model of the query of an analytic rule or a report, which runs in the editor of one in the
    /// time zone that the rule or the report would run it in: the zone set on it, saved or not, and UTC where it has
    /// none. It never runs in the zone of the user's preference, as a rule runs with no user. A zone that is set but
    /// is not in a form that is read, as one that was saved in an old spelling, is UTC too, as it is when the rule
    /// runs, and the messages of the search say so, as a warning.
    ///
    /// @param ruleTimeZone Gives the zone that is set on the rule or the report as it is edited, or `null` where it
    ///                     has none.
    public void setRuleTimeZone(final Supplier<UserTimeZone> ruleTimeZone) {
        this.ruleTimeZone = ruleTimeZone;
    }

    // The settings of a search: those of the user, but for the zone where the query is a rule's or a report's.
    private DateTimeSettings dateTimeSettings() {
        ruleZoneWarning = null;
        final DateTimeSettings settings = dateTimeSettingsFactory.getDateTimeSettings();
        if (ruleTimeZone == null || settings == null) {
            return settings;
        }
        final UserTimeZone set = ruleTimeZone.get();
        final UserTimeZone zone;
        if (set == null) {
            zone = UserTimeZone.utc();
        } else if (Use.LOCAL.equals(set.getUse())) {
            // Local is the zone of a browser, which a rule that runs on a server hasn't, so it is UTC there, and
            // here.
            ruleZoneWarning = "The time zone of this rule or report is Local, which means nothing where it runs, so "
                              + "its query is run in UTC, as the rule or report is. Pick a time zone in its settings.";
            zone = UserTimeZone.utc();
        } else if (Use.ID.equals(set.getUse()) && !isWrittenZone(set.getId())) {
            // The run of the rule uses UTC for a zone that isn't read, with a warning, and so does its editor.
            ruleZoneWarning = "The time zone '" + set.getId() + "' of this rule or report is not UTC, an offset as "
                              + "+01:00 or a place as Europe/London, so its query is run in UTC, as the rule or "
                              + "report is. Pick a time zone in its settings.";
            zone = UserTimeZone.utc();
        } else {
            zone = set;
        }
        return settings.copy().timeZone(zone).build();
    }

    /// Tells whether the id of a time zone has one of the three forms that a zone is written in: `UTC`, an offset as
    /// `+01:00`, or the id of a place as `Europe/London`. Whether there is such a place is not told here, as the tz
    /// database is held by the server.
    ///
    /// @param id The id of a time zone, or `null`.
    /// @return True if it has one of the three forms.
    static boolean isWrittenZone(final String id) {
        if (id == null) {
            return false;
        }
        return "UTC".equals(id)
               || UserTimeZone.isPlaceId(id)
               || id.matches("[+-](?:(?:0[0-9]|1[0-7]):[0-5][0-9]|18:00)") && !"-00:00".equals(id);
    }

    // The messages of a search, with the warning that the zone of the rule or the report was not used, where it
    // was not.
    private List<ErrorMessage> withRuleZoneWarning(final List<ErrorMessage> messages) {
        if (ruleZoneWarning == null) {
            return messages;
        }
        final List<ErrorMessage> all = new ArrayList<>();
        if (messages != null) {
            all.addAll(messages);
        }
        all.add(new ErrorMessage(Severity.WARNING, ruleZoneWarning));
        return all;
    }

    public void addResultComponent(final String componentId, final QueryResultConsumer resultComponent) {
        resultComponent.setQueryModel(this);
        resultComponents.put(componentId, resultComponent);
    }

    public void init(final DocRef queryDocRef) {
        this.queryDocRef = queryDocRef;
    }

    /**
     * How long the server waits for a search before responding, in milliseconds.
     *
     * <p>Unset leaves {@code QuerySearchRequest}'s 1-second default. That is not a data-loss
     * risk — a non-incremental search past its timeout returns {@code complete=false}, polling
     * continues, and the rows arrive when the search finishes — but it costs a round trip per
     * second per slow search, and {@code SearchResponseMapper} strips the timeout message, so the
     * lateness is invisible. Raise it for a query known to be slow.</p>
     *
     * @param timeout milliseconds, or {@code null} for the request default
     */
    public void setTimeout(final Long timeout) {
        this.timeout = timeout;
    }

    /**
     * Stop searching, set the search mode to inactive and tell all components
     * that they no longer want data and search has ended. Do not destroy search results.
     */
    public void stop() {
        Console.debug("QueryModel - stop()");

        terminate(currentNode, currentQueryKey);
        setSearching(false);

        // Stop the spinner from spinning and tell components that they no
        // longer want data.
        resultComponents.values().forEach(QueryResultConsumer::endSearch);

        // Stop polling.
        polling = false;
    }

    /**
     * Destroy the previous search and ready all components for a new search to
     * begin.
     */
    public void reset(final DestroyReason destroyReason) {
        Console.debug("QueryModel - reset()");

        // Stop previous search if there is one.
        deleteStore(currentNode, currentQueryKey, destroyReason);
        currentQueryKey = null;
        currentNode = null;

        setSearching(false);

        // Stop the spinner from spinning and tell components that they no
        // longer want data.
        resultComponents.values().forEach(QueryResultConsumer::endSearch);

        // Stop polling.
        polling = false;
        currentSearch = null;
        currentHighlights = null;
    }

    /**
     * Begin executing a new search using the supplied query expression.
     */
    public void startNewSearch(final String componentId,
                               final String componentName,
                               final String query,
                               final List<Param> params,
                               final TimeRange timeRange,
                               final boolean incremental,
                               final boolean storeHistory,
                               final String queryInfo,
                               final ExpressionOperator additionalQueryExpression) {
        Console.debug("QueryModel - startNewSearch()");

        // Destroy the previous search and ready all components for a new search to begin.
        reset(DestroyReason.NO_LONGER_NEEDED);

        final QueryContext currentQueryContext = QueryContext
                .builder()
                .params(params)
                .timeRange(timeRange)
                .queryInfo(queryInfo)
                .dateTimeSettings(dateTimeSettings())
                .additionalQueryExpression(additionalQueryExpression)
                .build();

        final QuerySearchRequest.Builder searchBuilder = QuerySearchRequest
                .builder()
                .searchRequestSource(
                        SearchRequestSource
                                .builder()
                                .componentId(componentId)
                                .componentName(componentName)
                                .sourceType(sourceType)
                                .ownerDocRef(queryDocRef)
                                .build())
                .query(query)
                .queryContext(currentQueryContext)
                .incremental(incremental)
                .queryTablePreferences(queryTablePreferencesSupplier.get());

        // See the `timeout` field.
        if (timeout != null) {
            searchBuilder.timeout(timeout);
        }

        currentSearch = searchBuilder.build();
        if (query != null) {
            // Let the query controller know search is active.
            setSearching(true);

            // Reset all result components and tell them that search is
            // starting.
            resultComponents.values().forEach(QueryResultConsumer::reset);
            resultComponents.values().forEach(QueryResultConsumer::startSearch);

            // Start polling.
            polling = true;
            poll(storeHistory);
        }
    }

    public void forceNewSearch(final String componentId,
                               final Consumer<Result> resultConsumer) {
        if (currentSearch != null) {
            final boolean exec = exec(componentId, resultConsumer, null);
            // If no exec happened then let the caller know.
            if (!exec) {
                resultConsumer.accept(null);
            }
        }
    }

    /**
     * Refresh the search data for the specified component.
     */
    public void refresh(final String componentId, final Consumer<Result> resultConsumer) {
        boolean exec = false;
        if (currentQueryKey != null) {
            exec = exec(componentId, resultConsumer, currentQueryKey);
        }

        // If no exec happened then let the caller know.
        if (!exec) {
            resultConsumer.accept(null);
        }
    }

    private boolean exec(final String componentId,
                         final Consumer<Result> resultConsumer,
                         final QueryKey queryKey) {
        final QueryResultConsumer resultComponent = resultComponents.get(componentId);
        if (resultComponent == null) {
            return false;
        }
        // The search this is for, to tell whether it is still current when the reply comes
        final QuerySearchRequest searchAtStart = currentSearch;

        final QuerySearchRequest request = currentSearch
                .copy()
                .queryKey(queryKey)
                .storeHistory(false)
                .groupSelection(resultComponent.getGroupSelection())
                .requestedRange(resultComponent.getRequestedRange())
                .queryTablePreferences(queryTablePreferencesSupplier.get())
                .build();
        restFactory
                .create(QUERY_RESOURCE)
                .method(res -> res.search(currentNode, request))
                .onSuccess(response -> {
                    Result result = null;
                    try {
                        if (response != null && response.getResults() != null) {
                            currentHighlights = response.getHighlights();
                            for (final Result componentResult : response.getResults()) {
                                if (componentId.equals(componentResult.getComponentId())) {
                                    result = componentResult;
                                }
                            }
                        }
                    } catch (final RuntimeException e) {
                        Console.error(e::getMessage, e);
                    }
                    resultConsumer.accept(result);
                })
                .onFailure(throwable -> {
                    try {
                        // A forced new search (no query key) reports if its search is still current
                        if (queryKey == null
                                ? searchAtStart == currentSearch
                                : queryKey.equals(currentQueryKey)) {
                            setErrors(Collections.singletonList(
                                    new ErrorMessage(Severity.ERROR, throwable.toString())));
                        }
                    } catch (final RuntimeException e) {
                        Console.error(e::getMessage, e);
                    }
                    resultConsumer.accept(null);
                })
                .taskMonitorFactory(taskMonitorFactory)
                .exec();
        return true;
    }

    private void deleteStore(final String node, final QueryKey queryKey, final DestroyReason destroyReason) {
        if (queryKey != null) {
            resultStoreModel.destroy(node, queryKey, destroyReason, (ok) ->
                    Console.debug(() -> "Destroyed store " + queryKey), taskMonitorFactory);
        }
    }

    private void terminate(final String node, final QueryKey queryKey) {
        if (queryKey != null) {
            resultStoreModel.terminate(node, queryKey, (ok) ->
                    Console.debug(() -> "Terminate search " + queryKey), taskMonitorFactory);
        }
    }

    private void poll(final boolean storeHistory) {
        final QueryKey queryKey = currentQueryKey;
        final QuerySearchRequest search = currentSearch;
        if (search != null && polling) {
            final QueryResultConsumer tableController = resultComponents.get(TABLE_COMPONENT_ID);
            final GroupSelection groupSelection = NullSafe
                    .getOrElse(tableController, QueryResultConsumer::getGroupSelection, new GroupSelection());
            final OffsetRange requestedRange = NullSafe
                    .getOrElse(tableController, QueryResultConsumer::getRequestedRange, OffsetRange.UNBOUNDED);

            final QuerySearchRequest request = currentSearch
                    .copy()
                    .queryKey(queryKey)
                    .storeHistory(storeHistory)
                    .groupSelection(groupSelection)
                    .requestedRange(requestedRange)
                    .queryTablePreferences(queryTablePreferencesSupplier.get())
                    .build();

            restFactory
                    .create(QUERY_RESOURCE)
                    .method(res -> res.search(currentNode, request))
                    .onSuccess(response -> {
                        if (search == currentSearch) {
                            if (response != null) {
                                currentQueryKey = response.getQueryKey();
                                currentNode = response.getNode();

                                try {
                                    update(response);
                                } catch (final RuntimeException e) {
                                    Console.error(e::getMessage, e);
                                    // update() is what sees the search finish, so stop it here
                                    endSearchWithError(e.toString());
                                }

                                if (polling) {
                                    poll(false);
                                }
                            } else {
                                // Tell all components if we are complete.
                                // Stop the spinner from spinning and tell components that they
                                // no longer want data.
                                resultComponents.values().forEach(QueryResultConsumer::endSearch);

                                // Let the query controller know search is inactive.
                                setSearching(false);

                                // If we have completed search then stop the task spinner.
                                polling = false;
                            }
                        } else if (response != null) {
                            // A reply to an earlier search (a finished one replies with null)
                            deleteStore(response.getNode(), response.getQueryKey(), DestroyReason.NO_LONGER_NEEDED);
                        }
                    })
                    .onFailure(throwable -> {
                        // A failed request ends the search it was for. A failure for an earlier
                        // search is ignored: the current search has its own polling.
                        if (search == currentSearch) {
                            endSearchWithError(throwable.toString());
                        }
                    })
                    .taskMonitorFactory(taskMonitorFactory)
                    .exec();
        }
    }

    /**
     * On receiving a search result from the server update all interested
     * components with new data.
     *
     * @param response The search response.
     */
    private void update(final DashboardSearchResponse response) {
        // Give results to the right components.
        if (response.getResults() != null) {
            for (final Result componentResult : response.getResults()) {
                final QueryResultConsumer resultComponent =
                        resultComponents.get(componentResult.getComponentId());
                if (resultComponent != null) {
                    resultComponent.setData(componentResult);
                }
            }
        }

        // Tell all components if we are complete.
        if (response.isComplete()) {
            // Stop the spinner from spinning and tell components that they
            // no longer want data.
            resultComponents.values().forEach(QueryResultConsumer::endSearch);
        }

        setErrors(withRuleZoneWarning(response.getErrorMessages()));

        if (response.getTokenError() != null) {
            setTokenErrors(response.getTokenError());
        }

        if (response.isComplete()) {
            // Let the query controller know search is inactive.
            setSearching(false);

            // If we have completed search then stop the task spinner.
            polling = false;
        }
    }

    // Ends a search that failed, or whose results couldn't be handled: stops polling (else the
    // search would never be seen to finish, and the client would poll it for ever), stops the search
    // on the server (as no one will poll it again; its results are kept, as for stop()), tells the
    // components the search has ended, says what went wrong and stops showing it as running (which
    // lets an auto refresh be scheduled). The error is set first, as a completed search's are.
    private void endSearchWithError(final String message) {
        polling = false;
        terminate(currentNode, currentQueryKey);
        resultComponents.values().forEach(QueryResultConsumer::endSearch);
        setErrors(Collections.singletonList(new ErrorMessage(Severity.ERROR, message)));
        setSearching(false);
    }

    private void setErrors(final List<ErrorMessage> errors) {
        errorListeners.forEach(listener -> listener.onError(errors));
    }

    private void setTokenErrors(final TokenError tokenError) {
        tokenErrorListeners.forEach(listener -> listener.onError(tokenError));
    }

    public boolean isSearching() {
        return searching;
    }

    private void setSearching(final boolean searching) {
        this.searching = searching;
        searchStateListeners.forEach(listener -> listener.onSearching(searching));
    }

    public void addSearchStateListener(final SearchStateListener listener) {
        searchStateListeners.add(listener);
    }

    public void removeSearchStateListener(final SearchStateListener listener) {
        searchStateListeners.remove(listener);
    }

    public void addSearchErrorListener(final SearchErrorListener listener) {
        errorListeners.add(listener);
    }

    public void removeSearchErrorListener(final SearchErrorListener listener) {
        errorListeners.remove(listener);
    }

    public void addTokenErrorListener(final TokenErrorListener listener) {
        tokenErrorListeners.add(listener);
    }

    /// Says what shows the progress of the requests this makes, e.g. the controller that uses it.
    ///
    /// @param taskMonitorFactory What shows their progress.
    public void setTaskMonitorFactory(final TaskMonitorFactory taskMonitorFactory) {
        this.taskMonitorFactory = taskMonitorFactory;
    }

    @Override
    public void fireEvent(final GwtEvent<?> gwtEvent) {
        eventBus.fireEvent(gwtEvent);
    }

    public QueryKey getCurrentQueryKey() {
        return currentQueryKey;
    }

    public QuerySearchRequest getCurrentSearch() {
        return currentSearch;
    }

    public String getCurrentNode() {
        return currentNode;
    }

    public Set<String> getCurrentHighlights() {
        return currentHighlights;
    }
}
