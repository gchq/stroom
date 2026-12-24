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

package stroom.test.common;

import org.junit.jupiter.api.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/// Marks a test class or test method as an eval run that calls a real model, so it needs the model's settings,
/// costs tokens, and its results vary from run to run.
///
/// Real-model eval runs are excluded from the normal `test` task and from the `evalTest` task. Run them with the
/// `modelEvalTest` task, which passes on the same `test*` system properties and environment as the `test` task,
/// e.g.
///
/// ```
/// ./gradlew :stroom-app:modelEvalTest
/// ```
///
/// An eval run with no real model that takes minutes is marked [EvalTest] instead.
///
/// This only tags the test, so a test method still needs `@Test` (or `@ParameterizedTest` etc.).
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Tag(ModelEvalTest.TAG)
public @interface ModelEvalTest {

    /// The JUnit tag used to include or exclude real-model eval runs.
    String TAG = "eval-model";
}
