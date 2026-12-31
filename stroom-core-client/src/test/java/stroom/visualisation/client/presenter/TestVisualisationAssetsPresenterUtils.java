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

package stroom.visualisation.client.presenter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestVisualisationAssetsPresenterUtils {

    private static final String ILLEGAL_CHARACTERS = "/\\:";

    @ParameterizedTest
    @ValueSource(strings = {"index.html", ".gitkeep", "...", "a..b", "My file.txt"})
    void testGoodNames(final String name) {
        assertThat(VisualisationAssetsPresenterUtils.getNameErrorMessage(name, ILLEGAL_CHARACTERS)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {".", ".."})
    void testDotNames(final String name) {
        assertThat(VisualisationAssetsPresenterUtils.getNameErrorMessage(name, null))
                .isEqualTo("The name must not be '" + name + "'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "\\", ":"})
    void testIllegalCharacters(final String character) {
        assertThat(VisualisationAssetsPresenterUtils.getNameErrorMessage("a" + character + "b", ILLEGAL_CHARACTERS))
                .isEqualTo("The name must not contain the character '" + character + "'");
    }

    @Test
    void testNoIllegalCharacters() {
        assertThat(VisualisationAssetsPresenterUtils.getNameErrorMessage("a/b", null)).isNull();
    }
}
