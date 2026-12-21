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

import stroom.docref.DocRef;
import stroom.docref.HasDisplayValue;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// A part of something saved that the check of StroomQL finds a problem in: one that can be fixed, one that doesn't
/// read, or one that reads but may mean something other than what its author meant.
@JsonPropertyOrder(alphabetic = true)
@JsonInclude(Include.NON_NULL)
public class SavedQueryProblem {

    @JsonProperty
    private final Kind kind;
    @JsonProperty
    private final DocRef docRef;
    @JsonProperty
    private final String part;
    @JsonProperty
    private final String message;

    /// @param kind    What kind of problem it is.
    /// @param docRef  The document it is saved in, or null for a problem with a whole kind of document.
    /// @param part    Where it is in the document, or null if it is the whole document.
    /// @param message What the problem is, or for one that can be fixed, what the fix is.
    @JsonCreator
    public SavedQueryProblem(@JsonProperty("kind") final Kind kind,
                             @JsonProperty("docRef") final DocRef docRef,
                             @JsonProperty("part") final String part,
                             @JsonProperty("message") final String message) {
        this.kind = kind;
        this.docRef = docRef;
        this.part = part;
        this.message = message;
    }

    /// @return What kind of problem it is.
    public Kind getKind() {
        return kind;
    }

    /// @return The document it is saved in, or null for a problem with a whole kind of document.
    public DocRef getDocRef() {
        return docRef;
    }

    /// @return Where it is in the document, or null if it is the whole document.
    public String getPart() {
        return part;
    }

    /// @return What the problem is, or for one that can be fixed, what the fix is.
    public String getMessage() {
        return message;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final SavedQueryProblem that = (SavedQueryProblem) o;
        return kind == that.kind
               && Objects.equals(docRef, that.docRef)
               && Objects.equals(part, that.part)
               && Objects.equals(message, that.message);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, docRef, part, message);
    }

    @Override
    public String toString() {
        return "SavedQueryProblem{kind=" + kind + ", docRef=" + docRef + ", part='" + part + "', message='"
               + message + "'}";
    }

    /// The kinds of problem, in the order they are listed.
    public enum Kind implements HasDisplayValue {
        /// A fix that the upgrade would make, as the part is still in its old form.
        FIX("Can be fixed"),
        /// A part that doesn't read under the rules of this version, so fails when it is used.
        ERROR("Error"),
        /// A part that reads, but may mean something other than what its author meant.
        WARNING("Warning");

        private final String displayValue;

        Kind(final String displayValue) {
            this.displayValue = displayValue;
        }

        @Override
        public String getDisplayValue() {
            return displayValue;
        }
    }
}
