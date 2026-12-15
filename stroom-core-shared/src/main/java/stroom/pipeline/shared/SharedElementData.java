/*
 * Copyright 2016 Crown Copyright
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

package stroom.pipeline.shared;

import stroom.util.shared.Indicators;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Objects;

@JsonInclude(Include.NON_NULL)
public class SharedElementData {

    @JsonProperty
    private final String input;
    @JsonProperty
    private final String output;
    @JsonProperty
    private final Indicators indicators;
    @JsonProperty
    private final boolean formatInput;
    @JsonProperty
    private final boolean formatOutput;
    // Whether the element actually produced output for the record. Captured explicitly rather than
    // inferred from the output string as an empty XML element (e.g. <Event/>) has a non-empty output
    // string but no real content, which the skip-to-empty-output filter needs to distinguish.
    @JsonProperty
    private final boolean hasOutput;
    // True when a running count observable in this element's output (an EventId) reflects only the records
    // the producing run processed rather than the whole stream - a record materialised on demand with no
    // counter state to restore. Exact wherever materialisation has been contiguous from the stream start.
    @JsonProperty
    private final boolean indicativeCounts;
    // False when the element's IO was never produced for the record, e.g. it was not materialised, as
    // opposed to the element having run and produced nothing. Absent from the JSON means produced, which is
    // all a response from before this flag could mean.
    @JsonProperty
    private final boolean produced;

    public SharedElementData(final String input,
                             final String output,
                             final Indicators indicators,
                             final boolean formatInput,
                             final boolean formatOutput,
                             final boolean hasOutput) {
        this(input, output, indicators, formatInput, formatOutput, hasOutput, false, true);
    }

    @JsonCreator
    public SharedElementData(@JsonProperty("input") final String input,
                             @JsonProperty("output") final String output,
                             @JsonProperty("indicators") final Indicators indicators,
                             @JsonProperty("formatInput") final Boolean formatInput,
                             @JsonProperty("formatOutput") final Boolean formatOutput,
                             @JsonProperty("hasOutput") final Boolean hasOutput,
                             @JsonProperty("indicativeCounts") final Boolean indicativeCounts,
                             @JsonProperty("produced") final Boolean produced) {
        this.input = input;
        this.output = output;
        this.indicators = indicators;
        this.formatInput = Objects.requireNonNullElse(formatInput, false);
        this.formatOutput = Objects.requireNonNullElse(formatOutput, false);
        this.hasOutput = Objects.requireNonNullElse(hasOutput, false);
        this.indicativeCounts = Objects.requireNonNullElse(indicativeCounts, false);
        this.produced = Objects.requireNonNullElse(produced, true);
    }

    /// The data for an element whose IO was never produced for the record, e.g. because it was not
    /// materialised, so the UI can say so rather than show it as an element that produced nothing.
    ///
    /// @param indicators Any indicators the element raised anyway, e.g. while the pipeline started up. May be
    ///                   null.
    /// @return Element data with no input or output, marked as not produced.
    public static SharedElementData notProduced(final Indicators indicators) {
        return new SharedElementData(null, null, indicators, false, false, false, false, false);
    }

    public String getInput() {
        return input;
    }

    public String getOutput() {
        return output;
    }

    public Indicators getIndicators() {
        return indicators;
    }

//    public Indicators getIndicators(final ErrorType... includedErrorTypes) {
//        return NullSafe.get(
//                indicators,
//                indicators2 -> indicators2.filter(includedErrorTypes));
//    }

    public boolean isFormatInput() {
        return formatInput;
    }

    public boolean isFormatOutput() {
        return formatOutput;
    }

    public boolean isIndicativeCounts() {
        return indicativeCounts;
    }

    public boolean isHasOutput() {
        return hasOutput;
    }

    /// Whether the element's IO was produced for the record. False means it was never produced, e.g. because
    /// it was not materialised, which is not the same as the element running and producing nothing.
    ///
    /// @return True if the element's IO was produced for the record.
    public boolean isProduced() {
        return produced;
    }

    @Override
    public String toString() {
        return "SharedElementData{" +
                "input='" + input + '\'' +
                ", output='" + output + '\'' +
                ", indicators=" + indicators +
                ", formatInput=" + formatInput +
                ", formatOutput=" + formatOutput +
                ", hasOutput=" + hasOutput +
                ", indicativeCounts=" + indicativeCounts +
                ", produced=" + produced +
                '}';
    }
}

