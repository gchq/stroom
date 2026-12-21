/*
 * Copyright 2024 Crown Copyright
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

package stroom.index.shared;

import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.Field;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Objects;

@JsonInclude(Include.NON_NULL)
public class IndexFieldImpl implements IndexField {

    @JsonProperty
    private final String fldName;
    @JsonProperty
    private final FieldType fldType;
    @JsonProperty
    private final AnalyzerType analyzerType;
    @JsonProperty
    private final boolean indexed;
    @JsonProperty
    private final boolean stored;
    @JsonProperty
    private final boolean termPositions;
    @JsonProperty
    private final boolean caseSensitive;
    @JsonProperty
    private final DenseVectorFieldConfig denseVectorFieldConfig;
    // True if a document can have more than one value of the field, held only when true so that the JSON of a field
    // that can't is as it was.
    @JsonProperty
    private final Boolean manyValues;

    @JsonCreator
    public IndexFieldImpl(@JsonProperty("fldName") final String fldName,
                          @JsonProperty("fldType") final FieldType fldType,
                          @JsonProperty("analyzerType") final AnalyzerType analyzerType,
                          @JsonProperty("indexed") final Boolean indexed,
                          @JsonProperty("stored") final Boolean stored,
                          @JsonProperty("termPositions") final Boolean termPositions,
                          @JsonProperty("caseSensitive") final Boolean caseSensitive,
                          @JsonProperty("denseVectorFieldConfig") final DenseVectorFieldConfig denseVectorFieldConfig,
                          @JsonProperty("manyValues") final Boolean manyValues) {
        this.fldName = fldName;
        this.fldType = fldType;
        this.analyzerType = analyzerType;
        this.stored = Objects.requireNonNullElse(stored, false);
        this.indexed = Objects.requireNonNullElse(indexed, false);
        this.termPositions = Objects.requireNonNullElse(termPositions, false);
        this.caseSensitive = Objects.requireNonNullElse(caseSensitive, false);
        this.denseVectorFieldConfig = denseVectorFieldConfig;
        this.manyValues = Boolean.TRUE.equals(manyValues)
                ? Boolean.TRUE
                : null;
    }

    @Override
    public String getFldName() {
        return fldName;
    }

    @Override
    public FieldType getFldType() {
        return fldType;
    }

    @Override
    public AnalyzerType getAnalyzerType() {
        if (analyzerType == null) {
            return AnalyzerType.KEYWORD;
        }
        return analyzerType;
    }

    @Override
    public boolean isCaseSensitive() {
        return caseSensitive;
    }

    @Override
    public boolean isStored() {
        return stored;
    }

    @Override
    public boolean isIndexed() {
        return indexed;
    }

    @Override
    public boolean isTermPositions() {
        return termPositions;
    }

    public DenseVectorFieldConfig getDenseVectorFieldConfig() {
        return denseVectorFieldConfig;
    }

    @JsonIgnore
    @Override
    public String getDisplayValue() {
        return fldName;
    }

    @Override
    public boolean isManyValues() {
        return manyValues != null;
    }

    /// Gets whether a document can have more than one value of the field, as it is written in JSON.
    ///
    /// @return True if it can, or null if not.
    public Boolean getManyValues() {
        return manyValues;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final IndexFieldImpl that = (IndexFieldImpl) o;
        return indexed == that.indexed &&
               stored == that.stored &&
               termPositions == that.termPositions &&
               caseSensitive == that.caseSensitive &&
               Objects.equals(manyValues, that.manyValues) &&
               Objects.equals(fldName, that.fldName) &&
               fldType == that.fldType &&
               analyzerType == that.analyzerType &&
               Objects.equals(denseVectorFieldConfig, that.denseVectorFieldConfig);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                fldName,
                fldType,
                analyzerType,
                indexed, stored,
                termPositions,
                caseSensitive,
                denseVectorFieldConfig,
                manyValues);
    }

    @Override
    public String toString() {
        return fldName;
    }

    @Override
    public int compareTo(final Field o) {
        return fldName.compareToIgnoreCase(o.getFldName());
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder copy() {
        return new Builder(this);
    }


    // --------------------------------------------------------------------------------


    public static final class Builder {

        private String fldName;
        private FieldType fldType = FieldType.TEXT;
        private AnalyzerType analyzerType = AnalyzerType.KEYWORD;
        private boolean indexed = true;
        private boolean stored;
        private boolean termPositions;
        private boolean caseSensitive;
        private DenseVectorFieldConfig denseVectorFieldConfig;
        private boolean manyValues;

        private Builder() {
        }

        public Builder(final IndexField indexField) {
            this.fldName = indexField.getFldName();
            this.fldType = indexField.getFldType();
            this.analyzerType = indexField.getAnalyzerType();
            this.indexed = indexField.isIndexed();
            this.stored = indexField.isStored();
            this.termPositions = indexField.isTermPositions();
            this.caseSensitive = indexField.isCaseSensitive();
            this.denseVectorFieldConfig = indexField.getDenseVectorFieldConfig();
            this.manyValues = indexField.isManyValues();
        }

        public Builder fldName(final String fldName) {
            this.fldName = fldName;
            return this;
        }

        public Builder fldType(final FieldType fldType) {
            this.fldType = fldType;
            return this;
        }

        public Builder analyzerType(final AnalyzerType analyzerType) {
            this.analyzerType = analyzerType;
            return this;
        }

        public Builder indexed(final boolean indexed) {
            this.indexed = indexed;
            return this;
        }

        public Builder stored(final boolean stored) {
            this.stored = stored;
            return this;
        }

        public Builder termPositions(final boolean termPositions) {
            this.termPositions = termPositions;
            return this;
        }

        public Builder caseSensitive(final boolean caseSensitive) {
            this.caseSensitive = caseSensitive;
            return this;
        }

        public Builder denseVectorFieldConfig(final DenseVectorFieldConfig denseVectorFieldConfig) {
            this.denseVectorFieldConfig = denseVectorFieldConfig;
            return this;
        }

        /// Sets whether a document can have more than one value of the field, so that a search gives them all as a
        /// list.
        ///
        /// @param manyValues True if a document can have many values of the field.
        /// @return This builder.
        public Builder manyValues(final boolean manyValues) {
            this.manyValues = manyValues;
            return this;
        }

        public IndexFieldImpl build() {
            return new IndexFieldImpl(
                    fldName,
                    fldType,
                    analyzerType,
                    indexed,
                    stored,
                    termPositions,
                    caseSensitive,
                    denseVectorFieldConfig,
                    manyValues);
        }
    }
}
