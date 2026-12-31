/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.client.model;

import stroom.query.api.datasource.QueryField;
import stroom.query.client.FieldInfoSelectionItem;
import stroom.widget.selection.client.AbstractSelectionListModel;
import stroom.widget.task.client.TaskMonitorFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public class SimpleFieldSelectionListModel
        extends AbstractSelectionListModel<QueryField, FieldInfoSelectionItem>
        implements FieldSelectionListModel {

    @Override
    public void findFieldByName(final String fieldName, final Consumer<QueryField> consumer) {
        if (fieldName != null) {
            items.stream()
                    .filter(fieldInfo -> fieldInfo.getLabel().equals(fieldName))
                    .findFirst()
                    .ifPresent(item -> consumer.accept(item.getField()));
        } else {
            items.stream()
                    .findFirst()
                    .ifPresent(item -> consumer.accept(item.getField()));
        }
    }

    /// @return The names of the fields in the list, in order.
    public List<String> getFieldNames() {
        final List<String> names = new ArrayList<>(items.size());
        for (final FieldInfoSelectionItem item : items) {
            names.add(item.getField().getFldName());
        }
        return names;
    }

    @Override
    public FieldInfoSelectionItem wrap(final QueryField item) {
        return new FieldInfoSelectionItem(item);
    }

    @Override
    public QueryField unwrap(final FieldInfoSelectionItem selectionItem) {
        if (selectionItem == null) {
            return null;
        }
        return selectionItem.getField();
    }

    @Override
    public void setTaskMonitorFactory(final TaskMonitorFactory taskMonitorFactory) {

    }
}
