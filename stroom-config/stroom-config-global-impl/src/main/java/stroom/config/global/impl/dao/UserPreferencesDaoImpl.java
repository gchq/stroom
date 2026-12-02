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

package stroom.config.global.impl.dao;

import stroom.config.global.impl.UserPreferencesDao;
import stroom.config.global.impl.UserPreferencesJson;
import stroom.config.global.impl.db.GlobalConfigDbConnProvider;
import stroom.db.util.JooqUtil;
import stroom.ui.config.shared.UserPreferences;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LogUtil;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

import static stroom.config.impl.db.jooq.tables.Preferences.PREFERENCES;

class UserPreferencesDaoImpl implements UserPreferencesDao {

    private static final Logger LOGGER = LoggerFactory.getLogger(UserPreferencesDaoImpl.class);

    private static final String DEFAULT_PREFERENCES = "__default__";
    private final GlobalConfigDbConnProvider connProvider;

    @Inject
    UserPreferencesDaoImpl(final GlobalConfigDbConnProvider connProvider) {
        this.connProvider = connProvider;
    }

    @Override
    public Optional<UserPreferences> fetchDefault() {
        return fetch(DEFAULT_PREFERENCES);
    }

    @Override
    public Optional<UserPreferences> fetch(final UserRef userRef) {
        return fetch(userRef.getUuid());
    }

    private Optional<UserPreferences> fetch(final String userUuid) {
        return fetchJson(userUuid).map(dataJson -> {
            try {
                return UserPreferencesJson.withValidThemes(
                        JsonUtil.readValue(dataJson, UserPreferences.class), userUuid);
            } catch (final RuntimeException e) {
                LOGGER.error("Error de-serialising user preferences for userUuid '{}': {}. JSON:\n{}",
                        userUuid, LogUtil.exceptionMessage(e), dataJson, e);
            }
            return null;
        });
    }

    private Optional<String> fetchJson(final String userUuid) {
        return JooqUtil.contextResult(connProvider, context ->
                context
                        .select(PREFERENCES.DAT)
                        .from(PREFERENCES)
                        .where(PREFERENCES.USER_UUID.eq(userUuid))
                        .fetchOptional()
                        .map(r -> r.get(PREFERENCES.DAT)));
    }

    @Override
    public Optional<String> fetchJson(final UserRef userRef) {
        return fetchJson(userRef.getUuid());
    }

    @Override
    public Optional<String> fetchDefaultJson() {
        return fetchJson(DEFAULT_PREFERENCES);
    }

    @Override
    public int updateJson(final UserRef userRef, final String json) {
        return updateJson(userRef, userRef.getUuid(), json);
    }

    @Override
    public int updateDefaultJson(final UserRef userRef, final String json) {
        return updateJson(userRef, DEFAULT_PREFERENCES, json);
    }

    @Override
    public int updateAllUsersJson(final UserRef userRef, final UnaryOperator<String> change) {
        final List<String> userUuids = JooqUtil.contextResult(connProvider, context ->
                context
                        .select(PREFERENCES.USER_UUID)
                        .from(PREFERENCES)
                        .where(PREFERENCES.USER_UUID.ne(DEFAULT_PREFERENCES))
                        .fetch(PREFERENCES.USER_UUID));
        int changed = 0;
        for (final String userUuid : userUuids) {
            final String json = fetchJson(userUuid).orElse(null);
            if (json != null) {
                final String changedJson = change.apply(json);
                if (changedJson != null && !changedJson.equals(json)) {
                    changed += updateJson(userRef, userUuid, changedJson);
                }
            }
        }
        LOGGER.info("Changed {} user preference record(s)", changed);
        return changed;
    }

    @Override
    public int update(final UserRef userRef,
                      final UserPreferences userPreferences) {
        return update(userRef, userRef.getUuid(), userPreferences);
    }

    @Override
    public int updateDefault(final UserRef userRef, final UserPreferences userPreferences) {
        return update(userRef, DEFAULT_PREFERENCES, userPreferences);
    }

    private int update(final UserRef userRef,
                       final String userUuid,
                       final UserPreferences userPreferences) {
        return updateJson(userRef, userUuid, JsonUtil.writeValueAsString(userPreferences, true));
    }

    private int updateJson(final UserRef userRef,
                           final String userUuid,
                           final String dat) {
        try {
            final long now = System.currentTimeMillis();

            return JooqUtil.contextResult(connProvider, context -> {
                final Optional<Integer> optionalId = context
                        .select(PREFERENCES.ID)
                        .from(PREFERENCES)
                        .where(PREFERENCES.USER_UUID.eq(userUuid))
                        .fetchOptional()
                        .map(r -> r.get(PREFERENCES.ID));

                return optionalId.map(integer -> context
                                .update(PREFERENCES)
                                .set(PREFERENCES.VERSION, PREFERENCES.VERSION.plus(1))
                                .set(PREFERENCES.UPDATE_TIME_MS, now)
                                .set(PREFERENCES.UPDATE_USER, userRef.toDisplayString())
                                .set(PREFERENCES.DAT, dat)
                                .where(PREFERENCES.ID.eq(optionalId.get()))
                                .execute())
                        .orElseGet(() -> context
                                .insertInto(PREFERENCES,
                                        PREFERENCES.VERSION,
                                        PREFERENCES.CREATE_TIME_MS,
                                        PREFERENCES.CREATE_USER,
                                        PREFERENCES.UPDATE_TIME_MS,
                                        PREFERENCES.UPDATE_USER,
                                        PREFERENCES.USER_UUID,
                                        PREFERENCES.DAT)
                                .values(1,
                                        now,
                                        userRef.toDisplayString(),
                                        now,
                                        userRef.toDisplayString(),
                                        userUuid,
                                        dat)
                                .execute());
            });
        } catch (final RuntimeException e) {
            LOGGER.error(e.getMessage(), e);
            throw e;
        }
    }

    @Override
    public int delete(final UserRef userRef) {
        return JooqUtil.contextResult(connProvider, context ->
                context
                        .deleteFrom(PREFERENCES)
                        .where(PREFERENCES.USER_UUID.eq(userRef.getUuid()))
                        .execute());
    }
}
