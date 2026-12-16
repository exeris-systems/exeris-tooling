package eu.exeris.e2e.boot;

import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-058 Amendment 2, the half of the gate that needs no server: the integration-test tree of a
 * build with a tenant-partitioned entity compiles against the real kernel jars and the real
 * Testcontainers 2.0.5 jars, and nothing else imports Testcontainers than the one class that starts
 * PostgreSQL. Running the tree is {@code GeneratedIntegrationTestsPostgresE2ETest}'s.
 */
@Tag("e2e")
@Tag("boot")
@DisplayName("ADR-058 Amendment 2: the PostgreSQL integration-test tree compiles against Testcontainers and the kernel")
class GeneratedPostgresIntegrationTestsCompileE2ETest {

    private static final Pattern IMPORT = Pattern.compile("^import (?:static )?([\\w.]+);", Pattern.MULTILINE);

    @TempDir
    static Path workspace;

    private static PostgresIntegrationFixture fixture;

    @BeforeAll
    static void generateAndCompile() throws IOException {
        fixture = PostgresIntegrationFixture.build(workspace);
    }

    @Test
    @DisplayName("a build with a TENANT and a UNIVERSE entity is written, and its tree names every kind of test")
    void treeIsWritten() throws IOException {
        assertThat(fixture.run().withheld()).isFalse();
        String base = "eu/exeris/e2e/itpg/";
        assertThat(fixture.integrationTree()).containsKeys(
                base + "testsupport/ApplicationUnderTest.java",
                base + "testsupport/IntegrationHttp.java",
                base + "testsupport/IntegrationTokens.java",
                base + "RowLevelSecurityIT.java",
                base + "GeneratedRoutePolicyIT.java",
                base + "handler/AccountCrudIT.java",
                base + "handler/AccountTenantIsolationIT.java",
                base + "handler/LineTenantIsolationIT.java",
                base + "handler/LedgerTenantIsolationIT.java",
                base + "handler/OutpostTenantIsolationIT.java",
                base + "handler/MemoCrudIT.java");
        assertThat(fixture.integrationTree()).doesNotContainKey(base + "handler/MemoTenantIsolationIT.java");
    }

    @Test
    @DisplayName("only ApplicationUnderTest imports Testcontainers, and no file imports H2 or the PostgreSQL driver")
    void onlyOneClassImportsTestcontainers() throws IOException {
        Map<String, String> tree = fixture.integrationTree();
        for (Map.Entry<String, String> file : tree.entrySet()) {
            if (!file.getKey().endsWith(".java")) {
                continue;
            }
            TreeSet<String> imports = new TreeSet<>();
            Matcher matcher = IMPORT.matcher(file.getValue());
            while (matcher.find()) {
                imports.add(matcher.group(1));
            }
            Set<String> testcontainers = imports.stream().filter(i -> i.startsWith("org.testcontainers."))
                    .collect(Collectors.toCollection(TreeSet::new));
            if (file.getKey().endsWith("testsupport/ApplicationUnderTest.java")) {
                assertThat(testcontainers).as(file.getKey()).containsExactly(
                        "org.testcontainers.DockerClientFactory", "org.testcontainers.postgresql.PostgreSQLContainer",
                        "org.testcontainers.utility.DockerImageName");
            } else {
                assertThat(testcontainers).as(file.getKey()).isEmpty();
            }
            assertThat(imports).as(file.getKey()).noneMatch(i -> i.startsWith("org.h2.")
                    || i.startsWith("org.postgresql.") || i.startsWith("org.slf4j."));
        }
    }

    @Test
    @DisplayName("the same metadata gives the same PostgreSQL integration-test tree, byte for byte")
    void emissionIsDeterministic() throws IOException {
        Path again = workspace.resolve("again");
        CodegenPipeline.createDefault().runIntegrationTests(fixture.entityClasses().resolve("exeris-metadata"), again,
                PostgresIntegrationFixture.BASE_PACKAGE);

        assertThat(PostgresIntegrationFixture.contents(again)).isEqualTo(fixture.integrationTree());
    }

    @Test
    @DisplayName("a UNIVERSE entity's bodies never name its shared-scope field")
    void universeBodiesLeaveTheSharedScopeOut() throws IOException {
        Map<String, String> tree = fixture.integrationTree();
        for (String file : new String[]{"handler/OutpostCrudIT.java", "handler/OutpostTenantIsolationIT.java"}) {
            assertThat(tree.get("eu/exeris/e2e/itpg/" + file)).as(file).contains("label").doesNotContain("universeId");
        }
    }
}
