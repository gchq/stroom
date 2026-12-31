/*
 * Copyright 2018 Crown Copyright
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

package stroom.lifecycle.impl;

import stroom.util.config.annotations.RequiresRestart;
import stroom.util.shared.AbstractConfig;
import stroom.util.shared.IsStroomConfig;
import stroom.util.time.StroomDuration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import jakarta.validation.constraints.NotNull;

import java.util.Objects;


@JsonPropertyOrder(alphabetic = true)
public class LifecycleConfig extends AbstractConfig implements IsStroomConfig {

    private static final boolean DEFAULT_ENABLED = true;
    private static final StroomDuration DEFAULT_TASK_SHUTDOWN_WAIT = StroomDuration.ofMinutes(1);

    private final boolean enabled;
    private final StroomDuration taskShutdownWait;

    public LifecycleConfig() {
        enabled = DEFAULT_ENABLED;
        taskShutdownWait = DEFAULT_TASK_SHUTDOWN_WAIT;
    }

    @JsonCreator
    public LifecycleConfig(@JsonProperty("enabled") final Boolean enabled,
                           @JsonProperty("taskShutdownWait") final StroomDuration taskShutdownWait) {
        this.enabled = Objects.requireNonNullElse(enabled, DEFAULT_ENABLED);
        this.taskShutdownWait = Objects.requireNonNullElse(taskShutdownWait, DEFAULT_TASK_SHUTDOWN_WAIT);
    }

    @RequiresRestart(RequiresRestart.RestartScope.SYSTEM)
    @JsonPropertyDescription("Set this to false for development and testing purposes otherwise the Stroom will " +
            "try and process files automatically outside of test cases.")
    public boolean isEnabled() {
        return enabled;
    }

    /// @return How long shutdown waits for running tasks to stop once they have been told to. Zero or negative
    /// means without limit.
    @NotNull
    @JsonPropertyDescription("How long shutdown waits for running tasks to stop once they have been told to. " +
            "Tasks still running after this are logged and left, so that the rest of shutdown, e.g. closing " +
            "index shard writers, can go on within its own time limits. Zero or negative waits without limit.")
    public StroomDuration getTaskShutdownWait() {
        return taskShutdownWait;
    }

    @Override
    public String toString() {
        return "LifecycleConfig{" +
                "enabled=" + enabled +
                ", taskShutdownWait=" + taskShutdownWait +
                '}';
    }
}
