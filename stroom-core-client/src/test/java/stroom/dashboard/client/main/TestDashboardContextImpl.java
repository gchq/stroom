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

package stroom.dashboard.client.main;

import stroom.dashboard.client.table.ComponentSelection;
import stroom.dashboard.client.table.HasComponentSelection;
import stroom.dashboard.client.table.TablePresenter;
import stroom.dashboard.shared.ComponentSelectionHandler;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.query.api.Column;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Param;
import stroom.query.api.TimeRange;
import stroom.query.client.presenter.QueryToolbarPresenter;

import com.google.gwt.junit.GWTMockUtilities;
import com.google.web.bindery.event.shared.EventBus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestDashboardContextImpl {

    private static final String COMPONENT_ID = "table-abc";
    private static final String COLUMN_ID = "column-xyz";
    private static final String FIELD = "UserId";

    private Components components;
    private DashboardContextImpl dashboardContext;

    @BeforeEach
    void setUp() {
        // Some of the mocked classes make objects with GWT.create, which only works in a browser
        GWTMockUtilities.disarm();

        components = Mockito.mock(Components.class);
        final QueryToolbarPresenter queryToolbarPresenter = Mockito.mock(QueryToolbarPresenter.class);
        Mockito.when(queryToolbarPresenter.getTimeRange()).thenReturn(new TimeRange("All", null, null));

        dashboardContext = new DashboardContextImpl(
                Mockito.mock(EventBus.class),
                components,
                queryToolbarPresenter);
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    void selectedValueWithSpaceIsNotQuoted() {
        // gh-6256
        givenSelectedRows("jo bloggs");

        final Optional<ExpressionOperator> expression = dashboardContext.createSelectionHandlerExpression(
                List.of(selectionHandler(Condition.EQUALS)));

        assertThat(expression).hasValue(operator(term(Condition.EQUALS, "jo bloggs")));
    }

    @Test
    void selectedValueWithoutSpaceIsUnchanged() {
        givenSelectedRows("jbloggs");

        final Optional<ExpressionOperator> expression = dashboardContext.createSelectionHandlerExpression(
                List.of(selectionHandler(Condition.EQUALS)));

        assertThat(expression).hasValue(operator(term(Condition.EQUALS, "jbloggs")));
    }

    @Test
    void eachSelectedRowWithSpaceIsNotQuoted() {
        givenSelectedRows("jo bloggs", "fred  smith");

        final Optional<ExpressionOperator> expression = dashboardContext.createSelectionHandlerExpression(
                List.of(selectionHandler(Condition.EQUALS)));

        assertThat(expression).hasValue(operator(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(term(Condition.EQUALS, "jo bloggs"))
                .addTerm(term(Condition.EQUALS, "fred  smith"))
                .build()));
    }

    @Test
    void selectedValueWithSpaceIsNotQuotedForNotEquals() {
        givenSelectedRows("jo bloggs");

        final Optional<ExpressionOperator> expression = dashboardContext.createSelectionHandlerExpression(
                List.of(selectionHandler(Condition.NOT_EQUALS)));

        assertThat(expression).hasValue(operator(term(Condition.NOT_EQUALS, "jo bloggs")));
    }

    @Test
    void selectedValueWithLeadingAndTrailingSpaceIsKept() {
        givenSelectedRows(" jo bloggs ");

        final Optional<ExpressionOperator> expression = dashboardContext.createSelectionHandlerExpression(
                List.of(selectionHandler(Condition.EQUALS)));

        assertThat(expression).hasValue(operator(term(Condition.EQUALS, " jo bloggs ")));
    }

    @Test
    void noSelectionGivesNoExpression() {
        givenSelectedRows();

        final Optional<ExpressionOperator> expression = dashboardContext.createSelectionHandlerExpression(
                List.of(selectionHandler(Condition.EQUALS)));

        assertThat(expression).isEmpty();
    }

    @Test
    void columnFilterValueWithSpaceIsNotQuoted() {
        // gh-6256
        givenColumnFilter(false, "jo bloggs");

        final ExpressionOperator expression = dashboardContext.replaceExpression(columnFilterExpression(), false);

        assertThat(expression).isEqualTo(operator(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(term(Condition.EQUALS, "jo bloggs"))
                .build()));
    }

    @Test
    void eachColumnFilterValueWithSpaceIsNotQuoted() {
        givenColumnFilter(false, "jo bloggs", "jbloggs");

        final ExpressionOperator expression = dashboardContext.replaceExpression(columnFilterExpression(), false);

        assertThat(expression).isEqualTo(operator(ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(term(Condition.EQUALS, "jo bloggs"))
                .addTerm(term(Condition.EQUALS, "jbloggs"))
                .build()));
    }

    @Test
    void invertedColumnFilterValueWithSpaceIsNotQuoted() {
        givenColumnFilter(true, "jo bloggs");

        final ExpressionOperator expression = dashboardContext.replaceExpression(columnFilterExpression(), false);

        assertThat(expression).isEqualTo(operator(ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(term(Condition.EQUALS, "jo bloggs"))
                        .build())
                .build()));
    }

    private void givenSelectedRows(final String... userIds) {
        final List<ComponentSelection> selections = Arrays.stream(userIds)
                .map(this::selection)
                .toList();

        final Component component = Mockito.mock(Component.class,
                Mockito.withSettings().extraInterfaces(HasComponentSelection.class));
        Mockito.when(component.getId()).thenReturn(COMPONENT_ID);
        Mockito.when(component.getDisplayValue()).thenReturn("Table");
        Mockito.when(((HasComponentSelection) component).getSelection()).thenReturn(selections);

        Mockito.when(components.getComponents()).thenReturn(List.of(component));
    }

    private void givenColumnFilter(final boolean invert, final String... userIds) {
        final Column column = Column.builder()
                .id(COLUMN_ID)
                .name(FIELD)
                .columnValueSelection(ColumnValueSelection.builder()
                        .values(new LinkedHashSet<>(Arrays.asList(userIds)))
                        .invert(invert)
                        .build())
                .build();

        final TablePresenter tablePresenter = Mockito.mock(TablePresenter.class);
        Mockito.when(tablePresenter.getId()).thenReturn(COMPONENT_ID);
        Mockito.when(tablePresenter.getDisplayValue()).thenReturn("Table");
        Mockito.when(tablePresenter.getSelection()).thenReturn(List.of());
        Mockito.when(tablePresenter.getTableComponentSettings()).thenReturn(TableComponentSettings.builder()
                .columns(List.of(column))
                .build());

        Mockito.when(components.getComponents()).thenReturn(List.of(tablePresenter));
    }

    private static ExpressionOperator columnFilterExpression() {
        return operator(term(Condition.EQUALS, "${component." + COLUMN_ID + ".values}"));
    }

    private ComponentSelection selection(final String userId) {
        final ComponentSelection selection = Mockito.mock(ComponentSelection.class);
        Mockito.when(selection.getParams()).thenReturn(List.of(new Param(FIELD, userId)));
        return selection;
    }

    private ComponentSelectionHandler selectionHandler(final Condition condition) {
        return ComponentSelectionHandler.builder()
                .id("handler")
                .expression(operator(term(condition,
                        "${component." + COMPONENT_ID + ".selection." + FIELD + "}")))
                .enabled(true)
                .build();
    }

    private static ExpressionOperator operator(final ExpressionTerm term) {
        return ExpressionOperator.builder().addTerm(term).build();
    }

    private static ExpressionOperator operator(final ExpressionOperator child) {
        return ExpressionOperator.builder().addOperator(child).build();
    }

    private static ExpressionTerm term(final Condition condition, final String value) {
        return ExpressionTerm.builder()
                .field(FIELD)
                .condition(condition)
                .value(value)
                .build();
    }
}
