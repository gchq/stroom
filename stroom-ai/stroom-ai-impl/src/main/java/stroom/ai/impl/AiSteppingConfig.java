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

import stroom.util.shared.AbstractConfig;
import stroom.util.shared.IsStroomConfig;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.util.Objects;

/// How many of Stroom's stepping sessions the agent's tools keep on a node between calls, so a call made again
/// carries on in Stroom's capture of a stream rather than capturing it again: by default as many as the stepping
/// store's temp volume has room for (each may grow to Stroom's `maxBytesPerStream`), less a share of the volume
/// kept in reserve.
@JsonPropertyOrder(alphabetic = true)
public class AiSteppingConfig extends AbstractConfig implements IsStroomConfig {

    /// The share of the stepping store's temp volume, in percent, kept free of kept sessions unless configured.
    public static final int DEFAULT_TEMP_RESERVE_PERCENT = 20;

    private final int maxKeptSessionsOnNode;
    private final int tempReservePercent;

    public AiSteppingConfig() {
        maxKeptSessionsOnNode = 0;
        tempReservePercent = DEFAULT_TEMP_RESERVE_PERCENT;
    }

    /// @param maxKeptSessionsOnNode The most sessions kept on the node; 0 or null to size it from free temp space.
    /// @param tempReservePercent    The share of the temp volume kept in reserve, in percent, or null for the
    ///                              default.
    @JsonCreator
    public AiSteppingConfig(@JsonProperty("maxKeptSessionsOnNode") final Integer maxKeptSessionsOnNode,
                            @JsonProperty("tempReservePercent") final Integer tempReservePercent) {
        this.maxKeptSessionsOnNode = Math.max(0, Objects.requireNonNullElse(maxKeptSessionsOnNode, 0));
        this.tempReservePercent = Math.clamp(Objects.requireNonNullElse(tempReservePercent,
                DEFAULT_TEMP_RESERVE_PERCENT), 0, 100);
    }

    /// @return The most stepping sessions kept on the node between calls, or 0 to size it from free temp space.
    @Min(0)
    @JsonPropertyDescription("The most of Stroom's stepping sessions the agent's tools keep on this node between "
                             + "calls (so a call made again carries on in Stroom's capture of a stream rather than "
                             + "capturing it again). 0 sizes it from the stepping store's temp volume: its free "
                             + "space, less tempReservePercent of the volume, divided by "
                             + "stroom.pipeline.stepping.maxBytesPerStream; none are kept when that is less than "
                             + "one. A chat or MCP session keeps at most 2 whatever this is.")
    @JsonProperty("maxKeptSessionsOnNode")
    public int getMaxKeptSessionsOnNode() {
        return maxKeptSessionsOnNode;
    }

    /// @return The share of the stepping store's temp volume, in percent, kept free of kept stepping sessions.
    @Min(0)
    @Max(100)
    @JsonPropertyDescription("The share of the stepping store's temp volume, in percent of its total size, that "
                             + "sessions kept between calls are not to use, when maxKeptSessionsOnNode is 0.")
    @JsonProperty("tempReservePercent")
    public int getTempReservePercent() {
        return tempReservePercent;
    }

    @Override
    public String toString() {
        return "AiSteppingConfig{" +
               "maxKeptSessionsOnNode=" + maxKeptSessionsOnNode +
               ", tempReservePercent=" + tempReservePercent +
               '}';
    }
}
