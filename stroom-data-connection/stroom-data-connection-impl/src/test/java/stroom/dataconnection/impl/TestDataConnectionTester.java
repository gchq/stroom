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

import stroom.aws.common.AwsClientWithCredentials;
import stroom.credentials.api.StoredSecrets;
import stroom.dataconnection.shared.AthenaConnectionSettings;
import stroom.dataconnection.shared.DataColumn;
import stroom.dataconnection.shared.DataColumnType;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.dataconnection.shared.DataConnectionTestResponse;
import stroom.dataconnection.shared.DataConnectionType;
import stroom.dataconnection.shared.ExcelSettings;
import stroom.dataconnection.shared.JdbcConnectionSettings;
import stroom.dataconnection.shared.LdapSettings;
import stroom.security.api.SecurityContext;
import stroom.security.mock.MockSecurityContext;
import stroom.util.io.PathCreator;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResourceKey;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.athena.AthenaClient;
import software.amazon.awssdk.services.athena.model.GetDatabaseResponse;
import software.amazon.awssdk.services.athena.model.GetWorkGroupResponse;
import software.amazon.awssdk.services.athena.model.WorkGroup;
import software.amazon.awssdk.services.athena.model.WorkGroupConfiguration;
import software.amazon.awssdk.services.athena.model.WorkGroupState;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDataConnectionTester {

    private FakeJdbcDriver driver;

    @BeforeEach
    void setUp() throws SQLException {
        driver = FakeJdbcDriver.register();
    }

    @AfterEach
    void tearDown() throws SQLException {
        driver.deregister();
    }

    private final AthenaClient athenaClient = Mockito.mock(AthenaClient.class);
    private final DataConnectionStore store = Mockito.mock(DataConnectionStore.class);

    private DataConnectionTester tester(final SecurityContext securityContext) {
        final DataConnectionConfig config = new DataConnectionConfig(
                List.of(FakeJdbcDriver.ALLOWED_URL_PATTERN), null, null, null, null, null, null, null,
                List.of("^eu-west-2/primary$"), null, null, null, null, null);
        final StoredSecrets storedSecrets = Mockito.mock(StoredSecrets.class);
        final JdbcConnectionResolver resolver = new JdbcConnectionResolver(() -> config, () -> storedSecrets);
        final JdbcDriverLoader driverLoader = new JdbcDriverLoader(() -> config, Mockito.mock(PathCreator.class));
        final AthenaConnectionResolver athenaResolver = new AthenaConnectionResolver(
                () -> config,
                () -> AwsTestIdentities.allowingDefault(storedSecrets));
        final SqlFieldCache fieldCache = Mockito.mock(SqlFieldCache.class);
        final LdapConnector ldapConnector = new LdapConnector(
                new LdapConnectionResolver(() -> config, () -> storedSecrets),
                new LdapConnectionFactory(),
                null,
                () -> config);
        return new DataConnectionTester(
                () -> securityContext,
                new Connectors(
                        new JdbcConnector(null, resolver, driverLoader, fieldCache),
                        new AthenaConnector(null, athenaResolver, connection -> new AwsClientWithCredentials<>(
                                athenaClient, () -> {
                        }), fieldCache),
                        new CsvConnector(null, () -> config),
                        new ExcelConnector(null, () -> config),
                        ldapConnector),
                () -> config,
                () -> store,
                ldapConnector);
    }

    private static DataConnectionDoc athenaDoc(final String region) {
        return DataConnectionDoc.builder()
                .uuid("uuid-1")
                .name("Events")
                .sourceType(DataConnectionType.ATHENA)
                .athena(AthenaConnectionSettings.builder()
                        .region(region)
                        .database("events")
                        .identity(AwsTestIdentities.DEFAULT)
                        .build())
                .build();
    }

    @SuppressWarnings("unchecked")
    private void givenWorkGroup(final Long scanLimit) {
        Mockito.when(athenaClient.getWorkGroup(Mockito.any(Consumer.class))).thenReturn(GetWorkGroupResponse.builder()
                .workGroup(WorkGroup.builder()
                        .name("primary")
                        .state(WorkGroupState.ENABLED)
                        .configuration(WorkGroupConfiguration.builder()
                                .bytesScannedCutoffPerQuery(scanLimit)
                                .enforceWorkGroupConfiguration(false)
                                .resultConfiguration(result -> result.outputLocation("s3://results/stroom/"))
                                .build())
                        .build())
                .build());
        Mockito.when(athenaClient.getDatabase(Mockito.any(Consumer.class))).thenReturn(GetDatabaseResponse.builder()
                .database(database -> database.name("events"))
                .build());
    }

    private static DataConnectionDoc doc(final String url) {
        return DataConnectionDoc.builder()
                .uuid("uuid-1")
                .name("HR")
                .jdbc(JdbcConnectionSettings.builder()
                        .url(url)
                        .build())
                .build();
    }

    @Test
    void successfulTestReportsTheDatabaseAndAdvisesReadOnly() {
        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(doc(FakeJdbcDriver.URL));

        assertThat(response.isOk()).isTrue();
        assertThat(response.getMessage())
                .contains("FakeDB 1.2.3")
                .contains("Fake Driver 4.5")
                .contains(JdbcConnector.READ_ONLY_ADVICE);
    }

    @Test
    void testConnectionsAreReadOnlyAndClosed() throws SQLException {
        tester(new MockSecurityContext()).test(doc(FakeJdbcDriver.URL));

        assertThat(driver.getConnections()).isNotEmpty();
        for (final Connection connection : driver.getConnections()) {
            Mockito.verify(connection).setReadOnly(true);
            Mockito.verify(connection).close();
        }
    }

    @Test
    void urlNotAllowedFailsWithoutConnecting() {
        final DataConnectionTestResponse response = tester(new MockSecurityContext())
                .test(doc("jdbc:mysql://elsewhere:3306/hr"));

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).contains("allowedUrlPatterns");
        assertThat(driver.getConnections()).isEmpty();
    }

    @Test
    void missingUrlFails() {
        final DataConnectionTestResponse response = tester(new MockSecurityContext())
                .test(DataConnectionDoc.builder()
                        .uuid("uuid-1")
                        .build());

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).contains("No JDBC URL");
    }

    @Test
    @SuppressWarnings("unchecked")
    void athenaTestLooksUpTheWorkGroupAndDatabaseWithoutRunningAQuery() {
        // Every Athena query is billed, so the test must not run one.
        givenWorkGroup(1_000_000_000L);

        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(athenaDoc("eu-west-2"));

        assertThat(response.isOk()).isTrue();
        assertThat(response.getMessage())
                .contains("Amazon Athena in eu-west-2")
                .contains("Workgroup: primary (ENABLED)")
                .contains("Workgroup result location: s3://results/stroom/")
                .contains("Database: AwsDataCatalog.events")
                .contains("AWS identity: Stroom's default AWS identity")
                .contains("Workgroup data scan limit per query: 1.0G")
                .contains("Document data scan limit: none set")
                .contains("Workgroup enforces its settings: no, so the document's output location is used")
                .contains(AthenaConnector.ADVICE);
        Mockito.verify(athenaClient, Mockito.never()).startQueryExecution(Mockito.any(Consumer.class));
        Mockito.verify(athenaClient).close();
    }

    @Test
    void athenaTestPointsOutAMissingScanLimit() {
        givenWorkGroup(null);

        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(athenaDoc("eu-west-2"));

        assertThat(response.getMessage())
                .contains("Workgroup data scan limit per query: none set")
                .contains("Document data scan limit: none set");
    }

    @Test
    void athenaTestReportsTheDocumentsScanLimit() {
        givenWorkGroup(null);
        final DataConnectionDoc doc = athenaDoc("eu-west-2");
        final DataConnectionDoc withLimit = doc.copy()
                .athena(doc.getAthena().copy()
                        .maxDataScannedMb(500)
                        .build())
                .build();

        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(withLimit);

        assertThat(response.getMessage()).contains("Document data scan limit: 500 MB, checked while a query runs");
    }

    @Test
    void athenaWorkGroupNotAllowedFailsWithoutCallingAws() {
        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(athenaDoc("us-east-1"));

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).contains("allowedAthenaWorkGroups");
        Mockito.verifyNoInteractions(athenaClient);
    }

    @Test
    void athenaWithNoIdentityFailsWithoutCallingAws() {
        final DataConnectionDoc doc = athenaDoc("eu-west-2");
        final DataConnectionDoc noIdentity = doc.copy()
                .athena(doc.getAthena().copy()
                        .identity(null)
                        .build())
                .build();

        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(noIdentity);

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).contains("Choose an AWS identity.");
        Mockito.verifyNoInteractions(athenaClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void athenaErrorIsReported() {
        Mockito.when(athenaClient.getWorkGroup(Mockito.any(Consumer.class)))
                .thenThrow(new IllegalStateException("The security token included in the request is invalid."));

        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(athenaDoc("eu-west-2"));

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).contains("security token");
    }

    @Test
    @SuppressWarnings("unchecked")
    void athenaCredentialFailureIsExplained() {
        Mockito.when(athenaClient.getWorkGroup(Mockito.any(Consumer.class)))
                .thenThrow(SdkClientException.create(
                        "Unable to load credentials from any of the providers in the chain"));

        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(athenaDoc("eu-west-2"));

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage())
                .contains("No AWS credentials were found for Stroom's default AWS identity.");
    }

    @Test
    void userWhoCannotEditIsRefused() {
        // Otherwise a user could send a credential they can use to a server of their choosing.
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.any())).thenReturn(false);

        assertThatThrownBy(() -> tester(securityContext).test(doc(FakeJdbcDriver.URL)))
                .isInstanceOf(PermissionException.class);
        assertThat(driver.getConnections()).isEmpty();
    }

    private static DataConnectionDoc ldapDoc() {
        return DataConnectionDoc.builder()
                .uuid("uuid-1")
                .name("Staff")
                .sourceType(DataConnectionType.LDAP)
                .ldap(LdapSettings.builder()
                        .url("ldaps://directory.example.org:636")
                        .credentialName("directory-reader")
                        .baseDn("ou=People,dc=example,dc=org")
                        .build())
                .build();
    }

    @Test
    void ldapAttributeDetectionNeedsEditPermission() {
        // Detecting searches the directory with the credential the document names.
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.any())).thenReturn(false);

        assertThatThrownBy(() -> tester(securityContext).detectColumns(ldapDoc()))
                .isInstanceOf(PermissionException.class);
    }

    @Test
    void ldapAttributeDetectionChecksTheSettingsFirst() {
        // No LDAP URL is allowed by the configuration here, so nothing is contacted.
        assertThatThrownBy(() -> tester(new MockSecurityContext()).detectColumns(ldapDoc()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dataConnection.allowedLdapUrlPatterns");
    }

    @Test
    void ldapTestOfAUrlNotAllowedFails() {
        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(ldapDoc());

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).contains("dataConnection.allowedLdapUrlPatterns");
    }

    @Test
    void noDocumentIsRefused() {
        assertThatThrownBy(() -> tester(new MockSecurityContext()).test(null))
                .isInstanceOf(EntityServiceException.class);
    }

    private static final ResourceKey UPLOAD = new ResourceKey("upload-1", "teams.xlsx");
    private static final byte[] TEAMS = TestExcelReader.xlsx(new Object[][]{
            {"team", "members"},
            {"Red", 4},
            {"Blue", 7}});

    private static DataConnectionDoc excelDoc(final ResourceKey uploadKey) {
        return DataConnectionDoc.builder()
                .uuid("uuid-1")
                .name("Teams")
                .sourceType(DataConnectionType.EXCEL)
                .excel(ExcelSettings.builder()
                        .fileName(uploadKey == null
                                ? "teams.xlsx"
                                : null)
                        .uploadKey(uploadKey)
                        .build())
                .build();
    }

    @Test
    void columnsOfTheWorkbookTheStoreFindsAreDetected() {
        // The store finds the workbook the settings name, whether uploaded or stored.
        Mockito.when(store.withWorkbook(Mockito.any())).thenAnswer(invocation -> withData(invocation.getArgument(0)));

        assertThat(tester(new MockSecurityContext()).detectColumns(excelDoc(UPLOAD))).containsExactly(
                new DataColumn("team", DataColumnType.TEXT),
                new DataColumn("members", DataColumnType.LONG));
    }

    @Test
    void workbookTheStoreFindsIsChecked() {
        Mockito.when(store.withWorkbook(Mockito.any())).thenAnswer(invocation -> withData(invocation.getArgument(0)));

        final DataConnectionTestResponse response = tester(new MockSecurityContext()).test(excelDoc(null));

        assertThat(response.isOk()).isTrue();
        assertThat(response.getMessage()).startsWith("Read 2 rows of 2 columns.");
    }

    @Test
    void excelDocumentWithoutAWorkbookHasNoColumnsToDetect() {
        // No file name means no workbook, e.g. after Remove, so the store finds none.
        final DataConnectionDoc removed = excelDoc(null).copy()
                .excel(ExcelSettings.builder().build())
                .build();
        Mockito.when(store.withWorkbook(removed)).thenReturn(removed);

        assertThatThrownBy(() -> tester(new MockSecurityContext()).detectColumns(removed))
                .hasMessageContaining("There is no workbook");
    }

    @Test
    void workbookSentInTheRequestIsIgnored() {
        // A test of a workbook the client sent would say nothing of the one the document is queried
        // with, so the store is asked for the stored one.
        final byte[] sent = TestExcelReader.xlsx(new Object[][]{{"other"}, {"x"}});
        final DataConnectionDoc withSentData = excelDoc(null).copy()
                .excel(excelDoc(null).getExcel().copy()
                        .data(sent)
                        .build())
                .build();
        final ArgumentCaptor<DataConnectionDoc> askedFor = ArgumentCaptor.forClass(DataConnectionDoc.class);
        Mockito.when(store.withWorkbook(askedFor.capture()))
                .thenAnswer(invocation -> withData(invocation.getArgument(0)));

        final DataConnectionTester tester = tester(new MockSecurityContext());
        final DataConnectionTestResponse response = tester.test(withSentData);
        final List<DataColumn> columns = tester.detectColumns(withSentData);

        assertThat(askedFor.getAllValues())
                .hasSize(2)
                .allSatisfy(doc -> {
                    assertThat(doc.getExcel().getData()).isNull();
                    assertThat(doc.getExcel().getFileName()).isEqualTo("teams.xlsx");
                });
        assertThat(response.getMessage()).startsWith("Read 2 rows of 2 columns.");
        assertThat(columns).extracting(DataColumn::getName).containsExactly("team", "members");
    }

    private static DataConnectionDoc withData(final DataConnectionDoc doc) {
        return doc.copy()
                .excel(doc.getExcel().copy()
                        .uploadKey(null)
                        .data(TEAMS)
                        .build())
                .build();
    }
}
