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

package stroom.ai.client;

import stroom.widget.popup.client.event.HidePopupEvent;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupPosition;
import stroom.widget.popup.client.presenter.PopupPosition.PopupLocation;
import stroom.widget.popup.client.presenter.PopupType;
import stroom.widget.tooltip.client.presenter.TooltipPresenter;
import stroom.widget.util.client.ElementUtil;
import stroom.widget.util.client.Rect;

import com.google.gwt.core.client.Scheduler;
import com.google.gwt.dom.client.Element;
import com.google.gwt.event.dom.client.ClickEvent;
import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.user.client.Window;
import com.google.inject.Inject;

import java.util.function.Consumer;

/// The tooltip of the chat's charts ([AiGanttInteraction]): Stroom's own ([TooltipPresenter]), shown below what is
/// pointed at (above where there is no room) and hidden when the pointer leaves it. Unlike an info button's, it
/// doesn't take the focus, so pointing at a chart never moves the keyboard from where it was.
///
/// A task pinned by a click has a tooltip of its own, another of Stroom's, beside it: it stays open until the task
/// is let go, takes the focus so Tab reaches its links, and passes a click on a link on (to the chat's link
/// handling), never following it.
public class AiGanttTooltip implements AiGanttInteraction.Tooltip {

    // The room between what is pointed at and its tooltip, in pixels.
    private static final int GAP = 4;

    private final TooltipPresenter tooltipPresenter;
    private final TooltipPresenter pinnedPresenter;
    // While the pinned tooltip is shown: what opens a link clicked in it, and what is told if it is closed by a
    // press outside it.
    private Consumer<String> onLink;
    private Runnable onClosed;
    private boolean pinnedShown;

    /// @param tooltipPresenter Stroom's tooltip, of what is pointed at.
    /// @param pinnedPresenter  Another, of the task pinned.
    @Inject
    public AiGanttTooltip(final TooltipPresenter tooltipPresenter, final TooltipPresenter pinnedPresenter) {
        this.tooltipPresenter = tooltipPresenter;
        this.pinnedPresenter = pinnedPresenter;
        pinnedPresenter.getView().asWidget().addDomHandler(this::onPinnedClick, ClickEvent.getType());
    }

    @Override
    public void showPinned(final SafeHtml html,
                           final Element anchor,
                           final Element chart,
                           final Consumer<String> onLink,
                           final Runnable onClosed) {
        hidePinned();
        this.onLink = onLink;
        this.onClosed = onClosed;
        pinnedShown = true;
        pinnedPresenter.getView().setHTML(html);
        ShowPopupEvent.builder(pinnedPresenter)
                .popupType(PopupType.POPUP)
                .popupPosition(new PopupPosition(boundsOf(anchor).grow(GAP), PopupLocation.RIGHT))
                .addAutoHidePartner(chart)
                .onShow(event -> focusContent())
                .onHide(event -> {
                    pinnedShown = false;
                    final Runnable closed = this.onClosed;
                    this.onClosed = null;
                    this.onLink = null;
                    if (closed != null) {
                        closed.run();
                    }
                })
                .fire();
    }

    @Override
    public void hidePinned() {
        // Not closed by a press outside it, so nothing is told.
        onClosed = null;
        if (pinnedShown) {
            pinnedShown = false;
            HidePopupEvent.builder(pinnedPresenter).autoClose(true).fire();
        }
    }

    // A link clicked in the pinned tooltip, opened by the chat rather than followed.
    private void onPinnedClick(final ClickEvent event) {
        final Element target = event.getNativeEvent().getEventTarget().cast();
        final Element link = target == null
                ? null
                : ElementUtil.findParent(target, element -> element.getTagName().equalsIgnoreCase("a"), 4);
        if (link != null) {
            event.preventDefault();
            if (onLink != null) {
                onLink.accept(link.getAttribute("href"));
            }
        }
    }

    // The pinned tooltip's content takes the focus, so the next Tab reaches its first link.
    private void focusContent() {
        Scheduler.get().scheduleDeferred(() -> {
            final Element content = pinnedPresenter.getView().asWidget().getElement().getFirstChildElement();
            if (content != null) {
                content.focus();
            }
        });
    }

    @Override
    public void show(final SafeHtml html, final Element anchor) {
        // Shown again for another anchor: a show while it is shown would hide it.
        hide();
        tooltipPresenter.getView().setHTML(html);
        ShowPopupEvent.builder(tooltipPresenter)
                .popupType(PopupType.POPUP)
                .popupPosition(new PopupPosition(boundsOf(anchor).grow(GAP), PopupLocation.BELOW))
                .fire();
    }

    @Override
    public void hide() {
        HidePopupEvent.builder(tooltipPresenter).autoClose(true).fire();
    }

    // An element's bounds on the page: an SVG element has no offsets, so its client rectangle, scrolled.
    private static Rect boundsOf(final Element element) {
        final double scrollLeft = Window.getScrollLeft();
        final double scrollTop = Window.getScrollTop();
        return new Rect(top(element) + scrollTop, bottom(element) + scrollTop, left(element) + scrollLeft,
                right(element) + scrollLeft);
    }

    private static native double top(Element element) /*-{
        return element.getBoundingClientRect().top;
    }-*/;

    private static native double bottom(Element element) /*-{
        return element.getBoundingClientRect().bottom;
    }-*/;

    private static native double left(Element element) /*-{
        return element.getBoundingClientRect().left;
    }-*/;

    private static native double right(Element element) /*-{
        return element.getBoundingClientRect().right;
    }-*/;
}
