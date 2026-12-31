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

package stroom.widget.datepicker.client;

import stroom.docref.HasDisplayValue;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.widget.form.client.FormGroup;
import stroom.widget.selection.client.SelectionBox;
import stroom.widget.valuespinner.client.ValueSpinner;

import com.google.gwt.core.client.GWT;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.user.client.ui.Composite;
import com.google.gwt.user.client.ui.Widget;

/// A time zone: how it is given (local, UTC, an id or an offset), then the id or the offset as
/// chosen. Where it is the time zone of something that runs on a server, as an analytic rule's,
/// Local is left out ([#leaveLocalOut(String, String)]), and no time zone (null) is shown as UTC.
/// Its markup is `TimeZoneBox.ui.xml`.
public final class TimeZoneBox extends Composite {

    private static final Binder BINDER = GWT.create(Binder.class);

    @UiField
    FormGroup timeZoneGroup;
    @UiField
    FormGroup timeZoneIdGroup;
    @UiField
    FormGroup timeZoneOffsetGroup;
    @UiField
    SelectionBox<Choice> timeZoneUse;
    @UiField
    SelectionBox<String> timeZoneId;
    @UiField
    ValueSpinner timeZoneOffsetHours;

    // The offset's minutes, which can't be set here, as browsers don't support minute offsets: kept
    // as they were set, so a time zone that has them keeps them
    private int timeZoneOffsetMinutes;
    private boolean localLeftOut;
    // Whether no time zone was set, where Local is left out: it is shown as UTC, and kept as none
    private boolean noneSet;
    private Runnable onChange;

    public TimeZoneBox() {
        final Widget widget = BINDER.createAndBindUi(this);
        timeZoneUse.setOnChange(use -> onPartChange());
        timeZoneId.setOnChange(id -> onPartChange());
        timeZoneOffsetHours.setOnChange(hours -> onPartChange());
        timeZoneUse.addItem(Choice.LOCAL);
        timeZoneUse.addItem(Choice.UTC);
        timeZoneUse.addItem(Choice.ID);
        timeZoneUse.addItem(Choice.OFFSET);
        timeZoneUse.setValue(Choice.UTC);

        // Only the ids of places are offered, as a time zone is given by no other.
        for (final String tz : MomentJs.getTimeZoneIds()) {
            if (UserTimeZone.isPlaceId(tz)) {
                timeZoneId.addItem(tz);
            }
        }

        timeZoneOffsetHours.setMin(-12);
        timeZoneOffsetHours.setMax(12);
        timeZoneOffsetHours.setValue(0);
        timeZoneOffsetHours.setMinStep(1);
        timeZoneOffsetHours.setMaxStep(1);

        changeVisible();

        initWidget(widget);
    }

    /// Leaves Local out, for the time zone of something that runs with no user, on a server, as an
    /// analytic rule or a report: Local is the zone of a user's browser, and means nothing there. So
    /// the box offers the three forms of a zone: UTC, the id of a place and an offset. What has no
    /// time zone set runs in UTC, and never in the zone of a user's preference, so no time zone
    /// (null) is shown as UTC, and stays no time zone until the user picks another.
    ///
    /// @param label    The label of the time zone, as "Time Zone".
    /// @param helpText What the time zone is for, and what none set means.
    public void leaveLocalOut(final String label, final String helpText) {
        localLeftOut = true;
        noneSet = true;
        timeZoneUse.clear();
        timeZoneUse.addItem(Choice.UTC);
        timeZoneUse.addItem(Choice.ID);
        timeZoneUse.addItem(Choice.OFFSET);
        timeZoneUse.setValue(Choice.UTC);
        timeZoneGroup.setLabel(label);
        timeZoneGroup.setHelpText(helpText);
        timeZoneGroup.setScreenReaderText("UTC, Id or Offset. Default is UTC.");
        changeVisible();
    }

    /// @return The time zone, or null if none was set ([#setUserTimeZone(UserTimeZone)]) where Local is
    /// left out ([#leaveLocalOut(String, String)]) and it is still shown as UTC, which none set is.
    public UserTimeZone getUserTimeZone() {
        if (localLeftOut && noneSet && Choice.UTC.equals(timeZoneUse.getValue())) {
            return null;
        }
        return UserTimeZone.builder()
                .use(getTimeZoneUse())
                .id(timeZoneId.getValue())
                .offsetHours(timeZoneOffsetHours.getIntValue())
                .offsetMinutes(timeZoneOffsetMinutes)
                .build();
    }

    /// @param userTimeZone The time zone, or null: no time zone, shown as UTC, where Local is left
    ///                     out, else no change.
    public void setUserTimeZone(final UserTimeZone userTimeZone) {
        noneSet = userTimeZone == null;
        if (userTimeZone != null) {
            timeZoneUse.setValue(choiceOf(userTimeZone.getUse()));
            timeZoneId.setValue(userTimeZone.getId());
            timeZoneOffsetHours.setValue(userTimeZone.getOffsetHours());
            timeZoneOffsetMinutes = userTimeZone.getOffsetMinutes() != null
                    ? userTimeZone.getOffsetMinutes()
                    : 0;
            changeVisible();
        } else if (localLeftOut) {
            timeZoneUse.setValue(Choice.UTC);
            changeVisible();
        }
    }

    /// @return How the time zone is given.
    public Use getTimeZoneUse() {
        final Choice choice = timeZoneUse.getValue();
        return choice == null
                ? null
                : choice.use;
    }

    public void setTimeZoneUse(final Use use) {
        this.timeZoneUse.setValue(choiceOf(use));
        changeVisible();
    }

    public String getTimeZoneId() {
        return this.timeZoneId.getValue();
    }

    public void setTimeZoneId(final String timeZoneId) {
        this.timeZoneId.setValue(timeZoneId);
    }

    public Integer getTimeZoneOffsetHours() {
        final int val = this.timeZoneOffsetHours.getIntValue();
        if (val == 0) {
            return null;
        }
        return val;
    }

    public void setTimeZoneOffsetHours(final Integer timeZoneOffsetHours) {
        if (timeZoneOffsetHours == null) {
            this.timeZoneOffsetHours.setValue(0);
        } else {
            this.timeZoneOffsetHours.setValue(timeZoneOffsetHours);
        }
    }

    public Integer getTimeZoneOffsetMinutes() {
        return timeZoneOffsetMinutes == 0
                ? null
                : timeZoneOffsetMinutes;
    }

    public void setTimeZoneOffsetMinutes(final Integer timeZoneOffsetMinutes) {
        this.timeZoneOffsetMinutes = timeZoneOffsetMinutes != null
                ? timeZoneOffsetMinutes
                : 0;
    }

    public void changeVisible() {
        timeZoneIdGroup.setVisible(Use.ID.equals(getTimeZoneUse()));
        timeZoneOffsetGroup.setVisible(Use.OFFSET.equals(getTimeZoneUse()));
    }

    /// Makes the time zone read only: it can be read and stays in the tab order, but none of its
    /// parts can be changed. It looks like the normal fields with their values greyed.
    ///
    /// @param readOnly Whether the time zone is read only.
    public void setReadOnly(final boolean readOnly) {
        timeZoneUse.setReadOnly(readOnly);
        timeZoneId.setReadOnly(readOnly);
        timeZoneOffsetHours.setReadOnly(readOnly);
    }

    /// Enables or disables every part of the time zone.
    ///
    /// @param enabled Whether the time zone can be changed.
    public void setEnabled(final boolean enabled) {
        timeZoneUse.setEnabled(enabled);
        timeZoneId.setEnabled(enabled);
        timeZoneOffsetHours.setEnabled(enabled);
    }

    // A part changed by the user: Use may show or hide the id or the offset
    private void onPartChange() {
        changeVisible();
        fireChange();
    }

    private void fireChange() {
        if (onChange != null) {
            onChange.run();
        }
    }

    /// @param onChange Run when the user changes any part of the time zone, or null for nothing.
    public void setOnChange(final Runnable onChange) {
        this.onChange = onChange;
    }

    // The choice of how a time zone is given. Where Local is left out, a time zone of Local, or of
    // no use, is run in UTC on the server, so it is shown as UTC
    private Choice choiceOf(final Use use) {
        if (use == null) {
            return Choice.UTC;
        }
        switch (use) {
            case LOCAL:
                return localLeftOut
                        ? Choice.UTC
                        : Choice.LOCAL;
            case ID:
                return Choice.ID;
            case OFFSET:
                return Choice.OFFSET;
            default:
                return Choice.UTC;
        }
    }

    interface Binder extends UiBinder<Widget, TimeZoneBox> {

    }


    // --------------------------------------------------------------------------------


    // How a time zone is given, as the box lists it
    private enum Choice implements HasDisplayValue {
        LOCAL(Use.LOCAL.getDisplayValue(), Use.LOCAL),
        UTC(Use.UTC.getDisplayValue(), Use.UTC),
        ID(Use.ID.getDisplayValue(), Use.ID),
        OFFSET(Use.OFFSET.getDisplayValue(), Use.OFFSET);

        private final String displayValue;
        private final Use use;

        Choice(final String displayValue, final Use use) {
            this.displayValue = displayValue;
            this.use = use;
        }

        @Override
        public String getDisplayValue() {
            return displayValue;
        }

        @Override
        public String toString() {
            return displayValue;
        }
    }
}
