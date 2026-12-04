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

import stroom.ai.shared.AskStroomAiConfig;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
import stroom.util.shared.PermissionException;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.node.ObjectNode;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Each section operation of the user preferences changes only that section's values, and the ones for
/// everyone need the Manage Properties permission.
class TestUserPreferencesServiceImpl {

    private static final UserRef ADMIN = UserRef.builder().uuid("admin-uuid").subjectId("admin").build();
    private static final UserRef USER_A = UserRef.builder().uuid("a-uuid").subjectId("a").build();
    private static final UserRef USER_B = UserRef.builder().uuid("b-uuid").subjectId("b").build();
    private static final AskStroomAiConfig OWN_AI = AskStroomAiConfig.builder().chatSystemPrompt("Mine").build();

    private InMemoryUserPreferencesDao dao;
    private UserRef currentUser;
    private boolean currentUserIsAdmin;
    private UserPreferencesServiceImpl service;

    @BeforeEach
    void setUp() {
        dao = new InMemoryUserPreferencesDao();
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.getUserRef()).thenAnswer(invocation -> currentUser);
        Mockito.when(securityContext.secureResult(Mockito.<Supplier<Object>>any()))
                .thenAnswer(invocation -> invocation.<Supplier<Object>>getArgument(0).get());
        Mockito.when(securityContext.secureResult(Mockito.any(AppPermission.class), Mockito.<Supplier<Object>>any()))
                .thenAnswer(invocation -> {
                    if (!currentUserIsAdmin) {
                        throw new PermissionException(currentUser, "Not allowed");
                    }
                    return invocation.<Supplier<Object>>getArgument(1).get();
                });
        service = new UserPreferencesServiceImpl(dao, securityContext);
    }

    @Test
    void aSaveKeepsOnlyTheValuesTheUserChanged() {
        as(USER_A, false);
        dao.updateDefaultJson(ADMIN, "{\"theme\":\"Light\",\"font\":\"Arial\"}");

        service.update(service.fetch().copy().fontSize("Large").build());

        assertThat(UserPreferencesJson.parse(dao.records.get(USER_A.getUuid())))
                .isEqualTo(UserPreferencesJson.parse("{\"fontSize\":\"Large\"}"));
        assertThat(service.fetch().getTheme()).isEqualTo("Light");
    }

    @Test
    void revertToDefaultClearsOnlyThatSectionOfTheUsersOwn() {
        as(USER_A, false);
        dao.updateDefaultJson(ADMIN, "{\"theme\":\"Light\",\"dateTimePattern\":\"yyyy\"}");
        service.update(service.fetch().copy()
                .theme("Dark")
                .font("Courier")
                .dateTimePattern("MM")
                .askStroomAiConfig(OWN_AI)
                .build());

        final UserPreferences result = service.resetSectionToDefault(UserPreferencesSection.THEME);

        assertThat(result.getTheme()).isEqualTo("Light");
        assertThat(result.getFont()).isEqualTo(UserPreferences.builder().build().getFont());
        assertThat(result.getDateTimePattern()).as("another tab").isEqualTo("MM");
        assertThat(result.getAskStroomAiConfig().getChatSystemPrompt()).as("the Stroom AI tab").isEqualTo("Mine");
        assertThat(service.fetch().getTheme()).as("as saved").isEqualTo("Light");
    }

    @Test
    void revertToDefaultOfTheStroomAiSectionClearsOnlyTheUsersAiSettings() {
        as(USER_A, false);
        service.update(service.fetch().copy().theme("Light").askStroomAiConfig(OWN_AI).build());

        final UserPreferences result = service.resetSectionToDefault(UserPreferencesSection.STROOM_AI);

        assertThat(result.getAskStroomAiConfig()).isNull();
        assertThat(result.getTheme()).isEqualTo("Light");
    }

    @Test
    void revertToDefaultWithNothingOfTheUsersOwnWritesNothing() {
        as(USER_A, false);

        service.resetSectionToDefault(UserPreferencesSection.EDITOR);

        assertThat(dao.records).isEmpty();
    }

    @Test
    void setAsDefaultSetsOnlyThatSectionOfTheDefault() {
        as(ADMIN, true);
        dao.updateDefaultJson(ADMIN, "{\"dateTimePattern\":\"yyyy\",\"font\":\"Arial\"}");
        final UserPreferences shown = service.fetch().copy()
                .editorTheme("chaos")
                .dateTimePattern("MM")
                .askStroomAiConfig(OWN_AI)
                .build();

        service.setSectionAsDefault(UserPreferencesSection.EDITOR, shown);

        final UserPreferences defaults = service.fetchDefault();
        assertThat(defaults.getEditorTheme()).isEqualTo("chaos");
        assertThat(defaults.getDateTimePattern()).as("another tab's default").isEqualTo("yyyy");
        assertThat(defaults.getFont()).as("another tab's default").isEqualTo("Arial");
        assertThat(UserPreferencesJson.parse(dao.defaultRecord).has("askStroomAiConfig"))
                .as("the admin's own AI settings never reach the default").isFalse();
    }

    @Test
    void setAsDefaultReachesUsersWithNoValuesOfTheirOwnInThatSection() {
        as(USER_A, false);
        service.update(service.fetch().copy().dateTimePattern("MM").build());
        as(USER_B, false);
        service.update(service.fetch().copy().editorTheme("ambiance").build());

        as(ADMIN, true);
        service.setSectionAsDefault(UserPreferencesSection.EDITOR,
                service.fetch().copy().editorTheme("chaos").build());

        as(USER_A, false);
        assertThat(service.fetch().getEditorTheme()).as("follows the default").isEqualTo("chaos");
        assertThat(service.fetch().getDateTimePattern()).isEqualTo("MM");
        as(USER_B, false);
        assertThat(service.fetch().getEditorTheme()).as("chose their own").isEqualTo("ambiance");
    }

    @Test
    void setAsDefaultClearsTheAdminsOwnValuesOfThatSectionOnly() {
        as(ADMIN, true);
        service.update(service.fetch().copy().theme("Light").dateTimePattern("MM").askStroomAiConfig(OWN_AI).build());

        service.setSectionAsDefault(UserPreferencesSection.THEME, service.fetch());

        final ObjectNode own = UserPreferencesJson.parse(dao.records.get(ADMIN.getUuid()));
        assertThat(own.has("theme")).isFalse();
        assertThat(own.has("dateTimePattern")).isTrue();
        assertThat(own.has("askStroomAiConfig")).isTrue();
        assertThat(service.fetch().getTheme()).as("now the default").isEqualTo("Light");
        assertThat(service.fetchDefault().getTheme()).isEqualTo("Light");
    }

    @Test
    void setAsDefaultIsRefusedForTheStroomAiSection() {
        as(ADMIN, true);

        assertThatThrownBy(() -> service.setSectionAsDefault(UserPreferencesSection.STROOM_AI, service.fetch()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(dao.defaultRecord).isNull();
    }

    @Test
    void setAsDefaultIsRefusedForANonAdmin() {
        as(USER_A, false);

        assertThatThrownBy(() -> service.setSectionAsDefault(UserPreferencesSection.THEME,
                service.fetch().copy().theme("Dark").build()))
                .isInstanceOf(PermissionException.class);
        assertThat(dao.defaultRecord).isNull();
    }

    @Test
    void applyToAllUsersClearsOnlyThatSectionForEveryone() {
        as(USER_A, false);
        service.update(service.fetch().copy().theme("Light").dateTimePattern("MM").askStroomAiConfig(OWN_AI).build());
        as(USER_B, false);
        service.update(service.fetch().copy().dateTimePattern("yy").build());
        as(ADMIN, true);
        dao.updateDefaultJson(ADMIN, "{\"dateTimePattern\":\"dd\",\"theme\":\"Dark\"}");

        final int changed = service.resetSectionForAllUsers(UserPreferencesSection.DATE_AND_TIME);

        assertThat(changed).isEqualTo(2);
        as(USER_A, false);
        assertThat(service.fetch().getDateTimePattern()).isEqualTo("dd");
        assertThat(service.fetch().getTheme()).as("another tab").isEqualTo("Light");
        assertThat(service.fetch().getAskStroomAiConfig().getChatSystemPrompt()).as("the Stroom AI tab")
                .isEqualTo("Mine");
        as(USER_B, false);
        assertThat(service.fetch().getDateTimePattern()).isEqualTo("dd");
        assertThat(UserPreferencesJson.parse(dao.defaultRecord).get("dateTimePattern").asString())
                .as("the default is kept").isEqualTo("dd");
    }

    @Test
    void applyToAllUsersOfTheStroomAiSectionClearsEveryonesAiSettingsOnly() {
        as(USER_A, false);
        service.update(service.fetch().copy().theme("Light").askStroomAiConfig(OWN_AI).build());

        as(ADMIN, true);
        assertThat(service.resetSectionForAllUsers(UserPreferencesSection.STROOM_AI)).isEqualTo(1);

        as(USER_A, false);
        assertThat(service.fetch().getAskStroomAiConfig()).isNull();
        assertThat(service.fetch().getTheme()).isEqualTo("Light");
    }

    @Test
    void applyToAllUsersLeavesARecordThatCantBeReadAsItIs() {
        dao.records.put(USER_A.getUuid(), "{not json");
        as(ADMIN, true);

        assertThat(service.resetSectionForAllUsers(UserPreferencesSection.THEME)).isZero();
        assertThat(dao.records.get(USER_A.getUuid())).isEqualTo("{not json");
    }

    @Test
    void applyToAllUsersIsRefusedForANonAdmin() {
        as(USER_B, false);
        service.update(service.fetch().copy().theme("Light").build());
        as(USER_A, false);

        assertThatThrownBy(() -> service.resetSectionForAllUsers(UserPreferencesSection.THEME))
                .isInstanceOf(PermissionException.class);
        as(USER_B, false);
        assertThat(service.fetch().getTheme()).isEqualTo("Light");
    }

    @Test
    void theDefaultRecordsStroomAiSettingsAreNotGivenToUsers() {
        // A default record written before the Stroom AI settings had defaults of their own.
        dao.updateDefaultJson(ADMIN, UserPreferencesJson.write(UserPreferencesJson.toNode(
                UserPreferences.builder().askStroomAiConfig(OWN_AI).build())));
        as(USER_A, false);

        assertThat(service.fetch().getAskStroomAiConfig()).isNull();
    }

    // --------------------------------------------------------------------------------

    private void as(final UserRef userRef, final boolean admin) {
        currentUser = userRef;
        currentUserIsAdmin = admin;
    }


    // --------------------------------------------------------------------------------


    // The preferences records, by user UUID, as the database would hold them.
    private static class InMemoryUserPreferencesDao implements UserPreferencesDao {

        private final Map<String, String> records = new HashMap<>();
        private String defaultRecord;

        @Override
        public Optional<UserPreferences> fetchDefault() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<UserPreferences> fetch(final UserRef userRef) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int update(final UserRef userRef, final UserPreferences userPreferences) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int updateDefault(final UserRef userRef, final UserPreferences userPreferences) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int delete(final UserRef userRef) {
            return records.remove(userRef.getUuid()) != null
                    ? 1
                    : 0;
        }

        @Override
        public Optional<String> fetchJson(final UserRef userRef) {
            return Optional.ofNullable(records.get(userRef.getUuid()));
        }

        @Override
        public Optional<String> fetchDefaultJson() {
            return Optional.ofNullable(defaultRecord);
        }

        @Override
        public int updateJson(final UserRef userRef, final String json) {
            records.put(userRef.getUuid(), json);
            return 1;
        }

        @Override
        public int updateDefaultJson(final UserRef userRef, final String json) {
            defaultRecord = json;
            return 1;
        }

        @Override
        public int updateAllUsersJson(final UserRef userRef, final UnaryOperator<String> change) {
            int changed = 0;
            for (final Map.Entry<String, String> entry : records.entrySet()) {
                final String json = change.apply(entry.getValue());
                if (json != null && !json.equals(entry.getValue())) {
                    entry.setValue(json);
                    changed++;
                }
            }
            return changed;
        }
    }
}
