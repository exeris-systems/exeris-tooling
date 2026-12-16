package eu.exeris.e2e.boot;

import eu.exeris.e2e.postgres.PostgresTarget;
import eu.exeris.tooling.codegen.java.kernel.KernelIntegrationSupportGenerator;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The ADR-058 Amendment 2 gate: the generated integration tests of a build with a {@code TENANT}, a
 * {@code UNIVERSE} and a {@code GLOBAL} entity are compiled <b>and executed</b> against the
 * application they boot on a real PostgreSQL.
 *
 * <pre>
 *   @ExerisDomain source
 *        → javac + ExerisDomainProcessor        (real metadata)
 *        → CodegenPipeline.run                  (the application and its migrations)
 *        → CodegenPipeline.runIntegrationTests  (the *IT classes and their support)
 *        → javac over both trees                (JUnit 5, AssertJ, the kernel, Testcontainers' PostgreSQL module)
 *        → JUnit Platform launcher              (with exeris.it.postgres.url set to the server of this job)
 * </pre>
 *
 * <p>The support class creates its own {@code NOBYPASSRLS} role and database on the server and applies
 * every generated migration as that role, so the run needs the administrative login the server's URL
 * names and leaves nothing behind. A second case removes {@code FORCE ROW LEVEL SECURITY} from the
 * emitted migrations and asserts that the isolation tests then fail: with the table's owner exempt from
 * its own policies, tenant B reads tenant A's row, which only a forced table withholds.
 *
 * <p>Runs in the {@code e2e-postgres} profile, which sets {@code exeris.e2e.postgres.url}.
 */
@Tag("e2e")
@Tag("boot")
@Tag("postgres")
@DisplayName("ADR-058 Amendment 2 — the generated integration tests pass against the application on PostgreSQL")
class GeneratedIntegrationTestsPostgresE2ETest {

    private static final String SERVER_PROPERTY = KernelIntegrationSupportGenerator.POSTGRES_URL_PROPERTY;

    @TempDir
    static Path workspace;

    private static PostgresIntegrationFixture fixture;
    private static String previousUrl;

    @BeforeAll
    static void generateCompileAndPointAtTheServer() throws IOException {
        PostgresTarget target = PostgresTarget.required();
        fixture = PostgresIntegrationFixture.build(workspace);
        previousUrl = System.getProperty(SERVER_PROPERTY);
        System.setProperty(SERVER_PROPERTY, target.url());
    }

    @AfterAll
    static void restoreTheProperty() {
        if (previousUrl == null) {
            System.clearProperty(SERVER_PROPERTY);
        } else {
            System.setProperty(SERVER_PROPERTY, previousUrl);
        }
    }

    @Test
    @DisplayName("the integration tests pass, and a CRUD, an isolation, a row-level-security and a route-policy case ran")
    void integrationTestsPass() throws Exception {
        AtomicReference<TestExecutionSummary> summary = new AtomicReference<>();

        Map<String, String> outcomes = fixture.run(fixture.integrationTestClasses(name -> true), null, summary);

        assertThat(summary.get().getTestsFailedCount()).as("integration-test failures:%n%s",
                PostgresIntegrationFixture.render(summary.get())).isZero();
        assertThat(summary.get().getTestsSucceededCount()).isEqualTo(outcomes.size()).isPositive();
        assertThat(outcomes).as("every case's outcome").allSatisfy((name, outcome) ->
                assertThat(outcome).as(name).isEqualTo("SUCCESSFUL"))
                .containsKeys(
                "AccountCrudIT.aRowRoundTripsThroughEveryRoute",
                "LineCrudIT.accountIdTargetStillReferencedCannotBeDeleted",
                "LedgerCrudIT.anUpdateCarryingAReplacedVersionIsConflict",
                "OutpostCrudIT.aRowRoundTripsThroughEveryRoute",
                "MemoCrudIT.aRowRoundTripsThroughEveryRoute",
                "AccountTenantIsolationIT.aRowOfOneTenantIsAbsentForTheOther",
                "AccountTenantIsolationIT.aCreateNamingTheOtherTenantAsOwnerIsBadRequest",
                "LineTenantIsolationIT.aRowOfOneTenantIsAbsentForTheOther",
                "LedgerTenantIsolationIT.aRowOfOneTenantIsAbsentForTheOther",
                "OutpostTenantIsolationIT.aRowOfOneTenantIsAbsentForTheOther",
                "RowLevelSecurityIT.theRoleIsNeitherSuperuserNorAllowedToBypassPolicies",
                "RowLevelSecurityIT.everyTenantTableEnablesAndForcesRowLevelSecurity",
                "RowLevelSecurityIT.accountRowsFollowTheTenantSetting",
                "RowLevelSecurityIT.outpostRowsFollowTheTenantSetting",
                "GeneratedRoutePolicyIT.accountRoutesRefuseAnAnonymousCaller",
                "GeneratedRoutePolicyIT.accountRoutesAdmitEachDeclaredScope",
                "GeneratedRoutePolicyIT.ledgerRoutesAdmitAnyVerifiedCaller");
    }

    @Test
    @DisplayName("without FORCE ROW LEVEL SECURITY the isolation tests fail: the owner role would see every tenant")
    void anUnforcedTableFailsTheIsolationTests() throws Exception {
        Path unforced = workspace.resolve("unforced");
        try (Stream<Path> migrations = Files.walk(fixture.generatedMain().resolve("db/migration"))) {
            for (Path migration : migrations.filter(p -> p.toString().endsWith(".sql")).toList()) {
                Path copy = unforced.resolve("db/migration").resolve(migration.getFileName().toString());
                Files.createDirectories(copy.getParent());
                Files.writeString(copy, Files.readString(migration)
                        .replaceAll("(?m)^ALTER TABLE \\w+ FORCE ROW LEVEL SECURITY;\\R", ""));
            }
        }
        assertThat(Files.readString(fixture.generatedMain().resolve("db/migration").resolve(
                firstMigration(fixture.generatedMain().resolve("db/migration"), "create_accounts"))))
                .contains("FORCE ROW LEVEL SECURITY");
        AtomicReference<TestExecutionSummary> summary = new AtomicReference<>();

        Map<String, String> outcomes = fixture.run(
                fixture.integrationTestClasses(name -> name.endsWith("AccountTenantIsolationIT")), unforced, summary);

        assertThat(outcomes).containsEntry("AccountTenantIsolationIT.aRowOfOneTenantIsAbsentForTheOther", "FAILED");
        assertThat(PostgresIntegrationFixture.render(summary.get())).contains("404");
    }

    private static String firstMigration(Path directory, String name) throws IOException {
        try (Stream<Path> migrations = Files.list(directory)) {
            List<String> names = migrations.map(p -> p.getFileName().toString()).filter(n -> n.contains(name))
                    .sorted().toList();
            assertThat(names).isNotEmpty();
            return names.getFirst();
        }
    }
}
