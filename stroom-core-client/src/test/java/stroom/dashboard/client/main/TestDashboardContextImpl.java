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

import stroom.dashboard.client.component.TableController;
import stroom.dashboard.shared.ComponentSelectionHandler;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.query.api.Column;
import stroom.query.api.ColumnRef;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Param;
import stroom.query.api.TimeRange;
import stroom.query.client.component.QueryToolbarController;
import stroom.query.client.result.table.ComponentSelection;
import stroom.query.client.result.table.HasComponentSelection;

import com.google.gwt.junit.GWTMockUtilities;
import com.google.web.bindery.event.shared.SimpleEventBus;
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

    private Panes components;
    private DashboardContextImpl dashboardContext;

    @BeforeEach
    void setUp() {
        // The query toolbar's widgets are made with GWT.create, which only works in a browser
        GWTMockUtilities.disarm();
        final QueryToolbarController queryToolbar = Mockito.mock(QueryToolbarController.class);
        Mockito.when(queryToolbar.getTimeRange()).thenReturn(new TimeRange("All", null, null));
        components = Mockito.mock(Panes.class);
        Mockito.when(components.getComponents()).thenReturn(List.of());
        Mockito.when(components.iterator()).thenAnswer(invocation -> List.<DashboardPane>of().iterator());
        dashboardContext = new DashboardContextImpl(new SimpleEventBus(), components, queryToolbar);
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    void replaceExpression_noChildren() {
        // Regression test (gwt-bugs #37): an operator with nothing added has null children
        final ExpressionOperator operator = ExpressionOperator.builder().build();
        assertThat(operator.getChildren())
                .isNull();

        assertThat(dashboardContext.replaceExpression(operator, false))
                .isEqualTo(ExpressionOperator.builder().build());
    }

    @Test
    void replaceExpression_emptyChildren() {
        final ExpressionOperator operator = new ExpressionOperator(true, Op.AND, List.of());

        assertThat(dashboardContext.replaceExpression(operator, false))
                .isEqualTo(ExpressionOperator.builder().build());
    }

    @Test
    void replaceExpression_disabled() {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .enabled(false)
                .addTerm(ExpressionTerm.equals("Feed", "EVENTS"))
                .build();

        assertThat(dashboardContext.replaceExpression(operator, false))
                .isEqualTo(ExpressionOperator.builder().build());
    }

    @Test
    void replaceExpression_term() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field("Feed")
                .condition(Condition.EQUALS)
                .value("EVENTS")
                .build();
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(term)
                .build();

        final ExpressionOperator replaced = dashboardContext.replaceExpression(operator, false);

        assertThat(replaced.getChildren())
                .containsExactly(term);
    }

    @Test
    void getKeysWithoutSelection_nothingSelected() {
        // Regression test (#6059): a pane's selection keys can be inserted before anything is
        // selected, whatever they are, not just name and value
        final DashboardContextImpl context = contextWith(selectingPane("vis1", "Map", List.of(
                new ColumnRef("lat", "lat"),
                new ColumnRef("lon", "lon"),
                new ColumnRef("floor", "floor"),
                new ColumnRef("lat", "lat")), List.of()));

        assertThat(context.getKeysWithoutSelection()).containsExactly(
                "component.vis1.selection.lat",
                "component.vis1.selection.lon",
                "component.vis1.selection.floor");
    }

    @Test
    void getKeysWithoutSelection_somethingSelected() {
        // With something selected, the selection's own keys and values are shown instead
        final ComponentSelection selection = Mockito.mock(ComponentSelection.class);
        Mockito.when(selection.getParams()).thenReturn(List.of(new Param("lat", "51.5")));
        final DashboardContextImpl context = contextWith(selectingPane("vis1", "Map", List.of(
                new ColumnRef("lat", "lat"),
                new ColumnRef("lon", "lon")), List.of(selection)));

        assertThat(context.getKeysWithoutSelection()).isEmpty();
    }

    @Test
    void getKeysWithoutSelection_noKeys() {
        final DashboardContextImpl context = contextWith(selectingPane("vis1", "Map", null, List.of()));

        assertThat(context.getKeysWithoutSelection()).isEmpty();
    }

    @Test
    void getKeysWithoutSelection_blankKeysLeftOut() {
        final DashboardContextImpl context = contextWith(selectingPane("vis1", "Map", Arrays.asList(
                new ColumnRef("x", null),
                new ColumnRef("y", " "),
                null,
                new ColumnRef("series", "series")), List.of()));

        assertThat(context.getKeysWithoutSelection()).containsExactly("component.vis1.selection.series");
    }

    private DashboardContextImpl contextWith(final DashboardPane pane) {
        final QueryToolbarController queryToolbar = Mockito.mock(QueryToolbarController.class);
        Mockito.when(queryToolbar.getTimeRange()).thenReturn(new TimeRange("All", null, null));
        final Panes panes = Mockito.mock(Panes.class);
        Mockito.when(panes.getComponents()).thenReturn(List.of(pane));
        return new DashboardContextImpl(new SimpleEventBus(), panes, queryToolbar);
    }

    // A pane whose selections have the given keys, with the given selection
    private DashboardPane selectingPane(final String id,
                                        final String name,
                                        final List<ColumnRef> keys,
                                        final List<ComponentSelection> selection) {
        final DashboardPane pane = Mockito.mock(DashboardPane.class,
                Mockito.withSettings().extraInterfaces(HasComponentSelection.class));
        Mockito.when(pane.getId()).thenReturn(id);
        Mockito.when(pane.getDisplayValue()).thenReturn(name);
        final HasComponentSelection hasComponentSelection = (HasComponentSelection) pane;
        Mockito.when(hasComponentSelection.getColumnRefs()).thenReturn(keys);
        Mockito.when(hasComponentSelection.getSelection()).thenReturn(selection);
        return pane;
    }

    @Test
    void replaceExpression_literalKeepsItsValuesApart() {
        dashboardContext.setLinkParams(List.of(new Param("x", "c")));
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Feed")
                        .condition(Condition.IN)
                        .literal("('a, b', ${link.param.x})")
                        .build())
                .build();

        final ExpressionOperator replaced = dashboardContext.replaceExpression(operator, false);

        assertThat(replaced.getChildren())
                .singleElement()
                .isInstanceOfSatisfying(ExpressionTerm.class, term -> {
                    assertThat(term.getLiteral()).isEqualTo("('a, b', 'c')");
                    assertThat(term.getValues()).containsExactly("a, b", "c");
                });
    }

    // A search keeps a parameter alone in a typed term, for the server to read as the type of the term's field,
    // and is given its value; a parameter in text is joined to it, and an untyped term is replaced as it was.
    @Test
    void replaceExpressionForSearch_keepsAParameterAloneForTheServer() {
        dashboardContext.setLinkParams(List.of(new Param("x", "5")));
        final ExpressionTerm typed = ExpressionTerm.builder()
                .field("Count")
                .condition(Condition.IN)
                .literal("(${link.param.x}, 'host-${link.param.x}')")
                .build();
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(typed)
                .addTerm(ExpressionTerm.builder()
                        .field("Feed")
                        .condition(Condition.EQUALS)
                        .value("${link.param.x}")
                        .build())
                .build();

        final ExpressionOperator replaced = dashboardContext.replaceExpressionForSearch(operator);

        assertThat(((ExpressionTerm) replaced.getChildren().get(0)).getLiteral())
                .isEqualTo("(${link.param.x}, 'host-5')");
        assertThat(((ExpressionTerm) replaced.getChildren().get(1)).getValue()).isEqualTo("5");
        assertThat(dashboardContext.getSearchParams(replaced))
                .contains(new Param("link.param.x", "5"));
        // Elsewhere, as in a rule of a table, the browser writes it as text.
        assertThat(((ExpressionTerm) dashboardContext.replaceExpression(operator, true).getChildren().get(0))
                .getLiteral()).isEqualTo("('5', 'host-5')");
    }

    // A parameter with a default is given its value under its own name, so that the server reads it, or uses the
    // default if it has no value.
    @Test
    void getSearchParams_givesAParameterWithADefaultItsValue() {
        dashboardContext.setLinkParams(List.of(new Param("x", "5")));
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Count")
                        .condition(Condition.IN)
                        .literal("(${link.param.x:-1}, ${link.param.y:-7})")
                        .build())
                .build();

        final ExpressionOperator replaced = dashboardContext.replaceExpressionForSearch(operator);

        assertThat(((ExpressionTerm) replaced.getChildren().getFirst()).getLiteral())
                .isEqualTo("(${link.param.x:-1}, ${link.param.y:-7})");
        assertThat(dashboardContext.getSearchParams(replaced))
                .contains(new Param("link.param.x", "5"))
                .noneMatch(param -> param.getKey().startsWith("link.param.y"));
    }

    // A term that takes no parameters, as StroomQL writes one whose text has ${ in it, is kept as it is.
    @Test
    void replaceExpression_keepsATermThatTakesNoParameters() {
        dashboardContext.setLinkParams(List.of(new Param("x", "5")));
        final ExpressionTerm term = ExpressionTerm.builder()
                .field("Feed")
                .condition(Condition.EQUALS)
                .literal("'${link.param.x}'")
                .takesParams(false)
                .build();
        final ExpressionOperator operator = ExpressionOperator.builder().addTerm(term).build();

        assertThat(dashboardContext.replaceExpressionForSearch(operator).getChildren()).containsExactly(term);
        assertThat(dashboardContext.replaceExpression(operator, false).getChildren()).containsExactly(term);
    }

    @Test
    void replaceExpression_literalLeftWithNoValueIsLeftOut() {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Feed")
                        .condition(Condition.EQUALS)
                        .literal("${missing}")
                        .build())
                .build();

        final ExpressionOperator replaced = dashboardContext.replaceExpression(operator, false);

        assertThat(replaced.getChildren()).isNullOrEmpty();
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

        final DashboardPane component = Mockito.mock(DashboardPane.class,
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

        final TableController tableController = Mockito.mock(TableController.class);
        Mockito.when(tableController.getId()).thenReturn(COMPONENT_ID);
        Mockito.when(tableController.getDisplayValue()).thenReturn("Table");
        Mockito.when(tableController.getSelection()).thenReturn(List.of());
        Mockito.when(tableController.getTableComponentSettings()).thenReturn(TableComponentSettings.builder()
                .columns(List.of(column))
                .build());

        Mockito.when(components.getComponents()).thenReturn(List.of(tableController));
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
