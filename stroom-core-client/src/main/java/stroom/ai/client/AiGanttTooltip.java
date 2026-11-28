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
import stroom.widget.util.client.Rect;

import com.google.gwt.dom.client.Element;
import com.google.gwt.safehtml.shared.SafeHtml;
import com.google.gwt.user.client.Window;
import com.google.inject.Inject;

/// The tooltip of the chat's charts ([AiGanttInteraction]): Stroom's own ([TooltipPresenter]), shown below what is
/// pointed at (above where there is no room) and hidden when the pointer leaves it. Unlike an info button's, it
/// doesn't take the focus, so pointing at a chart never moves the keyboard from where it was.
public class AiGanttTooltip implements AiGanttInteraction.Tooltip {

    // The room between what is pointed at and its tooltip, in pixels.
    private static final int GAP = 4;

    private final TooltipPresenter tooltipPresenter;

    /// @param tooltipPresenter Stroom's tooltip.
    @Inject
    public AiGanttTooltip(final TooltipPresenter tooltipPresenter) {
        this.tooltipPresenter = tooltipPresenter;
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
