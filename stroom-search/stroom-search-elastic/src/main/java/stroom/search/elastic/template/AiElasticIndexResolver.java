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

package stroom.search.elastic.template;

import stroom.ai.api.ElasticIndexResolver;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.template.ElasticIndexTemplateReader.ReadFailure;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PermissionException;

import jakarta.inject.Inject;

/// Stroom AI's way to resolve an Elastic Index doc's index name to its concrete indices ([ElasticIndexResolver]),
/// with the doc's cluster connection, READ checked on the index doc. Nothing it meets fails the call: what can't be
/// known is a failed resolution, with why.
public class AiElasticIndexResolver implements ElasticIndexResolver {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AiElasticIndexResolver.class);

    private final ElasticIndexTemplateReader reader;

    /// @param reader Reads from the cluster.
    @Inject
    public AiElasticIndexResolver(final ElasticIndexTemplateReader reader) {
        this.reader = reader;
    }

    @Override
    public Resolved resolve(final DocRef index) {
        if (index == null || NullSafe.isBlankString(index.getUuid())) {
            return Resolved.failed("No Elastic Index doc is given");
        }
        if (!ElasticIndexDoc.TYPE.equals(NullSafe.nonBlankStringElse(index.getType(), ElasticIndexDoc.TYPE))) {
            return Resolved.failed("Not an Elastic Index doc: " + index.getType());
        }
        final DocRef indexRef = new DocRef(ElasticIndexDoc.TYPE, index.getUuid(), index.getName());
        try {
            return reader.concreteIndices(indexRef);
        } catch (final PermissionException e) {
            LOGGER.debug(() -> LogUtil.message("No permission to read Elastic Index {}: {}",
                    index.getUuid(), e.getMessage()));
            return Resolved.failed("The Elastic Index doc '" + NullSafe.nonBlankStringElse(index.getName(),
                    index.getUuid()) + "' can't be read by this user");
        } catch (final ReadFailure e) {
            return Resolved.failed(e.getMessage());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to resolve Elastic Index {}: {}",
                    index.getUuid(), e.getMessage()), e);
            return Resolved.failed(NullSafe.nonBlankStringElse(e.getMessage(), e.getClass().getSimpleName()));
        }
    }
}
