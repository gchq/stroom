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

package stroom.dashboard.client.table;

import stroom.dashboard.client.main.DashboardContext;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;

import com.google.gwt.junit.GWTMockUtilities;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Method;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestTablePresenter {

    private TablePresenter presenter;
    private DashboardContext dashboardContext;

    @BeforeEach
    void setUp() {
        // The presenter's fields are made with GWT.create, which only works in a browser.
        GWTMockUtilities.disarm();

        // The presenter's constructor builds GWT widgets, which only works in a browser, so mock it
        // and drive the real method under test (updateSelectionFilter) in isolation.
        presenter = Mockito.mock(TablePresenter.class);

        dashboardContext = Mockito.mock(DashboardContext.class);
        Mockito.when(presenter.getDashboardContext()).thenReturn(dashboardContext);
        Mockito.when(presenter.getTableComponentSettings())
                .thenReturn(TableComponentSettings.builder().build());
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    /**
     * Regression test for gh-5112. Changing a table's selection filter must immediately notify the
     * components that inherit from it (associated visualisations and tables) by firing a component
     * change event, rather than only taking effect once the component is next clicked.
     */
    @Test
    void updatingSelectionFilterNotifiesDependentComponents() {
        final ExpressionOperator filter = ExpressionOperator.builder().op(Op.AND).build();
        Mockito.when(dashboardContext.createSelectionHandlerExpression(Mockito.any()))
                .thenReturn(Optional.of(filter));

        final boolean changed = updateSelectionFilter();

        assertThat(changed).isTrue();
        Mockito.verify(dashboardContext).fireComponentChangeEvent(presenter);
    }

    @Test
    void reapplyingTheSameSelectionFilterDoesNotNotifyAgain() {
        final ExpressionOperator filter = ExpressionOperator.builder().op(Op.AND).build();
        Mockito.when(dashboardContext.createSelectionHandlerExpression(Mockito.any()))
                .thenReturn(Optional.of(filter));

        // First application stores the filter and fires once.
        updateSelectionFilter();
        Mockito.clearInvocations(dashboardContext);

        // Re-applying an unchanged filter must not fire another change event.
        final boolean changed = updateSelectionFilter();

        assertThat(changed).isFalse();
        Mockito.verify(dashboardContext, Mockito.never()).fireComponentChangeEvent(Mockito.any());
    }

    @Test
    void changingToADifferentSelectionFilterNotifiesAgain() {
        final ExpressionOperator first = ExpressionOperator.builder().op(Op.AND).build();
        final ExpressionOperator second = ExpressionOperator.builder().op(Op.OR).build();
        // Chained (not varargs) to return a different filter on each call without an unchecked warning.
        Mockito.when(dashboardContext.createSelectionHandlerExpression(Mockito.any()))
                .thenReturn(Optional.of(first))
                .thenReturn(Optional.of(second));

        updateSelectionFilter();
        Mockito.clearInvocations(dashboardContext);

        final boolean changed = updateSelectionFilter();

        assertThat(changed).isTrue();
        Mockito.verify(dashboardContext).fireComponentChangeEvent(presenter);
    }

    /**
     * Invokes the private {@code updateSelectionFilter()} on the real presenter instance. It is
     * private rather than exposed purely for this test, so reach it reflectively; Mockito leaves
     * private methods un-intercepted, so the real body runs against the stubbed collaborators.
     */
    private boolean updateSelectionFilter() {
        try {
            final Method method = TablePresenter.class.getDeclaredMethod("updateSelectionFilter");
            method.setAccessible(true);
            return (boolean) method.invoke(presenter);
        } catch (final ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }
}
