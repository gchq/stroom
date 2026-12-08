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

package stroom.dataconnection.impl;

import stroom.aws.common.AwsIdentityResolver;
import stroom.aws.common.shared.AwsIdentity;
import stroom.dataconnection.shared.AthenaConnectionSettings;
import stroom.dataconnection.shared.CsvSettings;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.dataconnection.shared.DataConnectionType;
import stroom.dataconnection.shared.ExcelSettings;
import stroom.dataconnection.shared.JdbcConnectionSettings;
import stroom.dataconnection.shared.LdapSettings;
import stroom.docref.DocRef;
import stroom.docstore.api.AbstractDocumentStore;
import stroom.docstore.api.StoreFactory;
import stroom.importexport.api.ImportExportDocument;
import stroom.importexport.shared.ImportSettings;
import stroom.importexport.shared.ImportState;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LogUtil;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// Stores [DataConnectionDoc] documents.
///
/// A JDBC or LDAP URL, or an Amazon Athena region and workgroup, is checked against the administrator's
/// controls when a user saves a document, so a mistake is reported at once. Imports are not checked,
/// so a content pack can be imported and then edited; its settings are checked again whenever it
/// connects.
@Singleton
public class DataConnectionStoreImpl
        extends AbstractDocumentStore<DataConnectionDoc>
        implements DataConnectionStore {

    /// The file name given to a stored workbook that has none, e.g. from an import.
    static final String DEFAULT_WORKBOOK_NAME = "workbook.xlsx";

    private final Provider<DataConnectionConfig> configProvider;
    private final ExcelUploads excelUploads;
    private final Provider<AwsIdentityResolver> awsIdentityResolverProvider;
    private final DataConnectionSerialiser serialiser;

    /// Creates the instance. Guice supplies every argument.
    @Inject
    DataConnectionStoreImpl(final StoreFactory storeFactory,
                                final SecurityContext securityContext,
                                final DataConnectionSerialiser serialiser,
                                final Provider<DataConnectionConfig> configProvider,
                                final ExcelUploads excelUploads,
                                final Provider<AwsIdentityResolver> awsIdentityResolverProvider) {
        super(storeFactory,
                securityContext,
                serialiser,
                DataConnectionDoc.TYPE,
                DataConnectionDoc::builder,
                DataConnectionDoc::copy);
        this.configProvider = configProvider;
        this.excelUploads = excelUploads;
        this.awsIdentityResolverProvider = awsIdentityResolverProvider;
        this.serialiser = serialiser;
    }

    /// Saves a document, refusing settings the administrator has not allowed: a JDBC URL or driver
    /// property, an Athena region and workgroup, an LDAP URL, plain LDAP, or CSV or a workbook larger
    /// than the stored data limit.
    ///
    /// A document with no URL or region yet may be saved, so it can be built up over several saves.
    /// Only the connection settings of the document's type are checked, but held data is checked
    /// whatever the type, as it stays in the document.
    ///
    /// A user who changes the Athena settings of a document whose identity names a stored credential
    /// must be able to use it, as queries run by others send it where the settings say.
    ///
    /// The editor never has an Excel document's workbook. If it sends the key of a new upload, that
    /// workbook is stored. If it is saving a copy, the workbook is copied from the document it names,
    /// which the user must be able to read. Otherwise the workbook already stored is kept.
    ///
    /// @param document The document to save.
    /// @return The saved document.
    /// @throws EntityServiceException If the settings break the administrator's controls.
    @Override
    public DataConnectionDoc writeDocument(final DataConnectionDoc document) {
        final DataConnectionDoc withWorkbook = withWorkbook(document);
        final List<String> problems = findProblems(withWorkbook);
        if (!problems.isEmpty()) {
            throw new EntityServiceException(String.join("\n", problems));
        }
        checkCanUseAthenaCredential(withWorkbook);
        final DataConnectionDoc saved = super.writeDocument(withWorkbook);
        final ResourceKey uploadKey = NullSafe.get(document.getExcel(), ExcelSettings::getUploadKey);
        if (uploadKey != null) {
            excelUploads.delete(uploadKey);
        }
        return saved;
    }

    /// A stored workbook always has a file name, so settings with none and no new workbook remove it on
    /// save. The upload key and the document to copy from are cleared so they are never stored.
    @Override
    public DataConnectionDoc withWorkbook(final DataConnectionDoc document) {
        final ExcelSettings excel = document.getExcel();
        if (excel == null) {
            return document;
        }
        final byte[] data;
        if (excel.getUploadKey() != null) {
            data = excelUploads.read(excel.getUploadKey());
        } else if (excel.getData() != null) {
            data = excel.getData();
        } else if (excel.getCopyWorkbookFrom() != null) {
            data = storedWorkbook(DataConnectionDoc.buildDocRef()
                    .uuid(excel.getCopyWorkbookFrom())
                    .build());
        } else if (NullSafe.isBlankString(excel.getFileName()) || document.getUuid() == null) {
            data = null;
        } else {
            data = storedWorkbook(document.asDocRef());
        }
        return document.copy()
                .excel(excel.copy()
                        .fileName(data == null
                                ? null
                                : NullSafe.nonBlankStringElse(excel.getFileName(), DEFAULT_WORKBOOK_NAME))
                        .uploadKey(null)
                        .copyWorkbookFrom(null)
                        .data(data)
                        .build())
                .build();
    }

    private void checkCanUseAthenaCredential(final DataConnectionDoc document) {
        final AthenaConnectionSettings athena = document.getAthena();
        if (athena != null) {
            final AthenaConnectionSettings stored = NullSafe.get(
                    readDocument(document.asDocRef()), DataConnectionDoc::getAthena);
            awsIdentityResolverProvider.get().checkCurrentUserCanUseIfChanged(
                    athena.getIdentity(),
                    NullSafe.get(stored, AthenaConnectionSettings::getIdentity),
                    !Objects.equals(athena, stored));
        }
    }

    /// Imports the document. If its Athena identity names a stored credential the importing user
    /// cannot use, or that does not exist, and the Athena settings differ from those stored, the
    /// credential is left out with a warning, as a save would be refused. See
    /// [AwsIdentityResolver#identityToImport]. The other settings are not checked, so a content
    /// pack can be imported and then edited.
    ///
    /// @param docRef               The document.
    /// @param importExportDocument The document as exported.
    /// @param importState          Collects the import's messages.
    /// @param importSettings       How to import.
    /// @return The document.
    @Override
    public DocRef importDocument(final DocRef docRef,
                                 final ImportExportDocument importExportDocument,
                                 final ImportState importState,
                                 final ImportSettings importSettings) {
        ImportExportDocument toImport = importExportDocument;
        if (importExportDocument != null) {
            try {
                final DataConnectionDoc doc = serialiser.read(importExportDocument);
                final AthenaConnectionSettings athena = doc.getAthena();
                final AwsIdentity incoming = NullSafe.get(athena, AthenaConnectionSettings::getIdentity);
                if (incoming != null) {
                    final AthenaConnectionSettings stored = getStore().exists(docRef)
                            ? NullSafe.get(getStore().readDocument(docRef), DataConnectionDoc::getAthena)
                            : null;
                    final AwsIdentity imported = awsIdentityResolverProvider.get().identityToImport(
                            incoming,
                            NullSafe.get(stored, AthenaConnectionSettings::getIdentity),
                            !Objects.equals(athena, stored));
                    if (!Objects.equals(imported, incoming)) {
                        AwsIdentityResolver.warnCredentialLeftOut(
                                importState, incoming.getCredentialName(), docRef.getName());
                        toImport = serialiser.write(doc.copy()
                                .athena(athena.copy().identity(imported).build())
                                .build());
                    }
                }
            } catch (final IOException | RuntimeException e) {
                // As the store does for any document it cannot import, so the rest still are.
                importState.addMessage(Severity.ERROR, LogUtil.exceptionMessage(e));
                return docRef;
            }
        }
        return super.importDocument(docRef, toImport, importState, importSettings);
    }

    // Reading the document checks the user may read it.
    private byte[] storedWorkbook(final DocRef docRef) {
        final DataConnectionDoc stored = super.readDocument(docRef);
        if (stored == null) {
            throw new EntityServiceException("The Data Connection to take the workbook from was not found.");
        }
        return NullSafe.get(stored, DataConnectionDoc::getExcel, ExcelSettings::getData);
    }

    private List<String> findProblems(final DataConnectionDoc document) {
        final List<String> problems = new ArrayList<>(findStoredDataProblems(document));
        problems.addAll(findConnectionProblems(document));
        return problems;
    }

    // CSV is checked whatever the type, as it stays in the document after a switch to another type and
    // the editor can always clear it. A workbook is checked while the type is Excel; a new upload is
    // checked when read. So a workbook over the limit, say from an import, never stops another type
    // being saved, and can be removed in the editor.
    private List<String> findStoredDataProblems(final DataConnectionDoc document) {
        final List<String> problems = new ArrayList<>();
        final CsvSettings csv = document.getCsv();
        if (csv != null) {
            checkSize("CSV", CsvReader.utf8Length(csv.getData()), problems);
            try {
                CsvReader.format(csv);
            } catch (final IllegalArgumentException e) {
                problems.add(e.getMessage());
            }
        }
        final byte[] workbook = NullSafe.get(document.getExcel(), ExcelSettings::getData);
        if (workbook != null && DataConnectionType.EXCEL.equals(document.getSourceType())) {
            checkSize("workbook", workbook.length, problems);
        }
        return problems;
    }

    private void checkSize(final String dataName, final long size, final List<String> problems) {
        StoredDataLimit.findProblem(dataName, size, configProvider.get())
                .ifPresent(problem -> problems.add(problem + " Data Connections are for lookup tables and "
                                                   + "reference lists; send bulk data into Stroom as a feed."));
    }

    private List<String> findConnectionProblems(final DataConnectionDoc document) {
        // Settings not yet filled in are not checked, so a document can be saved part way through.
        final DataConnectionConfig config = configProvider.get();
        return switch (DataConnectionType.orDefault(document.getSourceType())) {
            case CSV, EXCEL -> List.of();
            case LDAP -> NullSafe.isNonBlankString(NullSafe.get(document.getLdap(), LdapSettings::getUrl))
                    ? LdapConnectionValidator.findProblems(document.getLdap(), config)
                    : List.of();
            case ATHENA -> NullSafe.isNonBlankString(
                    NullSafe.get(document.getAthena(), AthenaConnectionSettings::getRegion))
                    ? AthenaConnectionValidator.findProblems(document.getAthena(), config)
                    : List.of();
            case JDBC -> NullSafe.isNonBlankString(NullSafe.get(document.getJdbc(), JdbcConnectionSettings::getUrl))
                    ? JdbcConnectionValidator.findProblems(document.getJdbc(), config)
                    : List.of();
        };
    }
}
