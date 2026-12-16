package eu.exeris.tooling.initializr.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelTest {

    /** The topologies that write one service from the request's artifactId. */
    private static final List<ProjectTopology> SERVICE_TOPOLOGIES =
            List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E);

    private static ProjectScaffoldRequest request(String groupId, String artifactId, String pkg, String name,
                                                  String entity) {
        return new ProjectScaffoldRequest(groupId, artifactId, pkg, name, ProjectTopology.BACKEND_ONLY,
                DatabaseType.H2, entity);
    }

    @Test
    @DisplayName("derives the package, the name and the entity when they are not given")
    void defaults() {
        ProjectScaffoldRequest request = request("com.example", "order-service", null, null, null);
        assertThat(request.packageName()).isEqualTo("com.example.order.service");
        assertThat(request.name()).isEqualTo("order-service");
        assertThat(request.entityName()).isEqualTo("Item");
    }

    @Test
    @DisplayName("the seven-argument constructor leaves the integration tests off")
    void integrationTestsDefault() {
        assertThat(request("com.example", "shop", null, null, null).integrationTests()).isFalse();
        assertThat(new ProjectScaffoldRequest("com.example", "shop", null, null, ProjectTopology.E2E,
                DatabaseType.POSTGRESQL, null, List.of(), List.of(), null, true).integrationTests()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"postgres", "public", "none", "template0", "template1", "pg-tools"})
    @DisplayName("refuses an artifactId whose PostgreSQL database and role name is reserved")
    void refusesReservedPostgresNames(String artifactId) {
        for (ProjectTopology topology : SERVICE_TOPOLOGIES) {
            assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", artifactId, null, null, topology,
                    DatabaseType.POSTGRESQL, null)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("which PostgreSQL reserves");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"db-init", "frontend"})
    @DisplayName("refuses an artifactId that is a service of the compose file")
    void refusesComposeServiceNames(String artifactId) {
        for (ProjectTopology topology : SERVICE_TOPOLOGIES) {
            assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", artifactId, null, null, topology,
                    DatabaseType.POSTGRESQL, null)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("name of a service of the compose file");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"shop-", "shop_", "a..b", "a-_b", "a--b", "9lives", "a.b", "shop_api", "Shop",
        "shopAPI", "Frontend", "DB-INIT", "Postgres", "PG.catalog", "pg_x"})
    @DisplayName("refuses a PostgreSQL artifactId that does not match [a-z][a-z0-9]*(-[a-z0-9]+)*, naming the rule")
    void refusesArtifactIdOutsideTheRuleForPostgres(String artifactId) {
        for (ProjectTopology topology : SERVICE_TOPOLOGIES) {
            assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", artifactId, null, null, topology,
                    DatabaseType.POSTGRESQL, null)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("artifactId must match [a-z][a-z0-9]*(-[a-z0-9]+)*");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"-shop", "_postgres_", ".shop"})
    @DisplayName("refuses an artifactId that does not start with a letter or a digit, whatever the database")
    void refusesArtifactIdWithoutALeadingLetterOrDigit(String artifactId) {
        for (DatabaseType database : DatabaseType.values()) {
            assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", artifactId, null, null,
                    ProjectTopology.BACKEND_ONLY, database, null)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("artifactId must start with a letter or a digit");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"shop", "a", "a1", "order-service", "a-b-c", "shop2-api", "x9"})
    @DisplayName("accepts a PostgreSQL artifactId of the rule in every topology")
    void acceptsArtifactIdOfTheRuleForPostgres(String artifactId) {
        for (ProjectTopology topology : SERVICE_TOPOLOGIES) {
            assertThat(new ProjectScaffoldRequest("com.example", artifactId, null, null, topology,
                    DatabaseType.POSTGRESQL, null).artifactId()).isEqualTo(artifactId);
        }
    }

    @Test
    @DisplayName("accepts an upper-case artifactId for H2, which writes no compose file")
    void acceptsUpperCaseOnH2() {
        assertThat(request("com.example", "Shop", null, null, null).artifactId()).isEqualTo("Shop");
    }

    @ParameterizedTest
    @ValueSource(strings = {"postgres", "pg-tools", "db-init", "public"})
    @DisplayName("writes no database name for H2, so the same artifactId is accepted there")
    void acceptsReservedPostgresNamesOnH2(String artifactId) {
        assertThat(request("com.example", artifactId, null, null, null).artifactId()).isEqualTo(artifactId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pgsql", "mypg-tools", "postgres-api", "publicist", "nonexistent", "template2", "pgx"})
    @DisplayName("accepts an artifactId that only resembles a reserved name")
    void acceptsNearReservedNames(String artifactId) {
        assertThat(new ProjectScaffoldRequest("com.example", artifactId, null, null, ProjectTopology.BACKEND_ONLY,
                DatabaseType.POSTGRESQL, null).artifactId()).isEqualTo(artifactId);
    }

    @Test
    @DisplayName("derives the database and role name: lower case, '_' for a run of other characters, a letter first")
    void databaseName() {
        assertThat(ProjectScaffoldRequest.databaseName("order-service")).isEqualTo("order_service");
        assertThat(ProjectScaffoldRequest.databaseName("Order.Svc--x")).isEqualTo("order_svc_x");
        assertThat(ProjectScaffoldRequest.databaseName("9lives")).isEqualTo("app_9lives");
        assertThat(ProjectScaffoldRequest.databaseName("a.")).isEqualTo("a");
    }

    @Test
    @DisplayName("derives a valid package from coordinates with digits, keywords and other characters")
    void derivePackage() {
        assertThat(ProjectScaffoldRequest.derivePackage("Com.Example", "2fa-int.App_x")).isEqualTo("com.example._2fa.int_.app_x");
        assertThat(ProjectScaffoldRequest.derivePackage("org..x", "-")).isEqualTo("org.x");
    }

    @ParameterizedTest
    @ValueSource(strings = {"com example", "com/example", "", "com.ex$ample"})
    @DisplayName("refuses a groupId with characters Maven does not allow")
    void refusesGroupId(String groupId) {
        assertThatThrownBy(() -> request(groupId, "demo", "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("groupId");
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "..", "...."})
    @DisplayName("refuses an artifactId or groupId made only of dots, which name a directory")
    void refusesDotsOnly(String value) {
        assertThatThrownBy(() -> request("com.example", value, "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("artifactId");
        assertThatThrownBy(() -> request(value, "demo", "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("groupId");
    }

    @Test
    @DisplayName("refuses an artifactId with characters Maven does not allow")
    void refusesArtifactId() {
        assertThatThrownBy(() -> request("com.example", "my app", null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("artifactId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"com.example.class", "1com", "com..example", "com.ex-ample"})
    @DisplayName("refuses a package that is not a Java package name")
    void refusesPackage(String pkg) {
        assertThatThrownBy(() -> request("com.example", "demo", pkg, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("package");
    }

    @ParameterizedTest
    @ValueSource(strings = {"item", "Item$", "Ítem", "1Item", "Order Line"})
    @DisplayName("refuses an entity that is not an upper-case ASCII type name")
    void refusesEntity(String entity) {
        assertThatThrownBy(() -> request("com.example", "demo", null, null, entity))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("entity");
    }

    @ParameterizedTest
    @ValueSource(strings = {" ", "two\nlines"})
    @DisplayName("refuses a name that is blank or not one line")
    void refusesName(String name) {
        assertThatThrownBy(() -> request("com.example", "demo", null, name, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("name");
    }

    @ParameterizedTest
    @ValueSource(strings = {"UUID", "Field", "ExerisDomain", "String"})
    @DisplayName("refuses an entity named like a type the entity template refers to, and lists them")
    void refusesReservedEntity(String entity) {
        assertThat(ProjectScaffoldRequest.RESERVED_ENTITY_NAMES).contains(entity);
        assertThatThrownBy(() -> request("com.example", "demo", null, null, entity))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("entity")
                .hasMessageContaining("UUID");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Con", "Nul", "Aux", "Prn", "Com1", "Lpt9", "CON"})
    @DisplayName("refuses an entity that is a Windows device name, whatever its case")
    void refusesDeviceEntity(String entity) {
        assertThatThrownBy(() -> request("com.example", "demo", null, null, entity))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Windows device");
    }

    @ParameterizedTest
    @ValueSource(strings = {"java", "java.demo", "java.lang"})
    @DisplayName("refuses a package that starts with the segment java")
    void refusesJavaPackage(String pkg) {
        assertThatThrownBy(() -> request("com.example", "demo", pkg, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'java'");
    }

    @Test
    @DisplayName("refuses a groupId that derives a package under java, and accepts a package that only begins with the letters")
    void javaGroupId() {
        assertThatThrownBy(() -> request("java", "demo", null, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'java'");
        assertThat(request("com.example", "demo", "javax.demo", null, null).packageName()).isEqualTo("javax.demo");
        assertThat(request("com.example", "demo", "javafx.demo", null, null).packageName()).isEqualTo("javafx.demo");
    }

    @ParameterizedTest
    @ValueSource(strings = {"com.con.x", "a.NUL", "com1.demo", "LPT3"})
    @DisplayName("refuses a package with a Windows device name as a segment, whatever its case")
    void refusesDevicePackage(String pkg) {
        assertThatThrownBy(() -> request("com.example", "demo", pkg, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Windows device");
    }

    @ParameterizedTest
    @ValueSource(strings = {"con", "NUL", "COM1", "Aux.txt", "lpt1"})
    @DisplayName("refuses an artifactId or groupId that is a Windows device name, whatever its case")
    void refusesDeviceMavenId(String value) {
        assertThatThrownBy(() -> request("com.example", value, "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("artifactId");
        assertThatThrownBy(() -> request(value, "demo", "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("groupId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"console", "com10", "nulls", "my-con"})
    @DisplayName("accepts an artifactId that only contains a device name")
    void acceptsNearDeviceName(String value) {
        assertThat(request("com.example", value, "com.example", null, null).artifactId()).isEqualTo(value);
    }

    @ParameterizedTest
    @ValueSource(strings = {"--version", "-rf", "_app", ".hidden"})
    @DisplayName("refuses an artifactId that does not start with a letter or a digit")
    void refusesArtifactIdStart(String value) {
        assertThatThrownBy(() -> request("com.example", value, "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("artifactId");
    }

    @ParameterizedTest
    @ValueSource(strings = {"demo.", "a..", "a.b."})
    @DisplayName("refuses an artifactId that ends in a dot")
    void refusesArtifactIdTrailingDot(String value) {
        assertThatThrownBy(() -> request("com.example", value, "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("artifactId")
                .hasMessageContaining("dot");
        assertThat(request("com.example", "a.b", "com.example", null, null).artifactId()).isEqualTo("a.b");
    }

    @ParameterizedTest
    @ValueSource(strings = {"com.$x", "com.a$b", "$"})
    @DisplayName("refuses a package that holds a dollar sign")
    void refusesDollarPackage(String pkg) {
        assertThatThrownBy(() -> request("com.example", "demo", pkg, null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'$'");
    }

    @Test
    @DisplayName("bounds the artifactId so its npm name stays within 214 characters")
    void boundsArtifactId() {
        int max = ProjectScaffoldRequest.MAX_ARTIFACT_ID_LENGTH;
        assertThat(request("com.example", "a".repeat(max), "com.example", null, null).artifactId()).hasSize(max);
        assertThatThrownBy(() -> request("com.example", "a".repeat(max + 1), "com.example", null, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("artifactId");
        assertThat(max + "-frontend".length()).isLessThanOrEqualTo(214);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\uFFFEb", "a\uFFFFb", "a\u2028b", "a\u2029b", "a\u202Eb", "a\u2066b", "a\uD800b", "a\u0000b"})
    @DisplayName("refuses a name with a character XML 1.0 forbids, a line separator or a bidirectional override")
    void refusesNameCharacters(String name) {
        assertThatThrownBy(() -> request("com.example", "demo", null, name, null))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("name");
    }

    @Test
    @DisplayName("accepts a name with non-ASCII letters and a supplementary character")
    void acceptsUnicodeName() {
        assertThat(request("com.example", "demo", null, "Zażółć \uD83D\uDE00", null).name()).isEqualTo("Zażółć \uD83D\uDE00");
    }

    @Test
    @DisplayName("finds topologies and databases by their exact command-line value")
    void cliValues() {
        for (ProjectTopology topology : SERVICE_TOPOLOGIES) {
            assertThat(ProjectTopology.fromCliValue(topology.cliValue())).contains(topology);
        }
        for (DatabaseType database : DatabaseType.values()) {
            assertThat(DatabaseType.fromCliValue(database.cliValue())).contains(database);
        }
        assertThat(ProjectTopology.fromCliValue("E2E")).isEmpty();
        assertThat(DatabaseType.fromCliValue("H2")).isEmpty();
        assertThat(ProjectTopology.fromCliValue("frontend-only")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/abs", "a//b", "a/../b", "./a", "a\\b", "a/", ""})
    @DisplayName("refuses a file path that is absolute or has an empty, '.' or '..' segment")
    void refusesPath(String path) {
        assertThatThrownBy(() -> ScaffoldFile.text(path, "x")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a file keeps a copy of its bytes, compares by content and describes itself without it")
    void scaffoldFile() {
        byte[] bytes = {1, 2};
        ScaffoldFile file = new ScaffoldFile("a/b", bytes, false);
        bytes[0] = 9;
        file.content()[1] = 9;
        assertThat(file.content()).containsExactly(1, 2);
        assertThat(file).isEqualTo(new ScaffoldFile("a/b", new byte[] {1, 2}, false))
                .hasSameHashCodeAs(new ScaffoldFile("a/b", new byte[] {1, 2}, false))
                .isNotEqualTo(new ScaffoldFile("a/b", new byte[] {1, 2}, true))
                .isNotEqualTo(new ScaffoldFile("a/c", new byte[] {1, 2}, false))
                .isNotEqualTo("a/b");
        assertThat(file).hasToString("ScaffoldFile[path=a/b, size=2, executable=false]");
        assertThat(ScaffoldFile.script("run.sh", "x").executable()).isTrue();
    }

    @Test
    @DisplayName("a tree refuses two files at one path, and finds a file by path")
    void projectTree() {
        ScaffoldFile a = ScaffoldFile.text("a", "1");
        List<ScaffoldFile> twice = List.of(a, ScaffoldFile.text("a", "2"));
        assertThatThrownBy(() -> new ProjectTree(twice))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("a");
        ProjectTree tree = new ProjectTree(List.of(a));
        assertThat(tree.find("a")).contains(a);
        assertThat(tree.find("b")).isEmpty();
        assertThat(tree.paths()).containsExactly("a");
    }

    private static ProjectScaffoldRequest workspace(String root, String... services) {
        return new ProjectScaffoldRequest("com.example", root, null, null, ProjectTopology.WORKSPACE,
                DatabaseType.POSTGRESQL, null, List.of(services), List.of(), null, false);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "billing", "order-svc", "a-b-c", "x9", "shop2-api", "migrate", "kafkas", "pgsql",
        "a123456789012345678901234567890123456789012345678901234567890"})
    @DisplayName("accepts a service name of the pattern, of at most 63 characters, that is not reserved")
    void acceptsServiceNames(String name) {
        ProjectScaffoldRequest.requireServiceName(name);
        assertThat(workspace("suite", name).services()).containsExactly(name);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Shop            | must match [a-z][a-z0-9]*(-[a-z0-9]+)*",
        "a_b             | must match [a-z][a-z0-9]*(-[a-z0-9]+)*",
        "a--b            | must match [a-z][a-z0-9]*(-[a-z0-9]+)*",
        "-a              | must match [a-z][a-z0-9]*(-[a-z0-9]+)*",
        "9a              | must match [a-z][a-z0-9]*(-[a-z0-9]+)*",
        "a.b             | must match [a-z][a-z0-9]*(-[a-z0-9]+)*",
        "postgres        | must not be one of [postgres, db-init, frontend, kafka]",
        "db-init         | must not be one of [postgres, db-init, frontend, kafka]",
        "frontend        | must not be one of [postgres, db-init, frontend, kafka]",
        "kafka           | must not be one of [postgres, db-init, frontend, kafka]",
        "migrate-orders  | must not start with 'migrate-'",
        "migrate-        | must match",
        "new             | Java peer segment that is not a keyword or a literal",
        "class           | Java peer segment that is not a keyword or a literal",
        "true            | Java peer segment that is not a keyword or a literal",
        "null            | Java peer segment that is not a keyword or a literal",
        "n-ew            | Java peer segment that is not a keyword or a literal"
    })
    @DisplayName("refuses a service name that breaks a rule of obligation 3, naming the rule")
    void refusesServiceNames(String name, String message) {
        assertThatThrownBy(() -> ProjectScaffoldRequest.requireServiceName(name))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);
        assertThatThrownBy(() -> workspace("suite", name)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("refuses a service name of 64 characters, which PostgreSQL would cut")
    void refusesLongServiceName() {
        String name = "a".repeat(64);
        assertThatThrownBy(() -> ProjectScaffoldRequest.requireServiceName(name))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("at most 63 characters");
    }

    @Test
    @DisplayName("refuses a service whose database and role name PostgreSQL reserves")
    void refusesReservedServiceDatabase() {
        for (String name : List.of("pg-tools", "template0", "template1", "none")) {
            assertThatThrownBy(() -> workspace("suite", name)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("which PostgreSQL reserves");
        }
    }

    @Test
    @DisplayName("refuses two services with the same artifactId, package or Java peer segment")
    void refusesCollidingServices() {
        assertThatThrownBy(() -> workspace("suite", "a", "b", "a")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same artifactId 'a'");
        assertThatThrownBy(() -> workspace("suite", "order-svc", "ordersvc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("same Java peer segment 'ordersvc'");
        assertThat(ProjectScaffoldRequest.javaPeerSegment("Order-Svc")).isEqualTo("ordersvc");
    }

    @Test
    @DisplayName("a workspace takes any root artifactId, at least one service, and none of --package or --consumes")
    void workspaceRequest() {
        List<String> one = List.of("a");
        List<String> none = List.of();
        assertThat(workspace("Shop.Suite", "a").artifactId()).isEqualTo("Shop.Suite");
        assertThatThrownBy(() -> workspace("suite")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one service");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "suite", "com.example.x", null,
                ProjectTopology.WORKSPACE, DatabaseType.H2, null, one, none, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("package is not accepted");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "suite", null, null,
                ProjectTopology.WORKSPACE, DatabaseType.H2, null, one, one, null, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("no service to consume");
        assertThatThrownBy(() -> workspace("a", "a")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("artifactId of the workspace root");
    }

    @Test
    @DisplayName("the frontend service is one of the services")
    void frontendIsOneOfTheServices() {
        List<String> one = List.of("a");
        List<String> none = List.of();
        assertThat(new ProjectScaffoldRequest("com.example", "suite", null, null, ProjectTopology.WORKSPACE,
                DatabaseType.H2, null, List.of("a", "b"), List.of(), "b", false).frontendService()).isEqualTo("b");
        assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "suite", null, null,
                ProjectTopology.WORKSPACE, DatabaseType.H2, null, one, none, "z", false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not one of the services");
    }

    @Test
    @DisplayName("services, peers and a frontend service belong to the workspace topology alone")
    void singleServiceTopologiesTakeNoServices() {
        List<String> one = List.of("a");
        List<String> none = List.of();
        for (ProjectTopology topology : SERVICE_TOPOLOGIES) {
            assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null, topology,
                    DatabaseType.H2, null, one, none, null, false))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("belong to a workspace");
            assertThatThrownBy(() -> new ProjectScaffoldRequest("com.example", "shop", null, null, topology,
                    DatabaseType.H2, null, none, none, "shop", false))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("belong to a workspace");
        }
    }

    @Test
    @DisplayName("a service to add is validated with the rules of a new workspace's services")
    void serviceAddition() {
        List<String> none = List.of();
        List<String> twice = List.of("b", "b");
        ServiceAddition addition = new ServiceAddition("order-svc", null, null, null, List.of("a", "b"), true, false);
        assertThat(addition.entityName()).isEqualTo("Item");
        assertThat(addition.name()).isEqualTo("order-svc");
        assertThat(addition.packageName()).isNull();
        assertThatThrownBy(() -> new ServiceAddition("Order", null, null, null, none, false, false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ServiceAddition("a", "com.example.class", null, null, none, false, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("package");
        assertThatThrownBy(() -> new ServiceAddition("a", null, null, "item", none, false, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("entity must be");
        assertThatThrownBy(() -> new ServiceAddition("a", null, null, null, twice, false, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("consumed once");
        assertThatThrownBy(() -> new ServiceAddition("pg-x", null, null, null, none, false, false))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("which PostgreSQL reserves");
    }
}
