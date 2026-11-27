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

package stroom.ai.impl;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.mockito.Mockito;

/// Lets go of each test's mocks once it ends, for a test class whose mocks' answers reach large fixtures.
///
/// Mockito's inline mock maker keeps every mock in a map weakly keyed by the mock, but the value (the mock's
/// handler) holds its stubbed answers, and an answer that is a lambda of the test holds the test instance, which holds
/// the mock: the key is never weakly reachable, so the mock, the test instance and everything it holds (tens of
/// thousands of fixture events) stay on the heap until the test JVM ends. Over a module's whole suite in one fork
/// that filled the heap. Only for classes whose mocks are made per test (fields or `@BeforeEach`), never in
/// `@BeforeAll` or static fields, as every inline mock is cleared.
public class ReleaseInlineMocks implements AfterEachCallback {

    /// Clears the inline mocks after each test.
    ///
    /// @param context The test's context.
    @Override
    public void afterEach(final ExtensionContext context) {
        Mockito.framework().clearInlineMocks();
    }
}
