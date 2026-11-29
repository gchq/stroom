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

package stroom.ai.impl.tools.time;

import stroom.ai.impl.AiDao;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestChatBrowserZones {

    private AiDao aiDao;
    private ChatBrowserZones zones;

    @BeforeEach
    void setUp() {
        aiDao = Mockito.mock(AiDao.class);
        Mockito.when(aiDao.getBrowserZone(Mockito.anyInt())).thenReturn(Optional.empty());
        zones = new ChatBrowserZones();
        zones.setAiDao(aiDao);
    }

    @Test
    void aRecordedZoneIsSavedWithTheChatAndHeldInMemory() {
        zones.record(1, " Australia/Sydney ");

        Mockito.verify(aiDao).setBrowserZone(1, "Australia/Sydney");
        assertThat(zones.get(1)).isEqualTo("Australia/Sydney");
        Mockito.verify(aiDao, Mockito.never()).getBrowserZone(1);
    }

    @Test
    void anUnchangedZoneIsNotSavedAgain() {
        zones.record(1, "Australia/Sydney");
        zones.record(1, "Australia/Sydney");

        Mockito.verify(aiDao, Mockito.times(1)).setBrowserZone(1, "Australia/Sydney");
    }

    @Test
    void aChangedZoneIsSaved() {
        zones.record(1, "Australia/Sydney");
        zones.record(1, "Europe/London");

        Mockito.verify(aiDao).setBrowserZone(1, "Europe/London");
        assertThat(zones.get(1)).isEqualTo("Europe/London");
    }

    @Test
    void noZoneSentKeepsTheLastOne() {
        zones.record(1, "Australia/Sydney");
        zones.record(1, null);
        zones.record(1, "  ");
        zones.record(null, "Europe/London");

        Mockito.verify(aiDao, Mockito.times(1)).setBrowserZone(Mockito.anyInt(), Mockito.anyString());
        assertThat(zones.get(1)).isEqualTo("Australia/Sydney");
    }

    @Test
    void anInvalidZoneIsIgnored() {
        zones.record(1, "Australia/Sydney");
        zones.record(1, "Not/A_Zone");
        zones.record(1, "Europe/" + "x".repeat(ChatBrowserZones.MAX_LENGTH));

        Mockito.verify(aiDao, Mockito.times(1)).setBrowserZone(Mockito.anyInt(), Mockito.anyString());
        assertThat(zones.get(1)).isEqualTo("Australia/Sydney");
    }

    @Test
    void aZoneSavedBeforeARestartIsReadFromTheChatAndHeld() {
        Mockito.when(aiDao.getBrowserZone(1)).thenReturn(Optional.of("Australia/Sydney"));

        assertThat(zones.get(1)).isEqualTo("Australia/Sydney");
        assertThat(zones.get(1)).isEqualTo("Australia/Sydney");

        Mockito.verify(aiDao, Mockito.times(1)).getBrowserZone(1);
    }

    @Test
    void aZoneForgottenFromMemoryIsReadFromTheChat() {
        zones.record(1, "Australia/Sydney");
        Mockito.when(aiDao.getBrowserZone(1)).thenReturn(Optional.of("Australia/Sydney"));

        zones.clearCache();

        assertThat(zones.get(1)).isEqualTo("Australia/Sydney");
    }

    @Test
    void anInvalidSavedZoneIsNotUsed() {
        Mockito.when(aiDao.getBrowserZone(1)).thenReturn(Optional.of("Not/A_Zone"));

        assertThat(zones.get(1)).isNull();
    }

    @Test
    void aChatWithNoZoneSavedHasNone() {
        assertThat(zones.get(1)).isNull();
    }

    @Test
    void withoutADatabaseZonesAreHeldInMemoryOnly() {
        final ChatBrowserZones inMemory = new ChatBrowserZones();

        inMemory.record(1, "Australia/Sydney");

        assertThat(inMemory.get(1)).isEqualTo("Australia/Sydney");
        assertThat(inMemory.get(2)).isNull();
    }
}
