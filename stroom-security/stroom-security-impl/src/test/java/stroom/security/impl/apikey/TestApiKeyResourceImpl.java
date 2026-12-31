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

package stroom.security.impl.apikey;

import stroom.security.shared.HashedApiKey;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
class TestApiKeyResourceImpl {

    @Mock
    private ApiKeyService mockApiKeyService;

    @Test
    void update_matchingId() {
        final HashedApiKey apiKey = HashedApiKey.builder().id(1).build();
        Mockito.when(mockApiKeyService.update(1, apiKey))
                .thenReturn(apiKey);

        assertThat(createResource().update(1, apiKey))
                .isSameAs(apiKey);
    }

    @Test
    void update_differentId() {
        assertRejected(HashedApiKey.builder().id(2).build());
    }

    @Test
    void update_noId() {
        // The ID in the path is used
        final HashedApiKey apiKey = HashedApiKey.builder().build();
        Mockito.when(mockApiKeyService.update(1, apiKey))
                .thenReturn(apiKey);

        assertThat(createResource().update(1, apiKey))
                .isSameAs(apiKey);
    }

    @Test
    void update_noBody() {
        assertRejected(null);
    }

    private void assertRejected(final HashedApiKey apiKey) {
        assertThatThrownBy(() -> createResource().update(1, apiKey))
                .isInstanceOf(BadRequestException.class);
        Mockito.verifyNoInteractions(mockApiKeyService);
    }

    private ApiKeyResourceImpl createResource() {
        return new ApiKeyResourceImpl(() -> mockApiKeyService);
    }
}
