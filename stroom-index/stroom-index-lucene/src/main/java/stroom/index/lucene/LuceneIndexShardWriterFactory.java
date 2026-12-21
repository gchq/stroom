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

package stroom.index.lucene;

import stroom.index.impl.FileCalls;
import stroom.index.impl.IndexConfig;
import stroom.index.impl.IndexShardDao;
import stroom.index.impl.IndexShardWriter;
import stroom.index.shared.IndexShard;
import stroom.util.io.PathCreator;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

class LuceneIndexShardWriterFactory {

    private final IndexShardDao indexShardDao;
    private final Provider<IndexConfig> indexConfigProvider;
    private final Provider<FieldFactory> fieldFactoryProvider;
    private final PathCreator pathCreator;

    @Inject
    LuceneIndexShardWriterFactory(final IndexShardDao indexShardDao,
                                  final Provider<IndexConfig> indexConfigProvider,
                                  final Provider<FieldFactory> fieldFactoryProvider,
                                  final PathCreator pathCreator) {
        this.indexShardDao = indexShardDao;
        this.indexConfigProvider = indexConfigProvider;
        this.fieldFactoryProvider = fieldFactoryProvider;
        this.pathCreator = pathCreator;
    }

    IndexShardWriter create(final IndexShard indexShard,
                            final int maxDocumentCount,
                            final FileCalls fileCalls) {
        return new LuceneIndexShardWriter(
                indexShardDao,
                indexConfigProvider.get(),
                indexShard,
                pathCreator,
                maxDocumentCount,
                fieldFactoryProvider.get(),
                fileCalls);
    }
}
