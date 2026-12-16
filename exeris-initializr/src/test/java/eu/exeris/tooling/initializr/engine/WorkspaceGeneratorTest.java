package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.engine.Workspace.WorkspaceService;
import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ProjectTree;
import eu.exeris.tooling.initializr.model.ScaffoldFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceGeneratorTest {

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");

    private static final Images IMAGES = new Images(
            "postgres:16-alpine@sha256:" + "a".repeat(64),
            "flyway/flyway:11.19.1@sha256:" + "b".repeat(64),
            "eclipse-temurin:25-jre-noble@sha256:" + "c".repeat(64),
            "node:24-alpine@sha256:" + "d".repeat(64),
            "nginx:1.28-alpine@sha256:" + "e".repeat(64));

    static ProjectTree workspace(DatabaseType database, String frontend, boolean integrationTests,
                                 String... services) {
        return ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "shop", null, "Shop & Co",
                ProjectTopology.WORKSPACE, database, "OrderLine", List.of(services), List.of(), frontend,
                integrationTests), VERSIONS, IMAGES);
    }

    private static String text(ProjectTree tree, String path) {
        return tree.find(path).map(ScaffoldFile::contentAsString)
                .orElseThrow(() -> new AssertionError("no " + path + " in " + tree.paths()));
    }

    @Test
    @DisplayName("a PostgreSQL workspace of two services writes the root, a directory per service and the descriptor")
    void postgresqlFiles() {
        ProjectTree tree = workspace(DatabaseType.POSTGRESQL, null, false, "billing", "order-svc");
        assertThat(tree.paths()).containsExactly(
                ".gitignore",
                ".gitattributes",
                "README.md",
                "first-build.sh",
                "pom.xml",
                "docker-compose.yml",
                "compose/databases.sql",
                "billing/pom.xml",
                "billing/README.md",
                "billing/src/main/java/com/example/billing/domain/OrderLine.java",
                "billing/Dockerfile",
                "billing/.dockerignore",
                "order-svc/pom.xml",
                "order-svc/README.md",
                "order-svc/src/main/java/com/example/order/svc/domain/OrderLine.java",
                "order-svc/Dockerfile",
                "order-svc/.dockerignore",
                "exeris-workspace.json");
        assertThat(tree.find("first-build.sh")).get().extracting(ScaffoldFile::executable).isEqualTo(true);
    }

    @Test
    @DisplayName("an H2 workspace writes no compose file, no database script and no Dockerfile")
    void h2Files() {
        ProjectTree tree = workspace(DatabaseType.H2, null, false, "a", "b");
        assertThat(tree.paths()).containsExactly(".gitignore", ".gitattributes", "README.md", "first-build.sh",
                "pom.xml", "a/pom.xml", "a/README.md", "a/src/main/java/com/example/a/domain/OrderLine.java",
                "b/pom.xml", "b/README.md", "b/src/main/java/com/example/b/domain/OrderLine.java",
                "exeris-workspace.json");
        assertThat(text(tree, "a/README.md")).contains("H2 builds the service").doesNotContain("docker compose up");
        assertThat(text(tree, "exeris-workspace.json")).contains("\"database\": \"h2\"")
                .doesNotContain("docker-compose.yml", "databases.sql");
    }

    @Test
    @DisplayName("the root POM aggregates the services in request order, is their parent and manages the versions")
    void rootPom() {
        String pom = text(workspace(DatabaseType.POSTGRESQL, null, false, "order-svc", "billing"), "pom.xml");
        assertThat(pom)
                .contains("<packaging>pom</packaging>", "<description>Shop &amp; Co</description>",
                        "<exeris.tests>true</exeris.tests>")
                .contains("""
                        <artifactId>exeris-app-parent</artifactId>
                                <version>9.8.7</version>""")
                .contains("""
                        <groupId>com.example</groupId>
                            <artifactId>shop</artifactId>
                            <version>0.1.0-SNAPSHOT</version>""")
                .contains("""
                        <modules>
                                <module>order-svc</module>
                                <module>billing</module>
                            </modules>""")
                .contains("""
                        <groupId>org.postgresql</groupId>
                                        <artifactId>postgresql</artifactId>
                                        <version>42.7.14</version>""")
                .contains("<version>5.11.4</version>", "<version>3.27.7</version>")
                .doesNotContain("{{");
    }

    @Test
    @DisplayName("a service POM has the root as its parent, its main class and jar name, and no versions")
    void servicePom() {
        ProjectTree tree = workspace(DatabaseType.POSTGRESQL, null, false, "billing", "order-svc");
        String pom = text(tree, "order-svc/pom.xml");
        assertThat(pom)
                .contains("""
                        <parent>
                                <groupId>com.example</groupId>
                                <artifactId>shop</artifactId>
                                <version>0.1.0-SNAPSHOT</version>
                            </parent>""")
                .contains("<artifactId>order-svc</artifactId>", "<finalName>order-svc</finalName>",
                        "<exeris.mainClass>com.example.order.svc.Application</exeris.mainClass>")
                .contains("<artifactId>exeris-app-starter</artifactId>")
                .doesNotContain("<version>9.8.7</version>", "<version>42.7.14</version>", "<version>5.11.4</version>",
                        "exeris.integrationTests", "exeris-codegen-maven-plugin", "com.h2database");
        assertThat(text(tree, "billing/pom.xml")).contains("<finalName>billing</finalName>");
    }

    @Test
    @DisplayName("--integration-tests sets the property and adds H2 at test scope in every service, on PostgreSQL only")
    void integrationTests() {
        ProjectTree postgres = workspace(DatabaseType.POSTGRESQL, null, true, "a", "b");
        for (String service : List.of("a", "b")) {
            assertThat(text(postgres, service + "/pom.xml"))
                    .contains("<exeris.integrationTests>true</exeris.integrationTests>", "<artifactId>h2</artifactId>");
        }
        String h2 = text(workspace(DatabaseType.H2, null, true, "a"), "a/pom.xml");
        assertThat(h2).contains("<exeris.integrationTests>true</exeris.integrationTests>");
        assertThat(h2.split("<artifactId>h2</artifactId>", -1)).hasSize(2);
    }

    @Test
    @DisplayName("the shared files the ownership check hashes, and the descriptor, are pinned to LF")
    void sharedFilesArePinnedToLf() {
        assertThat(text(workspace(DatabaseType.POSTGRESQL, null, false, "a", "b"), ".gitattributes"))
                .contains("/pom.xml text eol=lf\n", "/docker-compose.yml text eol=lf\n",
                        "/compose/databases.sql text eol=lf\n", "/exeris-workspace.json text eol=lf\n");
    }

    @Test
    @DisplayName("every service gets an entity under its own package, and the workspace root keeps the same pattern")
    void entities() {
        ProjectTree tree = workspace(DatabaseType.H2, null, false, "a", "order-svc");
        assertThat(text(tree, "order-svc/src/main/java/com/example/order/svc/domain/OrderLine.java"))
                .contains("package com.example.order.svc.domain;", "class OrderLine");
        assertThat(text(tree, ".gitattributes")).contains("**/src/main/generated/** text eol=lf\n",
                "**/src/test/generated/** text eol=lf\n", "**/src/test/generated-it/** text eol=lf\n",
                "frontend/app/** text eol=lf\n");
    }

    @Test
    @DisplayName("the service that carries the frontend gets port 8443, the others the lowest free port from 8080")
    void ports() {
        assertThat(ports(workspace(DatabaseType.H2, null, false, "a", "b", "c"))).containsExactly(8080, 8081, 8082);
        assertThat(ports(workspace(DatabaseType.H2, "b", false, "a", "b", "c"))).containsExactly(8080, 8443, 8081);
        assertThat(ports(workspace(DatabaseType.H2, "a", false, "a", "b"))).containsExactly(8443, 8080);
    }

    @Test
    @DisplayName("a port is the lowest free one: a gap is filled and 8443 is skipped")
    void nextPort() {
        WorkspaceService a = new WorkspaceService("a", "p.a", 8080, List.of(), false);
        WorkspaceService c = new WorkspaceService("c", "p.c", 8082, List.of(), false);
        assertThat(Workspace.nextPort(List.of(a, c), false)).isEqualTo(8081);
        assertThat(Workspace.nextPort(List.of(a), true)).isEqualTo(8443);
        List<WorkspaceService> many = new java.util.ArrayList<>();
        for (int port = 8080; port < 8443; port++) {
            many.add(new WorkspaceService("s" + port, "p.s" + port, port, List.of(), false));
        }
        assertThat(Workspace.nextPort(many, false)).isEqualTo(8444);
    }

    private static List<Integer> ports(ProjectTree tree) {
        return Workspace.fromJson(text(tree, "exeris-workspace.json")).services().stream()
                .map(WorkspaceService::port).toList();
    }

    @Test
    @DisplayName("--frontend writes frontend/ with the generate script reading the service's metadata")
    void frontend() {
        ProjectTree tree = workspace(DatabaseType.POSTGRESQL, "order-svc", false, "billing", "order-svc");
        assertThat(tree.paths()).contains("frontend/package.json", "frontend/Dockerfile", "frontend/nginx.conf",
                "frontend/.dockerignore").doesNotContain("frontend/exeris-codegen.json");
        assertThat(text(tree, "frontend/package.json"))
                .contains("\"generate\": \"exeris-gen generate --input ../order-svc/target/classes/exeris-metadata "
                        + "--output app --app-name shop\"", "\"@exeris/codegen-ts\": \"9.8.7\"");
        assertThat(text(tree, "frontend/nginx.conf")).contains("proxy_pass http://order-svc:8443;");
        String compose = text(tree, "docker-compose.yml");
        assertThat(compose).contains("  frontend:\n    build: \"./frontend\"\n    depends_on:\n      \"order-svc\":");
        assertThat(compose.indexOf("\"order-svc\":", compose.indexOf("\"billing\":")))
                .isLessThan(compose.indexOf("  frontend:"));
    }

    @Test
    @DisplayName("an H2 workspace with a frontend writes the npm project and no image files")
    void frontendOnH2() {
        ProjectTree tree = workspace(DatabaseType.H2, "a", false, "a");
        assertThat(tree.paths()).contains("frontend/package.json")
                .doesNotContain("frontend/Dockerfile", "frontend/nginx.conf");
    }

    @Test
    @DisplayName("the compose file and the database script list the services by artifactId, whatever the request order")
    void composeInArtifactIdOrder() {
        ProjectTree tree = workspace(DatabaseType.POSTGRESQL, null, false, "order-svc", "billing");
        String compose = text(tree, "docker-compose.yml");
        assertThat(compose).startsWith("# One PostgreSQL server").contains("name: \"shop\"");
        List<String> order = List.of("  postgres:", "  db-init:", "  \"migrate-billing\":", "  \"billing\":",
                "  \"migrate-order-svc\":", "  \"order-svc\":", "volumes:");
        int last = -1;
        for (String key : order) {
            int at = compose.indexOf("\n" + key + "\n");
            assertThat(at).as(key).isGreaterThan(last);
            last = at;
        }
        assertThat(compose).contains("\"8080:8080\"", "\"8081:8081\"", "EXERIS_HTTP_PORT: \"8081\"",
                "-url=jdbc:postgresql://postgres:5432/order_svc");
        String script = text(tree, "compose/databases.sql");
        assertThat(script.indexOf("rolname = 'billing'")).isPositive()
                .isLessThan(script.indexOf("rolname = 'order_svc'"));
    }

    @Test
    @DisplayName("the descriptor holds the services, ports, versions and images, and the hash of each shared file")
    void descriptor() {
        ProjectTree tree = workspace(DatabaseType.POSTGRESQL, "billing", false, "billing", "order-svc");
        Workspace workspace = Workspace.fromJson(text(tree, "exeris-workspace.json"));
        assertThat(workspace.groupId()).isEqualTo("com.example");
        assertThat(workspace.artifactId()).isEqualTo("shop");
        assertThat(workspace.database()).isEqualTo(DatabaseType.POSTGRESQL);
        assertThat(workspace.versions()).isEqualTo(VERSIONS);
        assertThat(workspace.images()).isEqualTo(IMAGES);
        assertThat(workspace.services()).containsExactly(
                new WorkspaceService("billing", "com.example.billing", 8443, List.of(), true),
                new WorkspaceService("order-svc", "com.example.order.svc", 8080, List.of(), false));
        assertThat(workspace.owned()).containsOnlyKeys("pom.xml", "docker-compose.yml", "compose/databases.sql")
                .containsEntry("pom.xml", Workspace.sha256(text(tree, "pom.xml")))
                .containsEntry("docker-compose.yml", Workspace.sha256(text(tree, "docker-compose.yml")))
                .containsEntry("compose/databases.sql", Workspace.sha256(text(tree, "compose/databases.sql")));
        assertThat(text(tree, "exeris-workspace.json")).endsWith("}\n").doesNotContain("\r");
        assertThat(workspace.toJson()).isEqualTo(text(tree, "exeris-workspace.json"));
    }

    @Test
    @DisplayName("the same request writes the same paths and bytes")
    void deterministic() {
        assertThat(workspace(DatabaseType.POSTGRESQL, "a", true, "a", "b"))
                .isEqualTo(workspace(DatabaseType.POSTGRESQL, "a", true, "a", "b"));
    }

    @Test
    @DisplayName("the root README names no service and no port, because adding a service never rewrites it")
    void rootReadmeNamesNothing() {
        String one = text(workspace(DatabaseType.POSTGRESQL, null, false, "billing"), "README.md");
        String two = text(workspace(DatabaseType.POSTGRESQL, "order-svc", false, "billing", "order-svc"), "README.md");
        assertThat(two).isEqualTo(one).doesNotContain("billing", "order-svc", "5432", "8080", "8443", "{{")
                .contains("mvn -pl <service> -am verify", "mvn compile", "-pl <service>", "exeris-workspace.json",
                        "--add-to=.", "EXT-INIT-5101");
    }

    @Test
    @DisplayName("a service README names its port, the server's port, the lines to change and the peer rule")
    void serviceReadme() {
        String readme = text(workspace(DatabaseType.POSTGRESQL, null, false, "billing", "order-svc"),
                "order-svc/README.md");
        assertThat(readme).contains("# order-svc", "com.example.order.svc.domain.OrderLine",
                "docker compose run --rm migrate-order-svc", "-jar order-svc/target/order-svc.jar",
                "exeris.http.port` | `8081`", "jdbc:postgresql://localhost:5432/order_svc",
                "host port 8081 and the PostgreSQL server publishes 5432", "`ports:` under `order-svc` and `postgres`",
                "Maven refuses a reactor with a cycle", "mvn -pl order-svc -am verify")
                .doesNotContain("{{", "## Peers");
    }
}
