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

/// Marks a test class or test method as an eval run that takes minutes rather than seconds, e.g. a walk of the
/// evaluation cases end to end through their reference solutions, or a replay of recorded chats, with no real model.
///
/// Eval runs are excluded from the normal `test` task, so they do not slow down the build. Run them with the
/// `evalTest` task, which passes on the same `test*` system properties and environment as the `test` task, e.g.
///
/// ```
/// ./gradlew :stroom-app:evalTest
/// ./gradlew :stroom-app:evalTest --tests '*TestE2eEvalReference' -DtestEvalCases=12,35
/// ```
///
/// The quick, deterministic checks of the evaluation cases and their scoring are not marked, so they stay in the
/// `test` task. A run that calls a real model is marked [ModelEvalTest] instead.
///
/// This only tags the test, so a test method still needs `@Test` (or `@ParameterizedTest` etc.).
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Tag(EvalTest.TAG)
public @interface EvalTest {

    /// The JUnit tag used to include or exclude eval runs.
    String TAG = "eval";
}
