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

import stroom.ai.client.AiSpanEventsPresenter.AiSpanEventsView;
import stroom.widget.util.client.ElementUtil;

import com.google.gwt.dom.client.Element;
import com.google.gwt.event.dom.client.ClickEvent;
import com.google.gwt.user.client.ui.FlowPanel;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.SimplePanel;
import com.google.gwt.user.client.ui.Widget;
import com.gwtplatform.mvp.client.View;
import com.gwtplatform.mvp.client.ViewImpl;

import java.util.function.Consumer;

/// The events dialog's view: the note of why there are no events or why their times are in UTC (no line where
/// there is none), then the grid in its pager filling the rest of the dialog; a click on an event's link passed on
/// (to the chat's link handling), never followed.
public class AiSpanEventsViewImpl extends ViewImpl implements AiSpanEventsView {

    private final FlowPanel panel = new FlowPanel();
    private final Label note = new Label();
    private final SimplePanel data = new SimplePanel();
    private Consumer<String> onLink;

    /// Makes the dialog's panel.
    public AiSpanEventsViewImpl() {
        panel.setStyleName("max ai-span-events");
        note.setStyleName("ai-span-events-note");
        data.setStyleName("ai-span-events-data form-control-border form-control-background");
        panel.add(note);
        panel.add(data);
        panel.addDomHandler(this::onClick, ClickEvent.getType());
    }

    @Override
    public Widget asWidget() {
        return panel;
    }

    @Override
    public void setDataView(final View view) {
        data.setWidget(view.asWidget());
    }

    @Override
    public void setNote(final String text) {
        note.setText(text);
    }

    @Override
    public void setOnLink(final Consumer<String> onLink) {
        this.onLink = onLink;
    }

    private void onClick(final ClickEvent event) {
        final Element target = event.getNativeEvent().getEventTarget().cast();
        final Element link = target == null
                ? null
                : ElementUtil.findParent(target, element -> element.getTagName().equalsIgnoreCase("a"), 3);
        if (link != null && link.hasClassName(AiSpanEventsGrid.LINK_CLASS)) {
            event.preventDefault();
            if (onLink != null) {
                onLink.accept(link.getAttribute("href"));
            }
        }
    }
}
