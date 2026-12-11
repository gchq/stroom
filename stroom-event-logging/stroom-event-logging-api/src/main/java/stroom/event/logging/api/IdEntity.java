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

package stroom.event.logging.api;


import stroom.docref.HasType;
import stroom.util.shared.HasId;

import java.util.Objects;

/// A simple class to hold an id and type, for use with event logging, e.g.
/// with [DocumentEventLog].
public class IdEntity implements HasId, HasType {

    private final long id;
    private final String type;

    /// Create an entity from a class type and id. The classes simple name is used as the type.
    public IdEntity(final long id, final Class<?> clazz) {
        this.id = id;
        this.type = Objects.requireNonNull(clazz).getSimpleName();
    }

    /// Create an entity from a type and id.
    public IdEntity(final long id, final String type) {
        this.id = id;
        this.type = Objects.requireNonNull(type);
    }

    @Override
    public long getId() {
        return id;
    }

    @Override
    public String getType() {
        return type;
    }

    @Override
    public String toString() {
        return "IdEntity{" +
               "id=" + id +
               ", type='" + type + '\'' +
               '}';
    }
}
