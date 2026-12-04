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

import stroom.preferences.client.UserPreferencesManager;
import stroom.svg.shared.SvgImage;
import stroom.util.client.ClipboardUtil;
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
import com.google.gwt.user.client.Timer;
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

    /// The class of a hover tooltip's popup: its background 80% opaque, the pointer passing through it.
    static final String HOVER_POPUP_CLASS = "ai-gantt-tooltip-popup--hover";
    /// The class of a pinned tooltip's popup: opaque.
    static final String PINNED_POPUP_CLASS = "ai-gantt-tooltip-popup--pinned";
    // The class of a marker's diamond, telling a marker's task apart from a bar's.
    private static final String MARKER_CLASS = "ai-gantt-marker";
    // The class of Stroom's popup the tooltips are shown in.
    private static final String POPUP_CLASS = "simplePopup-popup";
    // The room between what is pointed at and its tooltip, in pixels.
    private static final int GAP = 4;
    // What the copy button says once it has copied, and for how long.
    private static final String COPIED = "Copied";
    private static final int COPIED_MS = 1_500;

    private final TooltipPresenter tooltipPresenter;
    private final TooltipPresenter pinnedPresenter;
    private final AiGanttTooltips.Offsets offsets;
    // While the pinned tooltip is shown: what opens a link clicked in it, and what is told if it is closed by a
    // press outside it.
    private Consumer<String> onLink;
    private Runnable onClosed;
    private boolean pinnedShown;

    /// @param tooltipPresenter       Stroom's tooltip, of what is pointed at.
    /// @param pinnedPresenter        Another, of the task pinned.
    /// @param userPreferencesManager The user's preferences, for their time zone ([AiGanttZoneOffsets]).
    @Inject
    public AiGanttTooltip(final TooltipPresenter tooltipPresenter,
                          final TooltipPresenter pinnedPresenter,
                          final UserPreferencesManager userPreferencesManager) {
        this.tooltipPresenter = tooltipPresenter;
        this.pinnedPresenter = pinnedPresenter;
        this.offsets = new AiGanttZoneOffsets(userPreferencesManager);
        pinnedPresenter.getView().asWidget().addDomHandler(this::onPinnedClick, ClickEvent.getType());
    }

    @Override
    public AiGanttTooltips.Offsets offsets() {
        return offsets;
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
                // Clear of the task clicked, as a hover tooltip is (asked for by the user 2026-11-29: beside it, it hid
                // the task and those near it).
                .popupPosition(position(anchor))
                .addAutoHidePartner(chart)
                .onShow(event -> {
                    markPopup(pinnedPresenter, PINNED_POPUP_CLASS, HOVER_POPUP_CLASS);
                    focusContent();
                })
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

    // A link clicked in the pinned tooltip, opened by the chat rather than followed; its copy button copying its
    // name.
    private void onPinnedClick(final ClickEvent event) {
        final Element target = event.getNativeEvent().getEventTarget().cast();
        final Element copy = target == null
                ? null
                : ElementUtil.findParent(target, element -> hasClass(element, AiGanttTooltips.COPY_CLASS), 4);
        if (copy != null) {
            event.preventDefault();
            if (ClipboardUtil.copy(copy.getAttribute(AiGanttTooltips.COPY_TEXT_ATTRIBUTE))) {
                flashCopied(copy);
            }
            return;
        }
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

    // Shows for a moment that the copy button copied: its icon a tick, its title and label "Copied".
    private static void flashCopied(final Element button) {
        final Element icon = ElementUtil.findChild(button, "svgIcon");
        final String iconHtml = icon == null
                ? null
                : icon.getInnerHTML();
        final String title = button.getTitle();
        if (icon != null) {
            icon.setInnerHTML(SvgImage.OK.getSvg());
        }
        button.setTitle(COPIED);
        button.setAttribute("aria-label", COPIED);
        new Timer() {
            @Override
            public void run() {
                if (icon != null) {
                    icon.setInnerHTML(iconHtml);
                }
                button.setTitle(title);
                button.setAttribute("aria-label", title);
            }
        }.schedule(COPIED_MS);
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
                .popupPosition(position(anchor))
                .fire();
        markPopup(tooltipPresenter, HOVER_POPUP_CLASS, PINNED_POPUP_CLASS);
    }

    // Gives the popup a tooltip is shown in its class (and takes the other's off, should Stroom reuse it).
    private static void markPopup(final TooltipPresenter presenter, final String add, final String remove) {
        final Element popup = ElementUtil.findParent(presenter.getView().asWidget().getElement(), element ->
                hasClass(element, POPUP_CLASS), 8);
        if (popup != null) {
            popup.removeClassName(remove);
            popup.addClassName(add);
        }
    }

    // Whether an element has a class, read from its class attribute: hasClassName reads className, an
    // SVGAnimatedString on an SVG element, and throws there (the headless checks of 2026-11-29: no hover tooltip and
    // no copy from a click on the copy icon). A whole class, not a part of one ("ai-gantt" isn't "ai-gantt-task").
    static boolean hasClass(final Element element, final String className) {
        return (" " + element.getAttribute("class") + " ").contains(" " + className + " ");
    }

    // Where a tooltip goes: one of a chart's bar or marker, hovered or pinned, out of the way of its row
    // (AiGanttTooltips#placement), above or below it; one of anything else (a legend item, the help button) below it.
    private static PopupPosition position(final Element anchor) {
        final Rect bounds = boundsOf(anchor);
        final Element chart = ElementUtil.findParent(anchor, element ->
                hasClass(element, AiMermaidCharts.CHART_CLASS), 12);
        if (chart == null || (!anchor.hasAttribute(AiGanttChart.TASK_ATTRIBUTE)
                              && !anchor.hasAttribute(AiGanttChart.EDGE_ATTRIBUTE))) {
            return new PopupPosition(bounds.grow(GAP), PopupLocation.BELOW);
        }
        final Rect chartBounds = boundsOf(chart);
        final double scrollTop = Window.getScrollTop();
        final boolean marker = anchor.hasAttribute(AiGanttChart.EDGE_ATTRIBUTE)
                               || ElementUtil.findChild(anchor, element -> hasClass(element, MARKER_CLASS)) != null;
        final AiGanttTooltips.Placement placement = AiGanttTooltips.placement(
                new AiGanttTooltips.Box(bounds.getTop(), bounds.getBottom(), bounds.getLeft(), bounds.getRight()),
                new AiGanttTooltips.Box(Math.max(chartBounds.getTop(), scrollTop),
                        Math.min(chartBounds.getBottom(), scrollTop + Window.getClientHeight()),
                        chartBounds.getLeft(), chartBounds.getRight()), marker);
        // The band holds the gap above and below; the sides as wide as the gap too.
        final AiGanttTooltips.Box band = placement.band();
        return new PopupPosition(new Rect(band.top(), band.bottom(), band.left() - GAP, band.right() + GAP),
                placement.above()
                        ? PopupLocation.ABOVE
                        : PopupLocation.BELOW);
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
