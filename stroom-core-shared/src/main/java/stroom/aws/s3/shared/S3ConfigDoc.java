/*
 * Copyright 2017 Crown Copyright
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

package stroom.aws.s3.shared;

import stroom.aws.common.shared.AwsIdentity;
import stroom.docref.DocRef;
import stroom.docs.shared.Description;
import stroom.docstore.shared.AbstractDoc;
import stroom.docstore.shared.DocumentType;
import stroom.docstore.shared.DocumentTypeRegistry;
import stroom.util.shared.HasData;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;


@Description(
        "Defines the config for S3")
@JsonPropertyOrder({
        "type",
        "uuid",
        "name",
        "version",
        "createTimeMs",
        "updateTimeMs",
        "createUser",
        "updateUser",
        "description",
        "identity",
        "data"})
@JsonInclude(Include.NON_EMPTY)
public class S3ConfigDoc extends AbstractDoc implements HasData {

    public static final String TYPE = "S3Config";
    public static final DocumentType DOCUMENT_TYPE = DocumentTypeRegistry.S3_CONFIG_DOCUMENT_TYPE;

    @JsonProperty
    private final String description;
    @JsonProperty
    private final AwsIdentity identity;
    @JsonProperty
    private final String data;

    @JsonCreator
    public S3ConfigDoc(@JsonProperty("uuid") final String uuid,
                       @JsonProperty("name") final String name,
                       @JsonProperty("version") final String version,
                       @JsonProperty("createTimeMs") final Long createTimeMs,
                       @JsonProperty("updateTimeMs") final Long updateTimeMs,
                       @JsonProperty("createUser") final String createUser,
                       @JsonProperty("updateUser") final String updateUser,
                       @JsonProperty("description") final String description,
                       @JsonProperty("identity") final AwsIdentity identity,
                       @JsonProperty("data") final String data) {
        super(TYPE, uuid, name, version, createTimeMs, updateTimeMs, createUser, updateUser);
        this.description = description;
        this.identity = identity;
        this.data = data;
    }

    /**
     * @return A new {@link DocRef} for this document's type with the supplied uuid.
     */
    public static DocRef getDocRef(final String uuid) {
        return DocRef.builder(TYPE)
                .uuid(uuid)
                .build();
    }

    /**
     * @return A new builder for creating a {@link DocRef} for this document's type.
     */
    public static DocRef.TypedBuilder buildDocRef() {
        return DocRef.builder(TYPE);
    }

    public String getDescription() {
        return description;
    }

    /// @return The AWS identity the S3 client uses, or `null` if the older `credentials` and
    ///         `assumeRole` settings in [#getData] are used instead.
    public AwsIdentity getIdentity() {
        return identity;
    }

    @Override
    public String getData() {
        return data;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        if (!super.equals(o)) {
            return false;
        }
        final S3ConfigDoc other = (S3ConfigDoc) o;
        return Objects.equals(description, other.description) &&
               Objects.equals(identity, other.identity) &&
               Objects.equals(data, other.data);
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), description, identity, data);
    }

    public Builder copy() {
        return new Builder(this);
    }

    @Override
    public HasData copyWithData(final String data) {
        return copy().data(data).build();
    }

    public static Builder builder() {
        return new Builder();
    }


    // --------------------------------------------------------------------------------


    public static final class Builder extends AbstractBuilder<S3ConfigDoc, Builder> {

        private String description = "";
        private AwsIdentity identity;
        private String data = "";

        private Builder() {
        }

        private Builder(final S3ConfigDoc s3ConfigDoc) {
            super(s3ConfigDoc);
            this.description = s3ConfigDoc.description;
            this.identity = s3ConfigDoc.identity;
            this.data = s3ConfigDoc.data;
        }

        public Builder description(final String description) {
            this.description = description;
            return self();
        }

        /// @param identity The AWS identity the S3 client uses, or `null` to use the older settings
        ///                 in the data.
        /// @return This builder.
        public Builder identity(final AwsIdentity identity) {
            this.identity = identity;
            return self();
        }

        public Builder data(final String data) {
            this.data = data;
            return self();
        }

        @Override
        protected Builder self() {
            return this;
        }

        public S3ConfigDoc build() {
            return new S3ConfigDoc(
                    uuid,
                    name,
                    version,
                    createTimeMs,
                    updateTimeMs,
                    createUser,
                    updateUser,
                    description,
                    identity,
                    data);
        }
    }
}
