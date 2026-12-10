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

package stroom.config.global.impl.dao;

import stroom.ai.shared.AskStroomAiConfig;
import stroom.config.global.impl.db.GlobalConfigDbConnProvider;
import stroom.config.impl.db.jooq.tables.Preferences;
import stroom.docref.DocRef;
import stroom.test.common.util.db.DbTestUtil;
import stroom.ui.config.shared.UserPreferences;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import name.falgout.jeffrey.testing.junit.guice.GuiceExtension;
import name.falgout.jeffrey.testing.junit.guice.IncludeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(GuiceExtension.class)
@IncludeModule(GlobalConfigTestModule.class)
class TestUserPreferencesDaoImpl {

    private static final UserRef ADMIN = UserRef.builder().uuid("admin-uuid").subjectId("admin").build();
    private static final UserRef USER_A = UserRef.builder().uuid("a-uuid").subjectId("a").build();
    private static final UserRef USER_B = UserRef.builder().uuid("b-uuid").subjectId("b").build();
    private static final AskStroomAiConfig STALE_CONFIG = AskStroomAiConfig.builder()
            .modelRef(new DocRef("OpenAIModel", "old-model-uuid", "Old model"))
            .build();

    @Inject
    UserPreferencesDaoImpl userPreferencesDao;
    @Inject
    GlobalConfigDbConnProvider globalConfigDbConnProvider;

    @BeforeEach
    void setUp() throws SQLException {
        try (final Connection connection = globalConfigDbConnProvider.getConnection()) {
            DbTestUtil.clearTables(connection, List.of(Preferences.PREFERENCES.getName()));
        }
    }

    @Test
    void newPreferencesHaveNoAskStroomAiConfig() {
        // So that the configured defaults are used, rather than an empty config with no model.
        assertThat(UserPreferences.builder().build().getAskStroomAiConfig()).isNull();
    }

    @Test
    void jsonRecordsAreStoredAndReadAsGiven() {
        assertThat(userPreferencesDao.fetchJson(USER_A)).isEmpty();
        assertThat(userPreferencesDao.fetchDefaultJson()).isEmpty();

        userPreferencesDao.updateJson(USER_A, "{\"font\":\"Arial\"}");
        userPreferencesDao.updateDefaultJson(ADMIN, "{\"theme\":\"Dark\"}");
        userPreferencesDao.updateJson(USER_A, "{\"font\":\"Courier\"}");

        assertThat(userPreferencesDao.fetchJson(USER_A)).hasValue("{\"font\":\"Courier\"}");
        assertThat(userPreferencesDao.fetchDefaultJson()).hasValue("{\"theme\":\"Dark\"}");
        // A record holding only some properties reads with the rest unset or built in.
        assertThat(userPreferencesDao.fetch(USER_A).orElseThrow().getFont()).isEqualTo("Courier");
        assertThat(userPreferencesDao.fetch(USER_A).orElseThrow().getTheme())
                .isEqualTo(UserPreferences.DEFAULT_THEME_NAME);
    }

    @Test
    void updateAllUsersJsonChangesEveryUsersRecordButNotTheDefault() {
        userPreferencesDao.update(USER_A, UserPreferences.builder()
                .theme("Light")
                .askStroomAiConfig(STALE_CONFIG)
                .build());
        userPreferencesDao.updateJson(USER_B, "{\"font\":\"Arial\"}");
        userPreferencesDao.updateDefaultJson(ADMIN, "{\"theme\":\"Dark\"}");
        final List<String> seen = new ArrayList<>();

        final int changed = userPreferencesDao.updateAllUsersJson(ADMIN, json -> {
            seen.add(json);
            return json.contains("Arial")
                    ? "{\"font\":\"Courier\"}"
                    : json;
        });

        assertThat(changed).as("a record given back equal is left as it is").isEqualTo(1);
        assertThat(seen).hasSize(2);
        assertThat(userPreferencesDao.fetchJson(USER_B)).hasValue("{\"font\":\"Courier\"}");
        assertThat(userPreferencesDao.fetch(USER_A).orElseThrow().getAskStroomAiConfig().getModelRef())
                .isEqualTo(STALE_CONFIG.getModelRef());
        assertThat(userPreferencesDao.fetchDefaultJson()).hasValue("{\"theme\":\"Dark\"}");
    }
}
