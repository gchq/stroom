/*
 * Copyright 2021 Crown Copyright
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

package stroom.preferences.client;

import stroom.config.global.shared.UserPreferencesResource;
import stroom.dispatch.client.RestFactory;
import stroom.editor.client.presenter.CurrentPreferences;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.task.client.TaskMonitorFactory;
import stroom.ui.config.shared.AceEditorTheme;
import stroom.ui.config.shared.Theme;
import stroom.ui.config.shared.ThemeCssUtil;
import stroom.ui.config.shared.ThemeType;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
import stroom.ui.config.shared.UserPreferencesSectionRequest;
import stroom.widget.datepicker.client.ClientTimeZone;
import stroom.widget.util.client.ClientStringUtil;

import com.google.gwt.core.client.GWT;
import com.google.gwt.dom.client.Element;
import com.google.gwt.user.client.ui.RootPanel;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.inject.Singleton;

@Singleton
public class UserPreferencesManager {

    private static final UserPreferencesResource PREFERENCES_RESOURCE = GWT.create(UserPreferencesResource.class);
    private final RestFactory restFactory;
    private final CurrentPreferences currentPreferences;

    private UserPreferences currentUserPreferences;

    @Inject
    public UserPreferencesManager(final RestFactory restFactory,
                                  final CurrentPreferences currentPreferences) {
        this.restFactory = restFactory;
        this.currentPreferences = currentPreferences;
    }

    public void fetch(final Consumer<UserPreferences> consumer, final TaskMonitorFactory taskMonitorFactory) {
        restFactory
                .create(PREFERENCES_RESOURCE)
                .method(UserPreferencesResource::fetch)
                .onSuccess(consumer)
                .taskMonitorFactory(taskMonitorFactory)
                .exec();
    }

    /// Reads the default preferences, to show them in place of the user's own.
    ///
    /// @param consumer           Given the default preferences.
    /// @param taskMonitorFactory Shows them being read.
    public void fetchDefault(final Consumer<UserPreferences> consumer, final TaskMonitorFactory taskMonitorFactory) {
        restFactory
                .create(PREFERENCES_RESOURCE)
                .method(UserPreferencesResource::fetchDefault)
                .onSuccess(consumer)
                .taskMonitorFactory(taskMonitorFactory)
                .exec();
    }

    public void update(final UserPreferences userPreferences,
                       final Consumer<Boolean> consumer,
                       final TaskMonitorFactory taskMonitorFactory) {
        restFactory
                .create(PREFERENCES_RESOURCE)
                .method(res -> res.update(userPreferences))
                .onSuccess(consumer)
                .taskMonitorFactory(taskMonitorFactory)
                .exec();
    }

    /// Makes the values of one section of the preferences given the default for everyone who has not chosen their
    /// own, and clears the user's own values of it. Needs the Manage Properties permission.
    ///
    /// @param section            The section, e.g. [UserPreferencesSection#THEME].
    /// @param userPreferences    The preferences to take the section's values from.
    /// @param consumer           Given the user's preferences afterwards.
    /// @param taskMonitorFactory Shows the change in progress.
    public void setSectionAsDefault(final UserPreferencesSection section,
                                    final UserPreferences userPreferences,
                                    final Consumer<UserPreferences> consumer,
                                    final TaskMonitorFactory taskMonitorFactory) {
        final UserPreferencesSectionRequest request = new UserPreferencesSectionRequest(section, userPreferences);
        restFactory
                .create(PREFERENCES_RESOURCE)
                .method(res -> res.setSectionAsDefault(request))
                .onSuccess(consumer)
                .taskMonitorFactory(taskMonitorFactory)
                .exec();
    }

    /// Clears the user's own values of one section of the preferences, so that they follow the default.
    ///
    /// @param section            The section.
    /// @param consumer           Given the user's preferences afterwards.
    /// @param taskMonitorFactory Shows the change in progress.
    public void resetSectionToDefault(final UserPreferencesSection section,
                                      final Consumer<UserPreferences> consumer,
                                      final TaskMonitorFactory taskMonitorFactory) {
        final UserPreferencesSectionRequest request = new UserPreferencesSectionRequest(section, null);
        restFactory
                .create(PREFERENCES_RESOURCE)
                .method(res -> res.resetSectionToDefault(request))
                .onSuccess(consumer)
                .taskMonitorFactory(taskMonitorFactory)
                .exec();
    }

    /// Clears every user's own values of one section of the preferences, so that everyone follows the default for
    /// it. Needs the Manage Properties permission.
    ///
    /// @param section            The section.
    /// @param consumer           Given how many users' preferences were changed.
    /// @param taskMonitorFactory Shows the change in progress.
    public void resetSectionForAllUsers(final UserPreferencesSection section,
                                        final Consumer<Integer> consumer,
                                        final TaskMonitorFactory taskMonitorFactory) {
        final UserPreferencesSectionRequest request = new UserPreferencesSectionRequest(section, null);
        restFactory
                .create(PREFERENCES_RESOURCE)
                .method(res -> res.resetSectionForAllUsers(request))
                .onSuccess(consumer)
                .taskMonitorFactory(taskMonitorFactory)
                .exec();
    }

    public void setCurrentPreferences(final UserPreferences userPreferences) {
        this.currentUserPreferences = userPreferences;
        applyUserPreferences(this.currentPreferences, userPreferences);

        final Element element = RootPanel.getBodyElement().getParentElement();
        final String className = getCurrentPreferenceClasses();
        element.setClassName(className);

        ClientTimeZone.setTimeZone(getTimeZone(currentUserPreferences));
    }

    private String getTimeZone(final UserPreferences userPreferences) {
        final UserTimeZone userTimeZone = userPreferences.getTimeZone();
        String timeZone = null;
        switch (userTimeZone.getUse()) {
            case UTC: {
                timeZone = "UTC";
                break;
            }
            case ID: {
                timeZone = userTimeZone.getId();
                break;
            }
            case OFFSET: {
                timeZone = getPosixOffset(userTimeZone);
                break;
            }
        }
        return timeZone;
    }

    /**
     * An offset specifies the hours, and optionally minutes and seconds, difference from UTC.
     * It has the format hh[:mm[:ss]] optionally with a leading sign (+ or -).
     * The positive sign is used for zones west of Greenwich.
     * (Note that this is the opposite of the ISO-8601 sign convention which is output on format.)
     * hh can have one or two digits; mm and ss (if used) must have two.
     *
     * @param userTimeZone The user time zone to get the POSIX compliant offset string for.
     * @return The POSIX compliant timezone offset string.
     */
    private String getPosixOffset(final UserTimeZone userTimeZone) {

        final int hours = Objects.requireNonNullElse(userTimeZone.getOffsetHours(), 0);
        int minutes = Objects.requireNonNullElse(userTimeZone.getOffsetMinutes(), 0);

        // FIXME:  Browsers don't support minute offsets so disable this for now.
        minutes = 0;

        String offset = "";
        if (hours != 0 && minutes != 0) {
            final String hoursString = "" + hours;
            final String minutesString = ClientStringUtil.zeroPad(2, minutes);
            offset = hoursString + ":" + minutesString;
            if (hours >= 0 && minutes >= 0) {
                offset = "-" + offset;
            } else {
                offset = "+" + offset;
            }
        } else if (hours != 0) {
            offset = "" + hours;
            if (hours >= 0) {
                offset = "-" + offset;
            } else {
                offset = "+" + offset;
            }
        }

        return "Etc/GMT" + offset;
    }

    public UserPreferences getCurrentUserPreferences() {
        return currentUserPreferences;
    }

    public CurrentPreferences getCurrentPreferences() {
        return currentPreferences;
    }

    public ThemeType geCurrentThemeType() {
        return Theme.getThemeType(currentPreferences.getTheme());
    }

    /**
     * @return A space delimited list of css classes for theme, density, font and font size.
     */
    public String getCurrentPreferenceClasses() {
        return ThemeCssUtil.getCurrentPreferenceClasses(currentUserPreferences);
    }

    public boolean isHideConditionalStyles() {
        return Objects.requireNonNullElse(currentUserPreferences.getHideConditionalStyles(), false);
    }

    public List<String> getThemes() {
        return Theme.getThemeNames();
    }

    public List<String> getFonts() {
        return ThemeCssUtil.getFonts();
    }

    public List<String> getEditorThemes(final ThemeType themeType) {
        return AceEditorTheme.getThemesByType(Objects.requireNonNull(themeType))
                .stream()
                .map(AceEditorTheme::getName)
                .collect(Collectors.toList());
    }

    public String getDefaultEditorTheme(final ThemeType themeType) {
        final AceEditorTheme aceEditorTheme = themeType.isLight()
                ? AceEditorTheme.DEFAULT_LIGHT_THEME
                : AceEditorTheme.DEFAULT_DARK_THEME;
        return aceEditorTheme.getName();
    }

    public boolean isUtc() {
        if (currentUserPreferences != null &&
            currentUserPreferences.getTimeZone() != null &&
            currentUserPreferences.getTimeZone().getUse() != null &&
            currentUserPreferences.getTimeZone().getUse() != Use.UTC) {
            return false;
        }
        return true;
    }

    static CurrentPreferences buildCurrentPreferences(final UserPreferences userPreferences) {
        Objects.requireNonNull(userPreferences);
        final CurrentPreferences currentPreferences = new CurrentPreferences();
        applyUserPreferences(currentPreferences, userPreferences);
        return currentPreferences;
    }

    static void applyUserPreferences(final CurrentPreferences currentPreferences,
                                     final UserPreferences userPreferences) {
        currentPreferences.setTheme(userPreferences.getTheme());
        currentPreferences.setEditorTheme(userPreferences.getEditorTheme());
        currentPreferences.setEditorKeyBindings(userPreferences.getEditorKeyBindings().name());
        currentPreferences.setEditorLiveAutoCompletion(userPreferences.getEditorLiveAutoCompletion());
    }
}
