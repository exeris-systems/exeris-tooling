package eu.exeris.tooling.initializr.cli;

import eu.exeris.tooling.initializr.engine.ScaffoldVersions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class InitializrCliMainTest {

    @TempDir
    Path tmp;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return InitializrCliMain.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    private String out() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("writes the project, says where, and exits 0")
    void writesProject() {
        Path target = tmp.resolve("shop");
        assertThat(run("--topology=e2e", "--artifact-id=shop", "--output-dir=" + target)).isZero();
        assertThat(target.resolve("backend/pom.xml")).content()
                .contains("<version>" + ScaffoldVersions.bundled().tooling() + "</version>");
        assertThat(target.resolve("frontend/package.json")).exists();
        assertThat(out()).contains("Wrote the e2e project shop (14 files) to " + target.toAbsolutePath());
        assertThat(err()).isEmpty();
    }

    @Test
    @DisplayName("writes a ZIP archive with --zip")
    void writesArchive() {
        Path archive = tmp.resolve("shop.zip");
        assertThat(run("--artifact-id=shop", "--zip=" + archive)).isZero();
        assertThat(archive).isRegularFile();
    }

    @Test
    @DisplayName("refuses a non-empty directory with EXT-INIT-5002 and exit 1, and writes into it with --force")
    void refusesNonEmptyDirectory() throws IOException {
        Files.writeString(tmp.resolve("keep.txt"), "mine");
        assertThat(run("--output-dir=" + tmp)).isEqualTo(1);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5002: ").contains("is not empty", "--force");
        assertThat(tmp.resolve("pom.xml")).doesNotExist();

        assertThat(run("--output-dir=" + tmp, "--force")).isZero();
        assertThat(tmp.resolve("pom.xml")).exists();
        assertThat(tmp.resolve("keep.txt")).hasContent("mine");
    }

    @Test
    @DisplayName("reports a write that fails with EXT-INIT-5003 and exit 1")
    void writeFails() throws IOException {
        Path blocker = Files.writeString(tmp.resolve("blocker"), "a file");
        assertThat(run("--zip=" + blocker.resolve("demo.zip"))).isEqualTo(1);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5003: Writing ").contains("Exception");
    }

    @Test
    @DisplayName("refuses an invalid argument with EXT-INIT-5001, the usage, and exit 2")
    void refusesArguments() {
        assertThat(run("--capabilities=audit-trail")).isEqualTo(2);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5001: Unknown switch: --capabilities")
                .contains("Usage: java -jar exeris-initializr-<version>.jar");
        assertThat(out()).isEmpty();
    }

    @Test
    @DisplayName("refuses an artifactId that names a directory, with EXT-INIT-5001 and exit 2, even with --force")
    void refusesDirectoryNames() {
        assertThat(run("--artifact-id=..", "--force")).isEqualTo(2);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5001: artifactId must hold more than dots");
        err.reset();
        assertThat(run("--artifact-id=.")).isEqualTo(2);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5001: ");
        err.reset();
        assertThat(run("--artifact-id=demo.", "--zip=" + tmp.resolve("x.zip"))).isEqualTo(2);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5001: artifactId must not end in a dot");
        assertThat(tmp.resolve("x.zip")).doesNotExist();
        err.reset();
        assertThat(run("--artifact-id=a/b")).isEqualTo(2);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5001: artifactId may hold only");
    }

    @Test
    @DisplayName("prints the version it was built as, and the usage, with exit 0")
    void versionAndHelp() {
        assertThat(run("--version")).isZero();
        assertThat(out()).isEqualTo("exeris-initializr " + ScaffoldVersions.bundled().tooling()
                + System.lineSeparator());
        out.reset();
        assertThat(run("--help")).isZero();
        assertThat(out()).contains("--topology=<t>", "Exit status: 0 success, 1 write refused or failed, 2 invalid");
        assertThat(err()).isEmpty();
    }

    @Test
    @DisplayName("writes a workspace, adds a service to it with a peer, and gives what a request for all of them gives")
    void workspaceAndAdd() {
        Path ws = tmp.resolve("ws");
        assertThat(run("--topology=workspace", "--artifact-id=suite", "--services=a", "--output-dir=" + ws)).isZero();
        assertThat(out()).contains("Wrote the workspace project suite (");
        out.reset();
        assertThat(run("--add-to=" + ws, "--artifact-id=b", "--consumes=a")).isZero();
        assertThat(out()).isEqualTo("Added the service b (5 files) to " + ws.toAbsolutePath()
                + System.lineSeparator());
        assertThat(err()).isEmpty();
        assertThat(ws.resolve("b/pom.xml")).content().contains("${project.groupId}:a:${project.version}");
        assertThat(ws.resolve("pom.xml")).content().contains("<module>a</module>", "<module>b</module>");
    }

    @Test
    @DisplayName("an edited shared file is left, EXT-INIT-5101 and the lines to add are printed, and the exit status is 0")
    void editedSharedFile() throws IOException {
        Path ws = tmp.resolve("ws");
        assertThat(run("--topology=workspace", "--artifact-id=suite", "--services=a", "--output-dir=" + ws)).isZero();
        String edited = Files.readString(ws.resolve("pom.xml")).replace("<url/>", "<url>https://example.org</url>");
        Files.writeString(ws.resolve("pom.xml"), edited);
        err.reset();

        assertThat(run("--add-to=" + ws, "--artifact-id=b")).isZero();

        assertThat(ws.resolve("pom.xml")).hasContent(edited);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5101: pom.xml has changed since the initializr wrote it")
                .contains("\n            <module>b</module>\n").doesNotContain("EXT-INIT-5001");
        assertThat(ws.resolve("b/pom.xml")).exists();
    }

    @Test
    @DisplayName("refuses a directory that is not a workspace with EXT-INIT-5004 and exit 1")
    void notAWorkspace() {
        Path backend = tmp.resolve("shop");
        assertThat(run("--artifact-id=shop", "--output-dir=" + backend)).isZero();
        err.reset();
        assertThat(run("--add-to=" + backend, "--artifact-id=b")).isEqualTo(1);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5004: ").contains("not a workspace");
        assertThat(backend.resolve("b")).doesNotExist();
    }

    @Test
    @DisplayName("refuses a service that collides with EXT-INIT-5005, an unknown peer with EXT-INIT-5006, both exit 1")
    void conflictAndUnknownPeer() {
        Path ws = tmp.resolve("ws");
        assertThat(run("--topology=workspace", "--services=a,b", "--output-dir=" + ws)).isZero();
        err.reset();
        assertThat(run("--add-to=" + ws, "--artifact-id=b")).isEqualTo(1);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5005: ").contains("the workspace has the service b");
        err.reset();
        assertThat(run("--add-to=" + ws, "--artifact-id=c", "--consumes=a,zzz")).isEqualTo(1);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5006: ").contains("zzz").contains("the workspace has a, b");
        assertThat(ws.resolve("c")).doesNotExist();
    }

    @Test
    @DisplayName("refuses an existing service directory with EXT-INIT-5002 and exit 1, and a bad name with exit 2")
    void existingDirectoryAndBadName() throws IOException {
        Path ws = tmp.resolve("ws");
        assertThat(run("--topology=workspace", "--services=a", "--output-dir=" + ws)).isZero();
        Files.createDirectory(ws.resolve("c"));
        err.reset();
        assertThat(run("--add-to=" + ws, "--artifact-id=c")).isEqualTo(1);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5002: ").contains("nothing was written");
        err.reset();
        assertThat(run("--add-to=" + ws, "--artifact-id=Bad")).isEqualTo(2);
        assertThat(err()).startsWith("[Exeris] EXT-INIT-5001: ");
    }

    @Test
    @DisplayName("the usage names the workspace switches")
    void usage() {
        assertThat(run("--help")).isZero();
        assertThat(out()).contains("--topology=<t>", "workspace", "--services=<a>,<b>", "--add-to=<dir>",
                "--consumes=<a>,<b>", "--frontend=<service>", "--broker=<broker>");
    }

    @Test
    @DisplayName("--broker=kafka writes the consumer file and the broker, and a broker with H2 is EXT-INIT-5001 and exit 2")
    void broker() {
        Path target = tmp.resolve("shop");
        assertThat(run("--broker=kafka", "--artifact-id=shop", "--output-dir=" + target)).isZero();
        assertThat(target.resolve("kafka-consumer.properties")).content().contains("enable.auto.commit=false");
        assertThat(target.resolve("docker-compose.yml")).content().contains("  kafka:\n");
        assertThat(run("--broker=kafka", "--database=h2", "--artifact-id=other", "--output-dir=" + tmp.resolve("o")))
                .isEqualTo(2);
        assertThat(err()).contains("EXT-INIT-5001").contains("PostgreSQL");
        assertThat(tmp.resolve("o")).doesNotExist();
    }

    @Test
    @DisplayName("--durable-saga writes the example saga and its script, and with H2 is EXT-INIT-5001 and exit 2")
    void durableSaga() {
        Path target = tmp.resolve("shop");
        assertThat(run("--durable-saga", "--artifact-id=shop", "--output-dir=" + target)).isZero();
        assertThat(target.resolve("src/main/java/com/example/shop/domain/Order.java")).content()
                .contains("@Saga(name = \"OrderFulfilment\"");
        assertThat(target.resolve("src/main/java/com/example/shop/ShopApplication.java")).isRegularFile();
        assertThat(target.resolve("durable-demo.sh")).isExecutable();
        assertThat(run("--durable-saga", "--database=h2", "--artifact-id=other", "--output-dir=" + tmp.resolve("o")))
                .isEqualTo(2);
        assertThat(err()).contains("EXT-INIT-5001").contains("PostgreSQL");
        assertThat(tmp.resolve("o")).doesNotExist();
    }

    @Test
    @DisplayName("--durable-saga adds a service to a PostgreSQL workspace, and to an H2 one is EXT-INIT-5001 and exit 2")
    void durableSagaAddTo() {
        Path postgres = tmp.resolve("pg");
        Path h2 = tmp.resolve("h2");
        assertThat(run("--topology=workspace", "--artifact-id=shop", "--services=a", "--output-dir=" + postgres))
                .isZero();
        assertThat(run("--topology=workspace", "--artifact-id=shop", "--services=a", "--database=h2",
                "--output-dir=" + h2)).isZero();
        assertThat(run("--add-to=" + postgres, "--artifact-id=b", "--durable-saga")).isZero();
        assertThat(postgres.resolve("b/durable-demo.sh")).isExecutable();
        assertThat(run("--add-to=" + h2, "--artifact-id=b", "--durable-saga")).isEqualTo(2);
        assertThat(err()).contains("EXT-INIT-5001").contains("PostgreSQL");
        assertThat(h2.resolve("b")).doesNotExist();
    }
}
