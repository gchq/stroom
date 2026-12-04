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

package stroom.config.global.impl;

import stroom.ui.config.shared.AceEditorTheme;
import stroom.ui.config.shared.Theme;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;

/// The user preferences as they are stored: a JSON object per user, and one for the default, each holding only
/// the properties set in it. A user's preferences are, property by property, their own value, else the default's,
/// else the built-in one ([UserPreferences#builder()]). A record written before sections could be reset holds
/// every property, so it reads as it did then.
///
/// The Stroom AI settings ([UserPreferencesSection#STROOM_AI]) are never taken from the default record, as their
/// defaults are kept in the Stroom AI configuration.
public final class UserPreferencesJson {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UserPreferencesJson.class);

    private UserPreferencesJson() {
        // Static methods only.
    }

    /// @param userPreferences The preferences.
    /// @return The preferences as a JSON object, holding the properties that are set.
    public static ObjectNode toNode(final UserPreferences userPreferences) {
        // Read back from the text, so numbers compare equal to those read from the database.
        return parse(JsonUtil.writeValueAsString(userPreferences, false));
    }

    /// @param json A stored preferences record.
    /// @return The record as a JSON object; an empty one if it is null or not an object.
    public static ObjectNode parse(final String json) {
        if (json != null) {
            final JsonNode node = JsonUtil.getMapper().readTree(json);
            if (node != null && node.isObject()) {
                return (ObjectNode) node;
            }
        }
        return JsonUtil.getMapper().createObjectNode();
    }

    /// @param node A preferences record.
    /// @return The record as it is stored: indented, its properties in name order.
    public static String write(final ObjectNode node) {
        final List<String> names = new ArrayList<>(propertyNames(node));
        names.sort(String::compareTo);
        final ObjectNode sorted = JsonUtil.getMapper().createObjectNode();
        for (final String name : names) {
            sorted.set(name, node.get(name));
        }
        return JsonUtil.writeValueAsString(sorted, true);
    }

    /// @param node    A user's preferences, as [#effective(ObjectNode, ObjectNode)] gives them.
    /// @param ownerId Who they are for, to log a value that is no longer valid.
    /// @return The preferences, with a theme that is no longer valid replaced by the default.
    public static UserPreferences toPreferences(final ObjectNode node, final String ownerId) {
        return withValidThemes(JsonUtil.readValue(JsonUtil.writeValueAsString(node, false), UserPreferences.class),
                ownerId);
    }

    /// A user's preferences: for each property, their own value, else the default's, else the built-in one.
    ///
    /// @param defaults The default record, or null if there is none.
    /// @param own      The user's own record, or null if they have none.
    /// @return The preferences.
    public static ObjectNode effective(final ObjectNode defaults, final ObjectNode own) {
        final ObjectNode result = builtIn();
        if (defaults != null) {
            for (final Entry<String, JsonNode> entry : defaults.properties()) {
                if (!isOwnOnly(entry.getKey())) {
                    result.set(entry.getKey(), entry.getValue());
                }
            }
        }
        if (own != null) {
            for (final Entry<String, JsonNode> entry : own.properties()) {
                result.set(entry.getKey(), entry.getValue());
            }
        }
        return result;
    }

    /// What a user's own record becomes when they save their preferences: the properties they changed are set (or
    /// removed, if no longer set), the others left as they were, so a value they never changed keeps following
    /// the default.
    ///
    /// @param own       The user's own record, or null if they have none.
    /// @param before    The user's preferences before the save, as [#effective(ObjectNode, ObjectNode)] gave them.
    /// @param submitted The preferences saved.
    /// @return The user's new record.
    public static ObjectNode ownAfterUpdate(final ObjectNode own,
                                            final ObjectNode before,
                                            final ObjectNode submitted) {
        final ObjectNode result = own != null
                ? own.deepCopy()
                : JsonUtil.getMapper().createObjectNode();
        final Set<String> names = new LinkedHashSet<>(propertyNames(before));
        names.addAll(propertyNames(submitted));
        for (final String name : names) {
            final JsonNode value = submitted.get(name);
            if (!Objects.equals(value, before.get(name))) {
                if (value == null) {
                    result.remove(name);
                } else {
                    result.set(name, value);
                }
            }
        }
        return result;
    }

    /// @param target  A record.
    /// @param source  Preferences to take the section's values from.
    /// @param section The section.
    /// @return A copy of the record with the section's values of the source (those not set in it removed).
    public static ObjectNode withSection(final ObjectNode target,
                                         final ObjectNode source,
                                         final UserPreferencesSection section) {
        final ObjectNode result = withoutSection(target, section);
        for (final String name : section.getPropertyNames()) {
            final JsonNode value = source.get(name);
            if (value != null) {
                result.set(name, value);
            }
        }
        return result;
    }

    /// @param target  A record.
    /// @param section The section.
    /// @return A copy of the record without the section's values.
    public static ObjectNode withoutSection(final ObjectNode target, final UserPreferencesSection section) {
        final ObjectNode result = target.deepCopy();
        for (final String name : section.getPropertyNames()) {
            result.remove(name);
        }
        return result;
    }

    /// Replaces a theme or editor theme name that is no longer valid, e.g. from an older version, with the
    /// default one.
    ///
    /// @param userPreferences The preferences.
    /// @param ownerId         Who they are for, to log the change.
    /// @return The preferences, changed if they need to be.
    public static UserPreferences withValidThemes(final UserPreferences userPreferences, final String ownerId) {
        boolean hasChanged = false;
        String stroomThemeName = userPreferences.getTheme();
        if (!Theme.isValidTheme(stroomThemeName)) {
            LOGGER.warn("User preferences for user '{}' contains invalid Stroom theme name '{}', "
                        + "changing it to default theme '{}'",
                    ownerId, stroomThemeName, UserPreferences.DEFAULT_THEME_NAME);
            stroomThemeName = UserPreferences.DEFAULT_THEME_NAME;
            hasChanged = true;
        }

        String editorThemeName = userPreferences.getEditorTheme();
        if (!AceEditorTheme.isValidThemeName(editorThemeName)) {
            final String defaultTheme = UserPreferences.getDefaultEditorTheme(stroomThemeName);
            LOGGER.warn("User preferences for user '{}' contains invalid editor theme name '{}', "
                        + "changing it to default theme '{}'",
                    ownerId, editorThemeName, defaultTheme);
            editorThemeName = defaultTheme;
            hasChanged = true;
        }
        if (hasChanged) {
            return userPreferences.copy()
                    .theme(stroomThemeName)
                    .editorTheme(editorThemeName)
                    .build();
        }
        return userPreferences;
    }

    /// @param json    A stored record.
    /// @param ownerId Whose it is, to log a record that can't be read.
    /// @return The record, or null if it can't be read.
    public static ObjectNode parseOrNull(final String json, final String ownerId) {
        try {
            return parse(json);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Error de-serialising user preferences for '{}': {}. JSON:\n{}",
                    ownerId, LogUtil.exceptionMessage(e), json), e);
            return null;
        }
    }

    // The built-in preferences. Hiding conditional styles is off unless set, and is given as such, so that the
    // dialog's tick box, which always gives a value, isn't taken as a change of the user's own.
    private static ObjectNode builtIn() {
        return toNode(UserPreferences.builder()
                .hideConditionalStyles(false)
                .build());
    }

    private static boolean isOwnOnly(final String propertyName) {
        for (final UserPreferencesSection section : UserPreferencesSection.values()) {
            if (!section.hasDefaultsInPreferences() && section.getPropertyNames().contains(propertyName)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> propertyNames(final ObjectNode node) {
        final List<String> names = new ArrayList<>();
        for (final Entry<String, JsonNode> entry : node.properties()) {
            names.add(entry.getKey());
        }
        return names;
    }
}
