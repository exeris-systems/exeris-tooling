package eu.exeris.tooling.codegen.maven;

import eu.exeris.tooling.codegen.core.driver.RequiredDrivers;
import eu.exeris.tooling.codegen.core.driver.RuntimeDriverCheck;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("VerifyRuntimeMojo — the missing-driver gate (T50)")
class VerifyRuntimeMojoTest {

    private static final String SUBSYSTEM = RequiredDrivers.SUBSYSTEM_PROVIDER;
    private static final String PERSISTENCE = RequiredDrivers.PERSISTENCE_PROVIDER;

    private static VerifyRuntimeMojo mojo(Path tmp, RuntimeDriverCheck.Result verdict) {
        VerifyRuntimeMojo mojo = new VerifyRuntimeMojo();
        mojo.metadataDir = tmp.resolve("target/classes/exeris-metadata").toFile();
        mojo.runtimeClasspathElements = List.of(tmp.resolve("target/classes").toString());
        mojo.outputDirectory = tmp.resolve("target/classes").toFile();
        mojo.verifier = (m, cp, p) -> verdict;
        return mojo;
    }

    private static final RuntimeDriverCheck.Result SATISFIED =
            new RuntimeDriverCheck.Result(List.of(SUBSYSTEM), List.of(), 1);

    private static void compiled(Path tmp, String qualifiedName) throws IOException {
        Path file = tmp.resolve("target/classes").resolve(qualifiedName.replace('.', '/') + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[] {0});
    }

    private static RuntimeDriverCheck.Result missing(String... spis) {
        return new RuntimeDriverCheck.Result(List.of(SUBSYSTEM, PERSISTENCE), List.of(spis), 3);
    }

    @Test
    @DisplayName("a satisfied classpath passes")
    void satisfiedPasses(@TempDir Path tmp) throws Exception {
        mojo(tmp, new RuntimeDriverCheck.Result(List.of(SUBSYSTEM), List.of(), 4)).execute();
    }

    @Test
    @DisplayName("no domain metadata is a pass, not a failure — nothing was emitted to run")
    void vacuousVerdictPasses(@TempDir Path tmp) throws Exception {
        mojo(tmp, new RuntimeDriverCheck.Result(List.of(), List.of(), 0)).execute();
    }

    @Test
    @DisplayName("a missing driver fails the build, naming the artefact to add rather than a subsystem")
    void missingDriverFailsTheBuild(@TempDir Path tmp) {
        VerifyRuntimeMojo mojo = mojo(tmp, missing(SUBSYSTEM, PERSISTENCE));

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                // The whole point of the goal: surface the missing artifact, not the
                // subsystem that would fail to start.
                .hasMessageContaining(RequiredDrivers.suggestedArtifact())
                // The coordinate the kernel publishes the Community driver under.
                .hasMessageContaining("eu.exeris:exeris-kernel-community")
                .hasMessageContaining(SUBSYSTEM)
                .hasMessageContaining(PERSISTENCE)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2302: ")
                .hasMessageContaining("2 of 2")
                .hasMessageContaining("exeris.verifyRuntime.skip");
    }

    @Test
    @DisplayName("a partially-satisfied classpath names only what is absent")
    void partialFailureNamesOnlyTheMissing(@TempDir Path tmp) {
        VerifyRuntimeMojo mojo = mojo(tmp, missing(PERSISTENCE));

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageContaining("1 of 2")
                .hasMessageContaining(PERSISTENCE);
    }

    @Test
    @DisplayName("the dedicated skip degrades the verdict to a warning, it does not silence it")
    void dedicatedSkipWarnsInsteadOfFailing(@TempDir Path tmp) throws Exception {
        VerifyRuntimeMojo mojo = mojo(tmp, missing(SUBSYSTEM));
        mojo.skipRuntimeCheck = true;
        List<String> warnings = new ArrayList<>();
        mojo.setLog(new org.apache.maven.plugin.logging.SystemStreamLog() {
            @Override
            public void warn(CharSequence content) {
                warnings.add(content.toString());
            }
        });

        mojo.execute();

        // One event, one identifier: the follow-up line explains the first and carries none.
        assertThat(warnings).hasSize(2);
        assertThat(warnings.getFirst()).startsWith("[Exeris] EXT-PLUG-2302: ").contains(SUBSYSTEM);
        assertThat(warnings.getLast()).doesNotContain("[Exeris]").contains("reported, not enforced");
    }

    @Test
    @DisplayName("the declared peers are read and handed to the check; a build that declares none hands none")
    void declaredPeersReachTheCheck(@TempDir Path tmp) throws Exception {
        Path contract = tmp.resolve("contract");
        Files.createDirectories(contract);
        Files.writeString(contract.resolve("cap-manifest.json"), "{\"schemaVersion\":2,\"stamp\":{}}");
        List<String> seen = new ArrayList<>();
        VerifyRuntimeMojo mojo = mojo(tmp, SATISFIED);
        mojo.verifier = (m, cp, p) -> {
            p.forEach(peer -> seen.add(peer.name()));
            seen.add("end");
            return SATISFIED;
        };

        mojo.execute();
        mojo.peers = List.of(new PeerDeclaration("shipping", contract.toFile(), null));
        mojo.execute();

        assertThat(seen).containsExactly("end", "shipping", "end");
    }

    @Test
    @DisplayName("a peer that cannot be read fails the build with the diagnostic the generate goal uses")
    void unreadablePeerFailsTheBuild(@TempDir Path tmp) {
        VerifyRuntimeMojo mojo = mojo(tmp, SATISFIED);
        mojo.peers = List.of(new PeerDeclaration("shipping", tmp.resolve("absent").toFile(), null));

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2006: ");
    }

    @Test
    @DisplayName("the pipeline-wide skip runs nothing at all")
    void pipelineSkipDoesNotEvenCheck(@TempDir Path tmp) throws Exception {
        List<Path> calls = new ArrayList<>();
        VerifyRuntimeMojo mojo = new VerifyRuntimeMojo();
        mojo.metadataDir = tmp.toFile();
        mojo.runtimeClasspathElements = List.of();
        mojo.skip = true;
        mojo.verifier = (m, cp, p) -> {
            calls.add(m);
            return missing(SUBSYSTEM);
        };

        mojo.execute();

        assertThat(calls).isEmpty();
    }

    @Test
    @DisplayName("unreadable metadata is an execution error, not a build failure — the difference "
            + "is whose fault it is")
    void unreadableMetadataIsAnExecutionError(@TempDir Path tmp) {
        VerifyRuntimeMojo mojo = mojo(tmp, missing(SUBSYSTEM));
        mojo.verifier = (m, cp, p) -> {
            throw new IOException("disk gone");
        };

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoExecutionException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2301: ")
                .hasMessageContaining("Could not read domain metadata")
                .hasMessageContaining("java.io.IOException: disk gone");
    }

    @Test
    @DisplayName("the classpath handed to the check is the injected runtime one, verbatim")
    void passesTheInjectedRuntimeClasspath(@TempDir Path tmp) throws Exception {
        List<List<Path>> seen = new ArrayList<>();
        VerifyRuntimeMojo mojo = mojo(tmp, new RuntimeDriverCheck.Result(List.of(SUBSYSTEM), List.of(), 1));
        mojo.runtimeClasspathElements = List.of("/a/classes", "/b/driver.jar");
        mojo.verifier = (m, cp, p) -> {
            seen.add(cp);
            return new RuntimeDriverCheck.Result(List.of(SUBSYSTEM), List.of(), 1);
        };

        mojo.execute();

        assertThat(seen).containsExactly(List.of(Path.of("/a/classes"), Path.of("/b/driver.jar")));
    }

    @Test
    @DisplayName("a main class that was compiled passes")
    void mainClassPresentPasses(@TempDir Path tmp) throws Exception {
        compiled(tmp, "com.example.orders.Application");
        VerifyRuntimeMojo mojo = mojo(tmp, SATISFIED);
        mojo.mainClass = "com.example.orders.Application";

        assertThatCode(mojo::execute).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a main class that was not compiled fails the build, naming the class")
    void mainClassAbsentFails(@TempDir Path tmp) {
        VerifyRuntimeMojo mojo = mojo(tmp, SATISFIED);
        mojo.mainClass = "com.example.orders.Application";

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2303: ")
                .hasMessageContaining("com.example.orders.Application");
    }

    @Test
    @DisplayName("an unset or empty main class is not checked")
    void mainClassUnsetIsNotChecked(@TempDir Path tmp) {
        VerifyRuntimeMojo unset = mojo(tmp, SATISFIED);
        assertThatCode(unset::execute).doesNotThrowAnyException();

        VerifyRuntimeMojo empty = mojo(tmp, SATISFIED);
        empty.mainClass = "";
        assertThatCode(empty::execute).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the dedicated skip degrades a main class the build did not compile to a warning")
    void mainClassAbsentWarnsWithTheDedicatedSkip(@TempDir Path tmp) throws Exception {
        VerifyRuntimeMojo mojo = mojo(tmp, SATISFIED);
        mojo.mainClass = "com.example.orders.Application";
        mojo.skipRuntimeCheck = true;
        List<String> warnings = new ArrayList<>();
        mojo.setLog(new org.apache.maven.plugin.logging.SystemStreamLog() {
            @Override
            public void warn(CharSequence content) {
                warnings.add(content.toString());
            }
        });

        mojo.execute();

        assertThat(warnings).hasSize(2);
        assertThat(warnings.getFirst()).startsWith("[Exeris] EXT-PLUG-2303: ")
                .contains("com.example.orders.Application");
        assertThat(warnings.getLast()).doesNotContain("[Exeris]").contains("reported, not enforced");
    }

    @Test
    @DisplayName("the dedicated skip warns nothing for a main class that was compiled")
    void mainClassPresentIsSilentWithTheDedicatedSkip(@TempDir Path tmp) throws Exception {
        compiled(tmp, "com.example.orders.Application");
        VerifyRuntimeMojo mojo = mojo(tmp, SATISFIED);
        mojo.mainClass = "com.example.orders.Application";
        mojo.skipRuntimeCheck = true;
        List<String> warnings = new ArrayList<>();
        mojo.setLog(new org.apache.maven.plugin.logging.SystemStreamLog() {
            @Override
            public void warn(CharSequence content) {
                warnings.add(content.toString());
            }
        });

        mojo.execute();

        assertThat(warnings).isEmpty();
    }

    @Test
    @DisplayName("the pipeline-wide skip leaves the main class unchecked")
    void mainClassSkippedWithThePipelineSkip(@TempDir Path tmp) {
        VerifyRuntimeMojo mojo = mojo(tmp, SATISFIED);
        mojo.mainClass = "com.example.orders.Application";
        mojo.skip = true;

        assertThatCode(mojo::execute).doesNotThrowAnyException();
    }
}
