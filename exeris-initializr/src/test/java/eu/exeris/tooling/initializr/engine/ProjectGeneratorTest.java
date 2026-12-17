package eu.exeris.tooling.initializr.engine;

import eu.exeris.tooling.initializr.model.DatabaseType;
import eu.exeris.tooling.initializr.model.ProjectScaffoldRequest;
import eu.exeris.tooling.initializr.model.ProjectTopology;
import eu.exeris.tooling.initializr.model.ProjectTree;
import eu.exeris.tooling.initializr.model.ScaffoldFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectGeneratorTest {

    private static final ScaffoldVersions VERSIONS = new ScaffoldVersions("9.8.7", "2.3.232", "42.7.14", "5.11.4",
            "3.27.7");

    private static ProjectTree generate(ProjectTopology topology, DatabaseType database) {
        return ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "order-service", null,
                "Orders & Co", topology, database, "OrderLine"), VERSIONS);
    }

    private static String text(ProjectTree tree, String path) {
        return tree.find(path).map(ScaffoldFile::contentAsString)
                .orElseThrow(() -> new AssertionError("no " + path + " in " + tree.paths()));
    }

    @Test
    @DisplayName("backend-only writes a Maven project with one entity and the two-pass build script")
    void backendOnlyFiles() {
        ProjectTree tree = generate(ProjectTopology.BACKEND_ONLY, DatabaseType.H2);
        assertThat(tree.paths()).containsExactly(
                ".gitignore",
                ".gitattributes",
                "README.md",
                "pom.xml",
                "first-build.sh",
                "src/main/java/com/example/order/service/domain/OrderLine.java");
        assertThat(tree.find("first-build.sh")).get().extracting(ScaffoldFile::executable).isEqualTo(true);
    }

    @Test
    @DisplayName(".gitattributes pins every tree the generators write to LF line endings")
    void gitattributesPinGeneratedTreesToLf() {
        assertThat(text(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.H2), ".gitattributes"))
                .contains("src/main/generated/** text eol=lf\n", "src/test/generated/** text eol=lf\n")
                .doesNotContain("backend/", "frontend/", "{{");
        assertThat(text(generate(ProjectTopology.E2E, DatabaseType.POSTGRESQL), ".gitattributes"))
                .contains("backend/src/main/generated/** text eol=lf\n",
                        "backend/src/test/generated/** text eol=lf\n", "frontend/app/** text eol=lf\n")
                .doesNotContain("{{");
    }

    @Test
    @DisplayName("the backend POM is the parent, the starter, a JDBC driver and the generated tests' libraries")
    void backendPom() {
        String pom = text(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.H2), "pom.xml");
        assertThat(pom)
                .contains("""
                        <artifactId>exeris-app-parent</artifactId>
                                <version>9.8.7</version>""")
                .contains("""
                        <groupId>com.example</groupId>
                            <artifactId>order-service</artifactId>""")
                .contains("<description>Orders &amp; Co</description>")
                .contains("""
                        <artifactId>exeris-app-starter</artifactId>
                                    <type>pom</type>""")
                .contains("""
                        <groupId>com.h2database</groupId>
                                    <artifactId>h2</artifactId>
                                    <version>2.3.232</version>
                                    <scope>runtime</scope>""")
                .contains("""
                        <artifactId>junit-jupiter</artifactId>
                                    <version>5.11.4</version>""")
                .contains("""
                        <artifactId>assertj-core</artifactId>
                                    <version>3.27.7</version>""")
                .contains("<exeris.tests>true</exeris.tests>")
                .contains("<url/>", "<license/>", "<developer/>", "<developerConnection/>");
        assertThat(pom.split("<dependency>", -1)).hasSize(5);
        assertThat(pom).doesNotContain("exeris-caps", "<plugin>", "SNAPSHOT</version>\n        <relativePath/>");
    }

    @Test
    @DisplayName("PostgreSQL declares its driver, and the README gives the keys the backend connects with")
    void postgresql() {
        ProjectTree tree = generate(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL);
        assertThat(text(tree, "pom.xml")).contains("""
                <groupId>org.postgresql</groupId>
                            <artifactId>postgresql</artifactId>
                            <version>42.7.14</version>""");
        assertThat(text(tree, "README.md")).contains(
                "| `exeris.http.port` | `8080` |",
                "| `exeris.persistence.jdbcUrl` | `jdbc:postgresql://localhost:5432/order_service` |",
                "| `exeris.persistence.username` | `order_service` |",
                "| `exeris.persistence.password` | `order_service` |",
                "| `exeris.persistence.runMigrations` | `true` |",
                """
                docker compose run --rm migrate-order-service
                java -Dexeris.http.port=8080 \\
                    -Dexeris.persistence.jdbcUrl=jdbc:postgresql://localhost:5432/order_service \\
                    -Dexeris.persistence.username=order_service -Dexeris.persistence.password=order_service \\
                    -Dexeris.persistence.runMigrations=true -Dexeris.flow.persistenceEnabled=true \\
                    -jar target/order-service.jar""")
                .doesNotContain("H2 builds", "psql -q", "build-classpath", "-cp ", "\n\n\n", "{{");
    }

    @Test
    @DisplayName("PostgreSQL adds the compose file, the database script and the backend's Dockerfile")
    void postgresqlFiles() {
        assertThat(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL).paths()).containsExactly(
                ".gitignore",
                ".gitattributes",
                "README.md",
                "pom.xml",
                "first-build.sh",
                "src/main/java/com/example/order/service/domain/OrderLine.java",
                "Dockerfile",
                ".dockerignore",
                "docker-compose.yml",
                "compose/databases.sql");
    }

    @Test
    @DisplayName("every image the compose file and the Dockerfiles name is the bundled one, by digest")
    void imagesAreTheBundledOnes() {
        Images images = Images.bundled();
        ProjectTree tree = generate(ProjectTopology.E2E, DatabaseType.POSTGRESQL);
        assertThat(text(tree, "docker-compose.yml")).contains("image: " + images.postgres() + "\n",
                "image: " + images.flyway() + "\n");
        assertThat(text(tree, "backend/Dockerfile")).contains("FROM " + images.javaRuntime() + "\n");
        assertThat(text(tree, "frontend/Dockerfile")).contains("FROM " + images.node() + " AS build\n",
                "FROM " + images.nginx() + "\n");
        assertThat(tree.files()).filteredOn(f -> f.path().endsWith("Dockerfile") || f.path().endsWith(".yml"))
                .allSatisfy(f -> f.contentAsString().lines()
                        .filter(line -> line.startsWith("FROM ") || line.trim().startsWith("image:"))
                        .forEach(line -> assertThat(line).contains("@sha256:")));
    }

    @Test
    @DisplayName("the entity is an @ExerisDomain in <package>.domain, served at its kebab-case plural")
    void entity() {
        String entity = text(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.H2),
                "src/main/java/com/example/order/service/domain/OrderLine.java");
        assertThat(entity)
                .startsWith("package com.example.order.service.domain;\n")
                .contains("@ExerisDomain(module = \"order-lines\", path = \"/order-lines\")")
                .contains("public class OrderLine {")
                .contains("private UUID id;")
                .doesNotContain("@CapabilityModule", "@View", "@UI");
    }

    @Test
    @DisplayName("the build script runs the two passes the starter's fixture runs, without clean")
    void firstBuildScript() {
        String script = text(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.H2), "first-build.sh");
        assertThat(script).startsWith("#!/bin/sh\n")
                .contains("""

                mvn -Dexeris.codegen.skip=true compile "$@"
                mvn verify "$@"
                """)
                .doesNotContain("mvn clean");
    }

    @Test
    @DisplayName("a YAML word as artifactId is a quoted string in docker-compose.yml, and the README title is escaped")
    void yamlWordAndMarkup() {
        ProjectTree tree = ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "null", null,
                "<script>x</script> & y", ProjectTopology.E2E, DatabaseType.POSTGRESQL, null), VERSIONS);
        assertThat(text(tree, "docker-compose.yml")).contains("  \"null\":\n    build: \"./backend\"",
                "  \"migrate-null\":\n", "      \"null\":\n        condition: service_started",
                "EXERIS_PERSISTENCE_USERNAME: \"null\"");
        assertThat(text(tree, "README.md")).startsWith("# &lt;script&gt;x&lt;/script&gt; &amp; y\n");
    }

    @Test
    @DisplayName("the README documents the two passes, and that H2 builds and tests but runs no migration")
    void readmeH2() {
        String readme = text(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.H2), "README.md");
        assertThat(readme)
                .startsWith("# Orders &amp; Co\n")
                .contains("sh first-build.sh", "mvn -Dexeris.codegen.skip=true compile", "then `mvn verify`")
                .contains("the H2 JDBC driver", "H2 builds the project and runs its generated tests",
                        "--database=postgresql", "com.example.order.service.Application")
                .doesNotContain("exeris.datasource", "exeris.application", "| System property |", "{{", "}}",
                        "\n\n\n");
    }

    @Test
    @DisplayName("e2e writes the backend under backend/ and, under frontend/, only what runs exeris-gen")
    void e2eFiles() {
        ProjectTree tree = generate(ProjectTopology.E2E, DatabaseType.POSTGRESQL);
        assertThat(tree.paths()).containsExactly(
                ".gitignore",
                ".gitattributes",
                "README.md",
                "backend/pom.xml",
                "backend/first-build.sh",
                "backend/src/main/java/com/example/order/service/domain/OrderLine.java",
                "backend/Dockerfile",
                "backend/.dockerignore",
                "frontend/package.json",
                "frontend/Dockerfile",
                "frontend/nginx.conf",
                "frontend/.dockerignore",
                "docker-compose.yml",
                "compose/databases.sql");
    }

    @Test
    @DisplayName("the e2e frontend runs the TypeScript emitter on the backend build's metadata, into app/")
    void e2eFrontend() {
        ProjectTree tree = generate(ProjectTopology.E2E, DatabaseType.POSTGRESQL);
        String packageJson = text(tree, "frontend/package.json");
        assertThat(packageJson)
                .contains("\"name\": \"order-service-frontend\"")
                .contains("\"generate\": \"exeris-gen generate --input ../backend/target/classes/exeris-metadata"
                        + " --output app --app-name order-service\"")
                .contains("\"@exeris/codegen-ts\": \"9.8.7\"")
                .doesNotContain("@angular", "vite", "\"start\"");
        // exeris-gen writes its own package.json, angular.json and src/ into app/; nothing here may
        // sit at a path it writes.
        assertThat(tree.paths()).noneMatch(path -> path.startsWith("frontend/app/") || path.startsWith("frontend/src/"));
        assertThat(text(tree, "README.md")).contains("""
                cd backend
                sh first-build.sh""", "npm run generate",
                "| `exeris.http.port` | `8443` |", "`localhost:8443`", "npm install <path>/exeris-codegen-ts",
                """
                (cd backend && sh first-build.sh)
                (cd frontend && npm install && npm run generate)
                docker compose up --build""",
                """
                docker compose run --rm migrate-order-service
                cd backend
                java -Dexeris.http.port=8443""",
                "| `frontend` | nginx: serves the Angular application, and proxies an API request to "
                        + "`order-service` | 8000 |")
                .doesNotContain("\n\n\n", "{{");
    }

    private static final Images IMAGES = new Images(
            "postgres:16-alpine@sha256:" + "a".repeat(64),
            "flyway/flyway:11.19.1@sha256:" + "b".repeat(64),
            "eclipse-temurin:25-jre-noble@sha256:" + "c".repeat(64),
            "node:24-alpine@sha256:" + "d".repeat(64),
            "nginx:1.28-alpine@sha256:" + "e".repeat(64));

    private static ProjectTree generateWithImages(ProjectTopology topology, boolean integrationTests,
                                                  DatabaseType database) {
        return ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "order-service", null,
                "Orders", topology, database, "OrderLine", List.of(), List.of(), null, integrationTests), VERSIONS,
                IMAGES);
    }

    @Test
    @DisplayName("the backend-only compose file: the server, the database script, then Flyway and the backend")
    void backendOnlyCompose() {
        assertThat(text(generateWithImages(ProjectTopology.BACKEND_ONLY, false, DatabaseType.POSTGRESQL),
                "docker-compose.yml")).isEqualTo("""
                # One PostgreSQL server, a database and a role for each service, and the services themselves.
                # db-init makes the databases on every start, and migrate-<service> applies a service's generated
                # migrations before the service starts. The passwords are literals for local development: set the
                # EXERIS_PERSISTENCE_* variables yourself in a deployment.
                name: "order-service"
                services:
                  postgres:
                    image: postgres:16-alpine@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
                    environment:
                      POSTGRES_PASSWORD: exeris
                    ports:
                      - "5432:5432"
                    volumes:
                      - pgdata:/var/lib/postgresql/data
                    healthcheck:
                      test: ["CMD", "pg_isready", "-U", "postgres", "-h", "127.0.0.1"]
                      interval: 2s
                      retries: 30
                  db-init:
                    image: postgres:16-alpine@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa
                    depends_on:
                      postgres:
                        condition: service_healthy
                    environment:
                      PGPASSWORD: exeris
                    volumes:
                      - ./compose/databases.sql:/databases.sql:ro
                    entrypoint: ["psql", "-v", "ON_ERROR_STOP=1", "-h", "postgres", "-U", "postgres", "-f", "/databases.sql"]
                    restart: "no"
                  "migrate-order-service":
                    image: flyway/flyway:11.19.1@sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
                    depends_on:
                      db-init:
                        condition: service_completed_successfully
                    volumes:
                      - "./src/main/generated/java/db/migration:/flyway/sql:ro"
                    command: ["-url=jdbc:postgresql://postgres:5432/order_service", "-user=order_service", "-password=order_service", "-locations=filesystem:/flyway/sql", "-outOfOrder=true", "migrate"]
                    restart: "no"
                  "order-service":
                    build: "."
                    depends_on:
                      "migrate-order-service":
                        condition: service_completed_successfully
                    environment:
                      EXERIS_HTTP_PORT: "8080"
                      EXERIS_PERSISTENCE_JDBCURL: "jdbc:postgresql://postgres:5432/order_service"
                      EXERIS_PERSISTENCE_USERNAME: "order_service"
                      EXERIS_PERSISTENCE_PASSWORD: "order_service"
                      EXERIS_PERSISTENCE_RUNMIGRATIONS: "true"
                      EXERIS_FLOW_PERSISTENCEENABLED: "true"
                    ports:
                      - "8080:8080"
                volumes:
                  pgdata:
                """);
    }

    @Test
    @DisplayName("the e2e compose file builds ./backend, and adds a frontend that waits for the backend to start")
    void e2eCompose() {
        String compose = text(generateWithImages(ProjectTopology.E2E, false, DatabaseType.POSTGRESQL),
                "docker-compose.yml");
        assertThat(compose).contains("""
                  "migrate-order-service":
                    image: flyway/flyway:11.19.1@sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb
                    depends_on:
                      db-init:
                        condition: service_completed_successfully
                    volumes:
                      - "./backend/src/main/generated/java/db/migration:/flyway/sql:ro"
                """, """
                  "order-service":
                    build: "./backend"
                """, """
                      EXERIS_HTTP_PORT: "8443"
                """, """
                    ports:
                      - "8443:8443"
                  frontend:
                    build: "./frontend"
                    depends_on:
                      "order-service":
                        condition: service_started
                    ports:
                      - "8000:80"
                volumes:
                  pgdata:
                """);
        assertThat(compose.indexOf("  postgres:")).isLessThan(compose.indexOf("  db-init:"));
        assertThat(compose.indexOf("  db-init:")).isLessThan(compose.indexOf("  \"migrate-order-service\":"));
        assertThat(compose.indexOf("  \"migrate-order-service\":")).isLessThan(compose.indexOf("  \"order-service\":"));
        assertThat(compose.indexOf("  \"order-service\":")).isLessThan(compose.indexOf("  frontend:"));
    }

    @Test
    @DisplayName("the database script makes a role and a database per service, quoted, safe to run again")
    void databasesScript() {
        ProjectTree tree = ProjectGenerator.generate(new ProjectScaffoldRequest("com.example", "order", null, null,
                ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL, null), VERSIONS);
        assertThat(text(tree, "compose/databases.sql")).endsWith("""

                SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD %L', 'order', 'order')
                WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'order') \\gexec

                SELECT format('CREATE DATABASE %I OWNER %I', 'order', 'order')
                WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'order') \\gexec

                REVOKE CONNECT ON DATABASE "order" FROM PUBLIC;
                """);
    }

    @Test
    @DisplayName("the backend image copies lib/ before the jar, runs as a numeric user and passes no JVM flag")
    void backendDockerfile() {
        ProjectTree backendOnly = generateWithImages(ProjectTopology.BACKEND_ONLY, false, DatabaseType.POSTGRESQL);
        assertThat(text(backendOnly, "Dockerfile")).contains("""
                FROM eclipse-temurin:25-jre-noble@sha256:cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc
                WORKDIR /app
                COPY target/lib/ lib/
                COPY target/order-service.jar order-service.jar
                USER 10001
                EXPOSE 8080
                ENTRYPOINT ["java", "-jar", "order-service.jar"]
                """);
        assertThat(text(backendOnly, ".dockerignore")).isEqualTo("*\n!target/lib/\n!target/order-service.jar\n");
        ProjectTree e2e = generateWithImages(ProjectTopology.E2E, false, DatabaseType.POSTGRESQL);
        assertThat(text(e2e, "backend/Dockerfile")).contains("EXPOSE 8443\n");
        assertThat(text(e2e, "backend/.dockerignore")).isEqualTo(text(backendOnly, ".dockerignore"));
    }

    @Test
    @DisplayName("the frontend image builds the Angular output angular.json names, and nginx proxies an API request")
    void frontendImage() {
        ProjectTree tree = generateWithImages(ProjectTopology.E2E, false, DatabaseType.POSTGRESQL);
        assertThat(text(tree, "frontend/Dockerfile")).contains(
                "FROM node:24-alpine@sha256:" + "d".repeat(64) + " AS build\n",
                "RUN npm install --no-audit --no-fund\n", "RUN npm run build\n",
                "angular.json", "outputPath",
                "FROM nginx:1.28-alpine@sha256:" + "e".repeat(64) + "\n",
                "COPY nginx.conf /etc/nginx/conf.d/default.conf\n",
                "COPY --from=build /site /usr/share/nginx/html\n");
        assertThat(text(tree, "frontend/nginx.conf"))
                .contains("try_files $uri @backend;", "~*text/html 1;", "return 418;",
                        "proxy_pass http://order-service:8443;", "try_files /index.html =404;")
                .doesNotContain("/order-lines", "{{");
        assertThat(text(tree, "frontend/.dockerignore")).contains("node_modules", "app/.angular");
    }

    @Test
    @DisplayName("the POM sets the main class of the application, and names the jar after the artifactId")
    void mainClassAndFinalName() {
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            String root = topology == ProjectTopology.E2E ? "backend/" : "";
            String pom = text(generateWithImages(topology, false, DatabaseType.H2), root + "pom.xml");
            assertThat(pom)
                    .contains("<exeris.mainClass>com.example.order.service.Application</exeris.mainClass>",
                            "<finalName>order-service</finalName>")
                    .doesNotContain("exeris.integrationTests", "{{");
        }
    }

    @Test
    @DisplayName("--integration-tests sets the property, adds H2 at test scope on PostgreSQL only, and pins the tree to LF")
    void integrationTests() {
        String postgres = text(generateWithImages(ProjectTopology.BACKEND_ONLY, true, DatabaseType.POSTGRESQL),
                "pom.xml");
        assertThat(postgres).contains("<exeris.integrationTests>true</exeris.integrationTests>", """
                <artifactId>h2</artifactId>
                            <scope>test</scope>""")
                .doesNotContain("\n\n\n", "<artifactId>h2</artifactId>\n            <version>");
        assertThat(postgres.split("<dependency>", -1)).hasSize(6);

        String h2 = text(generateWithImages(ProjectTopology.BACKEND_ONLY, true, DatabaseType.H2), "pom.xml");
        assertThat(h2).contains("<exeris.integrationTests>true</exeris.integrationTests>");
        assertThat(h2.split("<dependency>", -1)).hasSize(5);

        assertThat(text(generateWithImages(ProjectTopology.BACKEND_ONLY, true, DatabaseType.H2), ".gitattributes"))
                .isEqualTo(text(generateWithImages(ProjectTopology.BACKEND_ONLY, false, DatabaseType.H2),
                        ".gitattributes") + "src/test/generated-it/** text eol=lf\n");
        assertThat(text(generateWithImages(ProjectTopology.E2E, true, DatabaseType.H2), ".gitattributes"))
                .contains("backend/src/test/generated-it/** text eol=lf\nfrontend/app/** text eol=lf\n");
        assertThat(text(generateWithImages(ProjectTopology.E2E, false, DatabaseType.H2), ".gitattributes"))
                .doesNotContain("generated-it");
    }

    @Test
    @DisplayName("a project written without the option leaves the integration tests off and the driver alone")
    void integrationTestsOffByDefault() {
        String pom = text(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL), "pom.xml");
        assertThat(pom).doesNotContain("exeris.integrationTests", "com.h2database");
    }

    @Test
    @DisplayName("the README says how a changed entity ends the stack, and how to start over")
    void readmeChangedEntity() {
        assertThat(text(generate(ProjectTopology.BACKEND_ONLY, DatabaseType.POSTGRESQL), "README.md")).contains(
                "`Migration checksum\nmismatch` or `Detected applied migration not resolved locally`",
                "docker compose down -v\ndocker compose up --build",
                "-baselineVersion=0 baseline",
                "the passwords are literals for local development");
    }

    @Test
    @DisplayName("an H2 project writes no compose file, no Dockerfile and no database script")
    void h2WritesNoContainerFiles() {
        for (ProjectTopology topology : List.of(ProjectTopology.BACKEND_ONLY, ProjectTopology.E2E)) {
            assertThat(generate(topology, DatabaseType.H2).paths())
                    .noneMatch(path -> path.contains("Dockerfile") || path.contains("compose")
                            || path.contains("dockerignore") || path.endsWith("nginx.conf"));
        }
    }

    @ParameterizedTest
    @EnumSource(value = ProjectTopology.class, mode = EnumSource.Mode.EXCLUDE, names = "WORKSPACE")
    @DisplayName("the same request gives the same tree, byte for byte")
    void deterministic(ProjectTopology topology) {
        assertThat(generate(topology, DatabaseType.POSTGRESQL)).isEqualTo(generate(topology, DatabaseType.POSTGRESQL));
    }
}
