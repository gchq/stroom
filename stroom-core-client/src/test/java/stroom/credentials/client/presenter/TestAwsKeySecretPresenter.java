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

package stroom.credentials.client.presenter;

import stroom.credentials.client.presenter.AwsKeySecretPresenter.AwsKeySecretView;
import stroom.credentials.shared.AwsKeySecret;

import com.google.web.bindery.event.shared.EventBus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class TestAwsKeySecretPresenter {

    private AwsKeySecretView view;
    private AwsKeySecretPresenter presenter;

    @BeforeEach
    void setUp() {
        view = Mockito.mock(AwsKeySecretView.class);
        presenter = new AwsKeySecretPresenter(Mockito.mock(EventBus.class), view);
        Mockito.when(view.getAccessKeyId()).thenReturn(" AKIAEXAMPLE ");
        Mockito.when(view.getSecretAccessKey()).thenReturn(" s3cret ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blankSessionTokenIsLeftOut(final String sessionToken) {
        Mockito.when(view.getSessionToken()).thenReturn(sessionToken);

        assertThat(presenter.getSecret())
                .isEqualTo(new AwsKeySecret("AKIAEXAMPLE", "s3cret", null));
    }

    @Test
    void sessionTokenIsTrimmedAndKept() {
        Mockito.when(view.getSessionToken()).thenReturn(" session-token ");

        assertThat(presenter.getSecret())
                .isEqualTo(new AwsKeySecret("AKIAEXAMPLE", "s3cret", "session-token"));
    }
}
