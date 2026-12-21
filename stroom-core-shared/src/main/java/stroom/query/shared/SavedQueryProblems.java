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

package stroom.query.shared;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;
import java.util.Objects;

/// What the last check of everything saved for StroomQL found, and the check or fix that is running, if one is.
@JsonPropertyOrder(alphabetic = true)
@JsonInclude(Include.NON_NULL)
public class SavedQueryProblems {

    @JsonProperty
    private final List<SavedQueryProblem> problems;
    @JsonProperty
    private final Long checkedTimeMs;
    @JsonProperty
    private final String checkedBy;
    @JsonProperty
    private final Long durationMs;
    @JsonProperty
    private final Boolean complete;
    @JsonProperty
    private final String error;
    @JsonProperty
    private final String runningBy;
    @JsonProperty
    private final Long runningSinceMs;
    @JsonProperty
    private final String runningInfo;

    /// @param problems       What the last check found, or null if nothing has been checked.
    /// @param checkedTimeMs  When the last check ended, or null if nothing has been checked.
    /// @param checkedBy      Who started the last check, as shown.
    /// @param durationMs     How long the last check took.
    /// @param complete       Whether the last check read every part, so that nothing is missing from `problems`.
    /// @param error          Why the last check or fix failed, or null if it didn't.
    /// @param runningBy      Who started the check or fix that is running, or null if none is.
    /// @param runningSinceMs When the check or fix that is running started, or null if none is.
    /// @param runningInfo    What the check or fix that is running is doing, or null if none is.
    @JsonCreator
    public SavedQueryProblems(@JsonProperty("problems") final List<SavedQueryProblem> problems,
                              @JsonProperty("checkedTimeMs") final Long checkedTimeMs,
                              @JsonProperty("checkedBy") final String checkedBy,
                              @JsonProperty("durationMs") final Long durationMs,
                              @JsonProperty("complete") final Boolean complete,
                              @JsonProperty("error") final String error,
                              @JsonProperty("runningBy") final String runningBy,
                              @JsonProperty("runningSinceMs") final Long runningSinceMs,
                              @JsonProperty("runningInfo") final String runningInfo) {
        this.problems = problems;
        this.checkedTimeMs = checkedTimeMs;
        this.checkedBy = checkedBy;
        this.durationMs = durationMs;
        this.complete = complete;
        this.error = error;
        this.runningBy = runningBy;
        this.runningSinceMs = runningSinceMs;
        this.runningInfo = runningInfo;
    }

    /// @return Nothing checked and nothing running.
    public static SavedQueryProblems notChecked() {
        return new SavedQueryProblems(null, null, null, null, false, null, null, null, null);
    }

    /// @return What the last check found, or null if nothing has been checked.
    public List<SavedQueryProblem> getProblems() {
        return problems;
    }

    /// @return When the last check ended, or null if nothing has been checked.
    public Long getCheckedTimeMs() {
        return checkedTimeMs;
    }

    /// @return Who started the last check, as shown.
    public String getCheckedBy() {
        return checkedBy;
    }

    /// @return How long the last check took.
    public Long getDurationMs() {
        return durationMs;
    }

    /// @return Whether the last check read every part, so that nothing is missing from the problems.
    public boolean isComplete() {
        return Boolean.TRUE.equals(complete);
    }

    /// @return Why the last check or fix failed, or null if it didn't.
    public String getError() {
        return error;
    }

    /// @return Who started the check or fix that is running, or null if none is.
    public String getRunningBy() {
        return runningBy;
    }

    /// @return When the check or fix that is running started, or null if none is.
    public Long getRunningSinceMs() {
        return runningSinceMs;
    }

    /// @return What the check or fix that is running is doing, or null if none is.
    public String getRunningInfo() {
        return runningInfo;
    }

    /// @return Whether a check or fix is running.
    @JsonIgnore
    public boolean isRunning() {
        return runningSinceMs != null;
    }

    /// @param problems What is found now.
    /// @return This with other problems, and the rest as it is.
    public SavedQueryProblems withProblems(final List<SavedQueryProblem> problems) {
        return new SavedQueryProblems(problems, checkedTimeMs, checkedBy, durationMs, complete, error, runningBy,
                runningSinceMs, runningInfo);
    }

    /// @param error Why the last check or fix failed, or null if it didn't.
    /// @return This with another error, and the rest as it is.
    public SavedQueryProblems withError(final String error) {
        return new SavedQueryProblems(problems, checkedTimeMs, checkedBy, durationMs, complete, error, runningBy,
                runningSinceMs, runningInfo);
    }

    /// @param runningBy      Who started the check or fix that is running, or null if none is.
    /// @param runningSinceMs When it started, or null if none is.
    /// @param runningInfo    What it is doing, or null if none is.
    /// @return This with what is running, and the rest as it is.
    public SavedQueryProblems withRunning(final String runningBy,
                                          final Long runningSinceMs,
                                          final String runningInfo) {
        return new SavedQueryProblems(problems, checkedTimeMs, checkedBy, durationMs, complete, error, runningBy,
                runningSinceMs, runningInfo);
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final SavedQueryProblems that = (SavedQueryProblems) o;
        return Objects.equals(complete, that.complete)
               && Objects.equals(problems, that.problems)
               && Objects.equals(checkedTimeMs, that.checkedTimeMs)
               && Objects.equals(checkedBy, that.checkedBy)
               && Objects.equals(durationMs, that.durationMs)
               && Objects.equals(error, that.error)
               && Objects.equals(runningBy, that.runningBy)
               && Objects.equals(runningSinceMs, that.runningSinceMs)
               && Objects.equals(runningInfo, that.runningInfo);
    }

    @Override
    public int hashCode() {
        return Objects.hash(problems, checkedTimeMs, checkedBy, durationMs, complete, error, runningBy,
                runningSinceMs, runningInfo);
    }

    @Override
    public String toString() {
        return "SavedQueryProblems{problems=" + problems + ", checkedTimeMs=" + checkedTimeMs + ", checkedBy='"
               + checkedBy + "', durationMs=" + durationMs + ", complete=" + complete + ", error='" + error
               + "', runningBy='" + runningBy + "', runningSinceMs=" + runningSinceMs + ", runningInfo='"
               + runningInfo + "'}";
    }
}
