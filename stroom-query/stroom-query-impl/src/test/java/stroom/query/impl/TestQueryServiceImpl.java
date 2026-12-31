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

import stroom.dashboard.shared.DashboardSearchResponse;
import stroom.query.api.QueryKey;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestQueryServiceImpl {

    private static final QueryKey QUERY_KEY = new QueryKey("key");

    @Test
    void responseWithNoHintsIsAsItWas() {
        final DashboardSearchResponse response = response(List.of(new ErrorMessage(Severity.ERROR, "An error")));
        assertThat(QueryServiceImpl.withHints(response, List.of())).isSameAs(response);
        assertThat(QueryServiceImpl.withHints(null, List.of("A hint"))).isNull();
    }

    @Test
    void hintsOfCompilingAreWarningsAfterTheMessagesOfTheSearch() {
        final DashboardSearchResponse response = response(List.of(new ErrorMessage(Severity.ERROR, "An error")));

        final DashboardSearchResponse withHints = QueryServiceImpl.withHints(response,
                List.of("One hint", "Another hint"));

        assertThat(withHints.getErrorMessages()).containsExactly(
                new ErrorMessage(Severity.ERROR, "An error"),
                new ErrorMessage(Severity.WARNING, "One hint"),
                new ErrorMessage(Severity.WARNING, "Another hint"));
        // The rest of the response is kept.
        assertThat(withHints.getNode()).isEqualTo("node1");
        assertThat(withHints.getQueryKey()).isEqualTo(QUERY_KEY);
        assertThat(withHints.getHighlights()).containsExactly("word");
        assertThat(withHints.getErrors()).isEmpty();
        assertThat(withHints.getTokenError()).isNull();
        assertThat(withHints.isComplete()).isTrue();
        assertThat(withHints.getResults()).isNull();
    }

    @Test
    void responseWithNoMessagesGetsTheHints() {
        assertThat(QueryServiceImpl.withHints(response(null), List.of("A hint")).getErrorMessages())
                .containsExactly(new ErrorMessage(Severity.WARNING, "A hint"));
    }

    // The search compiles the expressions of the columns again, and has their hints among its own messages.
    @Test
    void hintThatTheSearchAlreadyHasIsNotAddedTwice() {
        final DashboardSearchResponse response = response(List.of(
                new ErrorMessage(Severity.WARNING, "A hint"),
                new ErrorMessage(Severity.WARNING, "A hint of a node", "node2"),
                new ErrorMessage(Severity.ERROR, "The text of an error")));

        assertThat(QueryServiceImpl.withHints(response, List.of("A hint", "A hint of a node"))).isSameAs(response);
        // An error with the words of a hint is not that hint.
        assertThat(QueryServiceImpl.withHints(response, List.of("A hint", "The text of an error", "New"))
                .getErrorMessages())
                .containsExactly(
                        new ErrorMessage(Severity.WARNING, "A hint"),
                        new ErrorMessage(Severity.WARNING, "A hint of a node", "node2"),
                        new ErrorMessage(Severity.ERROR, "The text of an error"),
                        new ErrorMessage(Severity.WARNING, "The text of an error"),
                        new ErrorMessage(Severity.WARNING, "New"));
    }

    private static DashboardSearchResponse response(final List<ErrorMessage> messages) {
        return new DashboardSearchResponse("node1", QUERY_KEY, Set.of("word"), null, null, true, null, messages);
    }
}
