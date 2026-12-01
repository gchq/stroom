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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The XSLT an `xsl:import` or `xsl:include` href names, found as Stroom's URI resolver finds it: the one XSLT
/// document of that name, else the one whose UUID the href holds; read as the user.
final class XsltImports {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(XsltImports.class);
    private static final Pattern UUID_IN_HREF = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    // A doc ref string's UUID, `uuid='…'` (or in double quotes), as Stroom's resolver reads it first.
    private static final Pattern UUID_PART = Pattern.compile("uuid=(['\"])([^'\"]+)\\1");

    // A doc ref string's name, `name='…'` (or in double quotes).
    private static final Pattern NAME_PART = Pattern.compile("name=(['\"])([^'\"]+)\\1");

    private XsltImports() {
        // Static only.
    }

    /// @param href An import's href.
    /// @return It as said to the user: the name it gives, quoted, with its UUID where it gives one
    /// (`'ACME - Common' (u-1)`); else the href, quoted.
    static String named(final String href) {
        final Matcher name = NAME_PART.matcher(NullSafe.string(href));
        if (!name.find()) {
            return "'" + NullSafe.string(href) + "'";
        }
        final Matcher uuid = UUID_PART.matcher(NullSafe.string(href));
        return uuid.find()
                ? "'" + name.group(2) + "' (" + uuid.group(2) + ")"
                : "'" + name.group(2) + "'";
    }

    /// @param docFinder      Finds XSLT documents by name.
    /// @param documentAccess Reads one as the user.
    /// @param href           An import's href.
    /// @return The XSLT it names, or empty when none (or more than one) is found, or the user may not read it.
    static Optional<XsltDoc> resolve(final DocFinder docFinder,
                                     final DocumentAccess documentAccess,
                                     final String href) {
        try {
            List<DocRef> found = NullSafe.list(docFinder.findByName(XsltDoc.TYPE, href, false));
            if (found.isEmpty()) {
                final Matcher part = UUID_PART.matcher(href);
                final Matcher matcher = UUID_IN_HREF.matcher(href);
                found = part.find()
                        ? List.of(new DocRef(XsltDoc.TYPE, part.group(2)))
                        : matcher.find()
                                ? List.of(new DocRef(XsltDoc.TYPE, matcher.group()))
                                : List.of();
            }
            // Stroom refuses a name more than one XSLT has: so does this.
            return found.size() == 1
                    ? documentAccess.read(found.getFirst(), XsltDoc.class)
                    : Optional.empty();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to resolve the XSLT {}: {}", href, e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// @param docFinder      Finds XSLT documents by name.
    /// @param documentAccess Reads one as the user.
    /// @return Finds the document an href names, as [#resolve] does.
    static Function<String, Optional<ModuleChecks.Imported>> resolver(final DocFinder docFinder,
                                                                      final DocumentAccess documentAccess) {
        return resolver(docFinder, documentAccess, Map.of());
    }

    /// @param docFinder      Finds XSLT documents by name.
    /// @param documentAccess Reads one as the user.
    /// @param unsaved        The code of modules not saved yet, by the href that will import them (a source type
    ///                       group's common module, made or changed by the build being generated).
    /// @return Finds the document an href names: an unsaved module's code first, else as [#resolve] does.
    static Function<String, Optional<ModuleChecks.Imported>> resolver(final DocFinder docFinder,
                                                                      final DocumentAccess documentAccess,
                                                                      final Map<String, String> unsaved) {
        final Map<String, String> pending = NullSafe.map(unsaved);
        return href -> {
            if (pending.get(href) != null) {
                final Matcher uuid = UUID_PART.matcher(href);
                return Optional.of(new ModuleChecks.Imported(uuid.find()
                        ? uuid.group(2)
                        : href, href, pending.get(href)));
            }
            return resolve(docFinder, documentAccess, href)
                    .map(doc -> new ModuleChecks.Imported(doc.getUuid(), doc.getName(), doc.getData()));
        };
    }

    /// @param docFinder      Finds XSLT documents by name.
    /// @param documentAccess Reads one as the user.
    /// @param code           An XSLT.
    /// @return Every document it pulls in, through its imports and includes and theirs.
    static ImportClosure closure(final DocFinder docFinder, final DocumentAccess documentAccess, final String code) {
        return ImportClosure.of(code, resolver(docFinder, documentAccess));
    }
}
