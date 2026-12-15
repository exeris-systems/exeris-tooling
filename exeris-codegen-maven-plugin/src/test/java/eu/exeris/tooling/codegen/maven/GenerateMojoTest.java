package eu.exeris.tooling.codegen.maven;

import eu.exeris.tooling.codegen.core.capability.CapabilityGraphException;
import eu.exeris.tooling.codegen.core.capability.KernelTypeCatalog;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import eu.exeris.tooling.codegen.java.EmptyMetadataException;
import eu.exeris.tooling.codegen.java.kernel.RequiredCompileArtifacts.Classpath;
import eu.exeris.tooling.codegen.java.kernel.RequiredCompileArtifacts.Requirement;
import eu.exeris.tooling.codegen.java.kernel.EntityPackageLayoutException;
import eu.exeris.tooling.codegen.java.kernel.UnpersistableFieldTypeException;
import org.apache.maven.artifact.Artifact;
import org.apache.maven.artifact.DefaultArtifact;
import org.apache.maven.artifact.handler.DefaultArtifactHandler;
import org.apache.maven.model.Build;
import org.apache.maven.model.Plugin;
import org.apache.maven.model.PluginExecution;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.descriptor.PluginDescriptor;
import org.apache.maven.plugin.logging.SystemStreamLog;
import org.apache.maven.project.MavenProject;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResolutionException;
import org.eclipse.aether.resolution.ArtifactResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("GenerateMojo — thin shell over CodegenPipeline")
class GenerateMojoTest {

    private static final String PLUGIN_GROUP_ID = "eu.exeris";
    private static final String PLUGIN_ARTIFACT_ID = "exeris-codegen-maven-plugin";

    /** Records pipeline invocations so we assert control flow without real generation. */
    private record Call(Path metadataDir, Path outputDir, String basePackage, boolean allowEmpty,
                        boolean deferCapabilityFailure) { }

    private static GenerateMojo mojo(Path tmp, List<Call> calls) {
        GenerateMojo mojo = new GenerateMojo();
        mojo.metadataDir = tmp.resolve("target/classes/exeris-metadata").toFile();
        mojo.outputDir = tmp.resolve("src/main/generated/java").toFile();
        mojo.basePackage = "com.shop";
        mojo.addCompileSourceRoot = true;
        mojo.project = new MavenProject();
        mojo.pluginDescriptor = new PluginDescriptor();
        mojo.pluginDescriptor.setGroupId(PLUGIN_GROUP_ID);
        mojo.pluginDescriptor.setArtifactId(PLUGIN_ARTIFACT_ID);
        mojo.pipeline = (m, o, b, ae, defer, peers) -> calls.add(new Call(m, o, b, ae, defer));
        mojo.testOutputDir = tmp.resolve("src/test/generated/java").toFile();
        // Test emission is stubbed out by default so the existing tests stay about main emission;
        // the T2 channel's own control flow is exercised in the GeneratedTests nested class.
        mojo.testPipeline = (m, o, b) -> { };
        mojo.integrationTestOutputDir = tmp.resolve("src/test/generated-it/java").toFile();
        mojo.integrationTestPipeline = (m, o, b) -> new CodegenPipeline.IntegrationTestRun(0, null);
        return mojo;
    }

    /** Binds an execution of {@code artifactId} with the given goal (+ optional phase) in the project. */
    private static void bindGoal(GenerateMojo mojo, String artifactId, String goal, String phase) {
        Plugin plugin = new Plugin();
        plugin.setGroupId(PLUGIN_GROUP_ID);
        plugin.setArtifactId(artifactId);
        PluginExecution execution = new PluginExecution();
        execution.addGoal(goal);
        if (phase != null) {
            execution.setPhase(phase);
        }
        plugin.addExecution(execution);
        Build build = mojo.project.getBuild() != null ? mojo.project.getBuild() : new Build();
        build.addPlugin(plugin);
        mojo.project.getModel().setBuild(build);
    }

    @Test
    @DisplayName("runs the pipeline with the configured paths and registers the output as a compile source root")
    void runsPipelineAndAddsSourceRoot(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);

        mojo.execute();

        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).metadataDir()).isEqualTo(mojo.metadataDir.toPath());
        assertThat(calls.get(0).outputDir()).isEqualTo(mojo.outputDir.toPath());
        assertThat(calls.get(0).basePackage()).isEqualTo("com.shop");
        // The masked-compile-failure guard is ON by default (allowEmpty=false)
        assertThat(calls.get(0).allowEmpty()).isFalse();
        // No verify-capabilities gate bound → strict capability validation
        assertThat(calls.get(0).deferCapabilityFailure()).isFalse();
        assertThat(mojo.project.getCompileSourceRoots())
                .contains(mojo.outputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("threads exeris.codegen.allowEmpty through to the pipeline")
    void threadsAllowEmpty(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        mojo.allowEmpty = true;

        mojo.execute();

        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).allowEmpty()).isTrue();
    }

    @Test
    @DisplayName("surfaces an EmptyMetadataException as MojoFailureException (T18 masked-compile guard, not a plugin bug)")
    void surfacesEmptyMetadataGuard(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.pipeline = (m, o, b, ae, defer, peers) -> {
            throw new EmptyMetadataException(7, m, o);
        };

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2001: ")
                .hasMessageContaining("Refusing to wipe")
                .hasMessageContaining("allowEmpty=true");
        // failure occurs before the compile source root is registered
        assertThat(mojo.project.getCompileSourceRoots())
                .doesNotContain(mojo.outputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("surfaces an UnpersistableFieldTypeException as MojoFailureException carrying EXT-GEN-3003 unchanged")
    void surfacesUnpersistableFieldType(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.pipeline = (m, o, b, ae, defer, peers) -> {
            throw new UnpersistableFieldTypeException(List.of(
                    "com.shop.domain.Product.attributes : java.util.Map<java.lang.String,java.lang.String>"
                            + " (a parameterised type other than List<…>)"));
        };

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("[Exeris] EXT-GEN-3003: ")
                .hasMessageNotContaining("EXT-PLUG-")
                .hasMessageContaining("com.shop.domain.Product.attributes");
        assertThat(mojo.project.getCompileSourceRoots())
                .doesNotContain(mojo.outputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("surfaces an EntityPackageLayoutException as MojoFailureException carrying EXT-PROC-1033 unchanged")
    void surfacesEntityPackageLayout(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.pipeline = (m, o, b, ae, defer, peers) -> {
            throw new EntityPackageLayoutException(List.of("com.shop.order.Order"));
        };

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("[Exeris] EXT-PROC-1033: ")
                .hasMessageNotContaining("EXT-PLUG-")
                .hasMessageContaining("com.shop.order.Order");
        assertThat(mojo.project.getCompileSourceRoots())
                .doesNotContain(mojo.outputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("skip=true suppresses generation but still registers the committed tree")
    void skipShortCircuits(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        mojo.skip = true;

        mojo.execute();

        assertThat(calls).isEmpty();
        // Skipping generation must not un-register the committed L1 tree: hand-written
        // code compiles against it, and the seeding recipe
        // (`mvn compile -Dexeris.codegen.skip=true`) is exactly this path.
        assertThat(mojo.project.getCompileSourceRoots())
                .contains(mojo.outputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("skip=true leaves the generated-test tree on the test-compile path too")
    void skipStillRegistersTestRoot(@TempDir Path tmp) throws Exception {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.skip = true;
        mojo.generateTests = true;
        mojo.testPipeline = (m, o, b) -> {
            throw new AssertionError("nothing runs when the whole pipeline is skipped");
        };

        mojo.execute();

        assertThat(mojo.project.getTestCompileSourceRoots())
                .contains(mojo.testOutputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("skip=true honours addCompileSourceRoot=false")
    void skipRespectsSourceRootOptOut(@TempDir Path tmp) throws Exception {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.skip = true;
        mojo.addCompileSourceRoot = false;

        mojo.execute();

        assertThat(mojo.project.getCompileSourceRoots())
                .doesNotContain(mojo.outputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("addCompileSourceRoot=false generates but does not touch the source roots")
    void noSourceRootWhenDisabled(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        mojo.addCompileSourceRoot = false;

        mojo.execute();

        assertThat(calls).hasSize(1);
        assertThat(mojo.project.getCompileSourceRoots())
                .doesNotContain(mojo.outputDir.getAbsolutePath());
    }

    @Test
    @DisplayName("wraps a pipeline IOException as MojoExecutionException")
    void wrapsIoFailure(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.pipeline = (m, o, b, ae, defer, peers) -> {
            throw new IOException("disk full");
        };

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoExecutionException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2002: ")
                .hasMessageContaining("Code generation failed")
                .hasMessageContaining("disk full")
                .hasRootCauseMessage("disk full");
    }

    @Test
    @DisplayName("surfaces a CapabilityGraphException as MojoFailureException (user error, not plugin bug)")
    void surfacesCapabilityFailure(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.pipeline = (m, o, b, ae, defer, peers) -> {
            throw new CapabilityGraphException(List.of(
                    "module com.app.Checkout @Requires service com.api.PaymentApi but no @CapabilityModule provides it"));
        };

        assertThatThrownBy(mojo::execute)
                .isInstanceOf(MojoFailureException.class)
                .hasMessageStartingWith("[Exeris] EXT-PLUG-2201: ")
                .hasMessageContaining("com.api.PaymentApi");
        // failure occurs before the compile source root is registered
        assertThat(mojo.project.getCompileSourceRoots())
                .doesNotContain(mojo.outputDir.getAbsolutePath());
    }

    // --- defer capability failure iff the verify-capabilities gate is bound ---

    @Test
    @DisplayName("verify-capabilities bound in this plugin → deferCapabilityFailure=true")
    void defersWhenVerifyCapabilitiesBound(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, PLUGIN_ARTIFACT_ID, "verify-capabilities", null);

        mojo.execute();

        assertThat(calls).hasSize(1);
        assertThat(calls.get(0).deferCapabilityFailure()).isTrue();
    }

    @Test
    @DisplayName("verify-capabilities execution unbound via <phase>none</phase> → stays strict")
    void phaseNoneDoesNotDefer(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, PLUGIN_ARTIFACT_ID, "verify-capabilities", "none");

        mojo.execute();

        assertThat(calls.get(0).deferCapabilityFailure()).isFalse();
    }

    @Test
    @DisplayName("a verify-capabilities goal on a DIFFERENT plugin does not defer")
    void otherPluginGoalDoesNotDefer(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, "some-other-plugin", "verify-capabilities", null);

        mojo.execute();

        assertThat(calls.get(0).deferCapabilityFailure()).isFalse();
    }

    @Test
    @DisplayName("this plugin bound with only OTHER goals does not defer")
    void otherGoalOfThisPluginDoesNotDefer(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, PLUGIN_ARTIFACT_ID, "generate", null);

        mojo.execute();

        assertThat(calls.get(0).deferCapabilityFailure()).isFalse();
    }

    @Test
    @DisplayName("missing plugin descriptor (defensive) → stays strict")
    void nullPluginDescriptorStaysStrict(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, PLUGIN_ARTIFACT_ID, "verify-capabilities", null);
        mojo.pluginDescriptor = null;

        mojo.execute();

        assertThat(calls.get(0).deferCapabilityFailure()).isFalse();
    }

    @Test
    @DisplayName("verify-capabilities explicitly rebound to a PRE-compile phase → stays strict (the gate would itself see stale metadata)")
    void earlyPhaseDoesNotDefer(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, PLUGIN_ARTIFACT_ID, "verify-capabilities", "validate");

        mojo.execute();

        assertThat(calls.get(0).deferCapabilityFailure()).isFalse();
    }

    @Test
    @DisplayName("verify-capabilities explicitly rebound to a post-compile phase (verify) → defers")
    void latePhaseDefers(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, PLUGIN_ARTIFACT_ID, "verify-capabilities", "verify");

        mojo.execute();

        assertThat(calls.get(0).deferCapabilityFailure()).isTrue();
    }

    @Test
    @DisplayName("verify-capabilities on an unknown/custom phase → stays strict (conservative)")
    void unknownPhaseDoesNotDefer(@TempDir Path tmp) throws Exception {
        List<Call> calls = new ArrayList<>();
        GenerateMojo mojo = mojo(tmp, calls);
        bindGoal(mojo, PLUGIN_ARTIFACT_ID, "verify-capabilities", "some-custom-phase");

        mojo.execute();

        assertThat(calls.get(0).deferCapabilityFailure()).isFalse();
    }

    @org.junit.jupiter.api.Nested
    @DisplayName("generated tests (T2 / ADR-058)")
    class GeneratedTests {

        @Test
        @DisplayName("off by default — opting in is what accepts the JUnit + AssertJ contract")
        void offByDefault(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.testPipeline = (m, o, b) -> {
                throw new AssertionError("tests must not be generated unless exeris.tests=true");
            };

            mojo.execute();

            assertThat(mojo.project.getTestCompileSourceRoots())
                    .doesNotContain(mojo.testOutputDir.getAbsolutePath());
        }

        @Test
        @DisplayName("exeris.tests=true emits into the test root and registers it for test-compile")
        void emitsAndRegistersTheTestRoot(@TempDir Path tmp) throws Exception {
            List<Path> testCalls = new ArrayList<>();
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateTests = true;
            mojo.testPipeline = (m, o, b) -> testCalls.add(o);

            mojo.execute();

            assertThat(testCalls).containsExactly(mojo.testOutputDir.toPath());
            // addTestCompileSourceRoot, never addCompileSourceRoot: a generated test on the MAIN
            // path would compile into the application artefact and put JUnit on its runtime path.
            assertThat(mojo.project.getTestCompileSourceRoots())
                    .contains(mojo.testOutputDir.getAbsolutePath());
            assertThat(mojo.project.getCompileSourceRoots())
                    .doesNotContain(mojo.testOutputDir.getAbsolutePath());
        }

        @Test
        @DisplayName("main emission still runs first — tests are generated from the same metadata")
        void mainEmissionStillRuns(@TempDir Path tmp) throws Exception {
            List<Call> calls = new ArrayList<>();
            GenerateMojo mojo = mojo(tmp, calls);
            mojo.generateTests = true;

            mojo.execute();

            assertThat(calls).hasSize(1);
            assertThat(calls.getFirst().outputDir()).isEqualTo(mojo.outputDir.toPath());
        }

        @Test
        @DisplayName("exeris.codegen.skip short-circuits test emission too")
        void globalSkipCoversTestEmission(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateTests = true;
            mojo.skip = true;
            mojo.testPipeline = (m, o, b) -> {
                throw new AssertionError("nothing runs when the whole pipeline is skipped");
            };

            mojo.execute();
        }

        @Test
        @DisplayName("an IO failure during test emission is an execution error, not a build failure")
        void ioFailureIsAnExecutionError(@TempDir Path tmp) {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateTests = true;
            mojo.testPipeline = (m, o, b) -> {
                throw new IOException("disk full");
            };

            assertThatThrownBy(mojo::execute)
                    .isInstanceOf(MojoExecutionException.class)
                    .hasMessageStartingWith("[Exeris] EXT-PLUG-2003: ")
                    .hasMessageContaining("Test generation failed")
                    .hasMessageContaining("disk full")
                    .hasRootCauseMessage("disk full");
        }
    }

    @org.junit.jupiter.api.Nested
    @DisplayName("generated integration tests (ADR-058 Amendment 1)")
    class GeneratedIntegrationTests {

        private List<String> warnings(GenerateMojo mojo) {
            List<String> warnings = new ArrayList<>();
            mojo.setLog(new SystemStreamLog() {
                @Override
                public void warn(CharSequence content) {
                    warnings.add(content.toString());
                }
            });
            return warnings;
        }

        @Test
        @DisplayName("off by default: nothing runs and no root is registered")
        void offByDefault(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.integrationTestPipeline = (m, o, b) -> {
                throw new AssertionError("integration tests must not be generated unless asked for");
            };

            mojo.execute();

            assertThat(mojo.project.getTestCompileSourceRoots())
                    .doesNotContain(mojo.integrationTestOutputDir.getAbsolutePath());
        }

        @Test
        @DisplayName("exeris.integrationTests=true emits into its own root and registers it for test-compile only")
        void emitsAndRegistersItsOwnRoot(@TempDir Path tmp) throws Exception {
            List<Path> calls = new ArrayList<>();
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateIntegrationTests = true;
            mojo.integrationTestPipeline = (m, o, b) -> {
                calls.add(o);
                return new CodegenPipeline.IntegrationTestRun(4, null);
            };
            List<String> warnings = warnings(mojo);

            mojo.execute();

            assertThat(calls).containsExactly(mojo.integrationTestOutputDir.toPath());
            assertThat(mojo.project.getTestCompileSourceRoots())
                    .contains(mojo.integrationTestOutputDir.getAbsolutePath())
                    .doesNotContain(mojo.testOutputDir.getAbsolutePath());
            assertThat(mojo.project.getCompileSourceRoots())
                    .doesNotContain(mojo.integrationTestOutputDir.getAbsolutePath());
            assertThat(warnings).noneMatch(line -> line.contains("EXT-GEN-3105"));
        }

        @Test
        @DisplayName("a withheld build leaves EXT-GEN-3105 to the pipeline, and the root stays registered")
        void withheldIsWarnedOnce(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateIntegrationTests = true;
            mojo.integrationTestPipeline = (m, o, b) ->
                    new CodegenPipeline.IntegrationTestRun(0, "entity com.shop.domain.Order has data scope TENANT");
            List<String> warnings = warnings(mojo);

            mojo.execute();

            assertThat(warnings).noneMatch(line -> line.contains("EXT-GEN-3105"));
            assertThat(mojo.project.getTestCompileSourceRoots())
                    .contains(mojo.integrationTestOutputDir.getAbsolutePath());
        }

        @Test
        @DisplayName("exeris.codegen.skip runs nothing and still registers the committed root")
        void skipStillRegistersTheRoot(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateIntegrationTests = true;
            mojo.skip = true;
            mojo.integrationTestPipeline = (m, o, b) -> {
                throw new AssertionError("nothing runs when the whole pipeline is skipped");
            };

            mojo.execute();

            assertThat(mojo.project.getTestCompileSourceRoots())
                    .containsExactly(mojo.integrationTestOutputDir.getAbsolutePath());
        }

        @Test
        @DisplayName("the classpath check is asked for the integration tests' needs")
        void classpathCheckIsAskedForTheirNeeds(@TempDir Path tmp) throws Exception {
            List<Boolean> asked = new ArrayList<>();
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateIntegrationTests = true;
            mojo.importRequirements = (m, tests, its) -> {
                asked.add(its);
                return List.of(new Requirement("com.h2database", "h2", Classpath.TEST, "the integration tests"));
            };
            List<String> warnings = warnings(mojo);

            mojo.execute();

            assertThat(asked).containsExactly(true);
            assertThat(warnings).singleElement(InstanceOfAssertFactories.STRING)
                    .startsWith("[Exeris] EXT-PLUG-2004: ")
                    .contains("tests need 1 artefact(s)", "  - com.h2database:h2, needed by the integration tests");
        }

        @Test
        @DisplayName("an IO failure is an execution error carrying EXT-PLUG-2005")
        void ioFailureIsAnExecutionError(@TempDir Path tmp) {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateIntegrationTests = true;
            mojo.integrationTestPipeline = (m, o, b) -> {
                throw new IOException("disk full");
            };

            assertThatThrownBy(mojo::execute)
                    .isInstanceOf(MojoExecutionException.class)
                    .hasMessageStartingWith("[Exeris] EXT-PLUG-2005: ")
                    .hasMessageContaining("Integration-test generation failed")
                    .hasRootCauseMessage("disk full");
        }
    }

    @org.junit.jupiter.api.Nested
    @DisplayName("compile classpath check (T30, EXT-PLUG-2004)")
    class CompileClasspathCheck {

        private static final Requirement SPI = main("eu.exeris", "exeris-kernel-spi");
        private static final Requirement CORE = main("eu.exeris", "exeris-kernel-core");
        private static final Requirement CONDUCTOR = main("eu.exeris", "exeris-sdk-composition-runtime");
        private static final Requirement JACKSON = main("tools.jackson.core", "jackson-databind");
        private static final Requirement JUNIT = test("org.junit.jupiter", "junit-jupiter-api");
        private static final Requirement ASSERTJ = test("org.assertj", "assertj-core");

        private static Requirement main(String groupId, String artifactId) {
            return new Requirement(groupId, artifactId, Classpath.MAIN, "the generated code");
        }

        private static Requirement test(String groupId, String artifactId) {
            return new Requirement(groupId, artifactId, Classpath.TEST, "every generated test");
        }

        private static Artifact artifact(String groupId, String artifactId, String scope) {
            return new DefaultArtifact(groupId, artifactId, "1.0", scope, "jar", null,
                    new DefaultArtifactHandler("jar"));
        }

        /** The set exeris-app-starter carries, as Maven collects it. */
        private static Set<Artifact> starterArtifacts() {
            Set<Artifact> artifacts = new LinkedHashSet<>();
            artifacts.add(artifact("eu.exeris", "exeris-kernel-spi", Artifact.SCOPE_COMPILE));
            artifacts.add(artifact("eu.exeris", "exeris-kernel-core", Artifact.SCOPE_COMPILE));
            artifacts.add(artifact("eu.exeris", "exeris-sdk-composition-runtime", Artifact.SCOPE_COMPILE));
            artifacts.add(artifact("tools.jackson.core", "jackson-databind", Artifact.SCOPE_COMPILE));
            artifacts.add(artifact("eu.exeris", "exeris-kernel-community", Artifact.SCOPE_RUNTIME));
            return artifacts;
        }

        private record Recorded(List<String> warnings, List<String> infos) { }

        private Recorded record(GenerateMojo mojo) {
            Recorded recorded = new Recorded(new ArrayList<>(), new ArrayList<>());
            mojo.setLog(new SystemStreamLog() {
                @Override
                public void warn(CharSequence content) {
                    recorded.warnings().add(content.toString());
                }

                @Override
                public void info(CharSequence content) {
                    recorded.infos().add(content.toString());
                }
            });
            return recorded;
        }

        @Test
        @DisplayName("a build on the starter carries every main-source import and is not warned")
        void starterBuildIsSilent(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.project.setArtifacts(starterArtifacts());
            mojo.importRequirements = (m, tests, its) -> List.of(SPI, CORE, CONDUCTOR, JACKSON);
            Recorded log = record(mojo);

            mojo.execute();

            assertThat(log.warnings()).isEmpty();
            assertThat(log.infos()).contains("Classpath carries all 4 artefact(s) the generated code imports");
        }

        @Test
        @DisplayName("Jackson 3 reached only through a runtime-scoped driver is named, by coordinate")
        void runtimeScopeDoesNotSatisfyACompileImport(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            Set<Artifact> artifacts = new LinkedHashSet<>();
            artifacts.add(artifact("eu.exeris", "exeris-kernel-spi", Artifact.SCOPE_COMPILE));
            artifacts.add(artifact("eu.exeris", "exeris-kernel-core", Artifact.SCOPE_COMPILE));
            artifacts.add(artifact("eu.exeris", "exeris-kernel-community", Artifact.SCOPE_RUNTIME));
            artifacts.add(artifact("tools.jackson.core", "jackson-databind", Artifact.SCOPE_RUNTIME));
            mojo.project.setArtifacts(artifacts);
            mojo.importRequirements = (m, tests, its) -> List.of(SPI, CORE, JACKSON);
            Recorded log = record(mojo);

            mojo.execute();

            assertThat(log.warnings()).singleElement(InstanceOfAssertFactories.STRING)
                    .startsWith("[Exeris] EXT-PLUG-2004: ")
                    .contains("main sources", "compile classpath")
                    .contains("  - tools.jackson.core:jackson-databind, imported by the generated code")
                    .contains(GenerateMojo.STARTER)
                    .doesNotContain("exeris-kernel-spi", "exeris-kernel-core");
        }

        @Test
        @DisplayName("provided and system scope count for main sources; the missing ones are listed in order")
        void providedCountsAndMissingIsListed(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            Set<Artifact> artifacts = new LinkedHashSet<>();
            artifacts.add(artifact("eu.exeris", "exeris-kernel-spi", Artifact.SCOPE_PROVIDED));
            artifacts.add(artifact("eu.exeris", "exeris-kernel-core", Artifact.SCOPE_SYSTEM));
            mojo.project.setArtifacts(artifacts);
            mojo.importRequirements = (m, tests, its) -> List.of(SPI, CORE, CONDUCTOR, JACKSON);
            Recorded log = record(mojo);

            mojo.execute();

            assertThat(log.warnings()).singleElement(InstanceOfAssertFactories.STRING)
                    .contains("import 2 artefact(s)")
                    .containsSubsequence("eu.exeris:exeris-sdk-composition-runtime",
                            "tools.jackson.core:jackson-databind");
        }

        @Test
        @DisplayName("the generated tests' libraries are checked on the test classpath, in their own warning")
        void testLibrariesAreCheckedSeparately(@TempDir Path tmp) throws Exception {
            List<Boolean> askedForTests = new ArrayList<>();
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateTests = true;
            Set<Artifact> artifacts = starterArtifacts();
            artifacts.add(artifact("org.junit.jupiter", "junit-jupiter-api", Artifact.SCOPE_TEST));
            mojo.project.setArtifacts(artifacts);
            mojo.importRequirements = (m, tests, its) -> {
                askedForTests.add(tests);
                return List.of(SPI, CORE, JUNIT, ASSERTJ);
            };
            Recorded log = record(mojo);

            mojo.execute();

            assertThat(askedForTests).containsExactly(true);
            assertThat(log.warnings()).singleElement(InstanceOfAssertFactories.STRING)
                    .startsWith("[Exeris] EXT-PLUG-2004: ")
                    .contains("generated tests", "test classpath", "org.assertj:assertj-core")
                    .doesNotContain("junit-jupiter-api");
        }

        @Test
        @DisplayName("a runtime-scoped or scopeless artefact is on the test classpath")
        void runtimeScopeSatisfiesATestImport(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.generateTests = true;
            Set<Artifact> artifacts = new LinkedHashSet<>();
            artifacts.add(artifact("org.junit.jupiter", "junit-jupiter-api", Artifact.SCOPE_RUNTIME));
            artifacts.add(artifact("org.assertj", "assertj-core", null));
            mojo.project.setArtifacts(artifacts);
            mojo.importRequirements = (m, tests, its) -> List.of(JUNIT, ASSERTJ);
            Recorded log = record(mojo);

            mojo.execute();

            assertThat(log.warnings()).isEmpty();
        }

        @Test
        @DisplayName("no requirement (no metadata yet) checks nothing and says nothing")
        void nothingRequiredIsSilent(@TempDir Path tmp) throws Exception {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.importRequirements = (m, tests, its) -> List.of();
            Recorded log = record(mojo);

            mojo.execute();

            assertThat(log.warnings()).isEmpty();
            assertThat(log.infos()).noneMatch(line -> line.startsWith("Classpath carries"));
        }

        @Test
        @DisplayName("not compiled here (addCompileSourceRoot=false) or skipped: the check does not run")
        void notRunWhereThisModuleDoesNotCompileTheTree(@TempDir Path tmp) throws Exception {
            GenerateMojo elsewhere = mojo(tmp, new ArrayList<>());
            elsewhere.addCompileSourceRoot = false;
            elsewhere.importRequirements = (m, tests, its) -> {
                throw new AssertionError("another module compiles the tree");
            };
            elsewhere.execute();

            GenerateMojo skipped = mojo(tmp, new ArrayList<>());
            skipped.skip = true;
            skipped.importRequirements = (m, tests, its) -> {
                throw new AssertionError("nothing runs when the pipeline is skipped");
            };
            skipped.execute();

            assertThat(elsewhere.project.getCompileSourceRoots()).isEmpty();
        }

        @Test
        @DisplayName("metadata that cannot be read for the check is an execution error carrying EXT-PLUG-2002")
        void unreadableMetadataIsAnExecutionError(@TempDir Path tmp) {
            GenerateMojo mojo = mojo(tmp, new ArrayList<>());
            mojo.importRequirements = (m, tests, its) -> {
                throw new IOException("gone");
            };

            assertThatThrownBy(mojo::execute)
                    .isInstanceOf(MojoExecutionException.class)
                    .hasMessageStartingWith("[Exeris] EXT-PLUG-2002: ")
                    .hasMessageContaining("compile classpath")
                    .hasRootCauseMessage("gone");
        }
    }

    @Test
    @DisplayName("the kernel classpath is the resolved file of every main-scope dependency")
    void kernelClasspathIsTheResolvedKernelSpiJar(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        Artifact spi = new DefaultArtifact("eu.exeris", "exeris-kernel-spi", "1.0", Artifact.SCOPE_COMPILE, "jar",
                null, new DefaultArtifactHandler("jar"));
        spi.setFile(tmp.resolve("exeris-kernel-spi.jar").toFile());
        Artifact testScoped = new DefaultArtifact("eu.exeris", "exeris-kernel-spi", "1.0", Artifact.SCOPE_TEST,
                "jar", null, new DefaultArtifactHandler("jar"));
        testScoped.setFile(tmp.resolve("test-scoped.jar").toFile());
        Artifact other = new DefaultArtifact("eu.exeris", "exeris-kernel-core", "1.0", Artifact.SCOPE_COMPILE,
                "jar", null, new DefaultArtifactHandler("jar"));
        other.setFile(tmp.resolve("core.jar").toFile());
        mojo.project.setArtifacts(new LinkedHashSet<>(List.of(spi, testScoped, other)));

        KernelTypeCatalog.Classpath classpath = mojo.kernelClasspath();
        assertThat(classpath.entries()).containsExactly(tmp.resolve("exeris-kernel-spi.jar"), tmp.resolve("core.jar"));
        assertThat(classpath.complete()).isTrue();
    }

    @Test
    @DisplayName("an unresolvable main-scope dependency is warned about and leaves the classpath incomplete")
    void kernelClasspathNamesWhatItCouldNotResolve(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        Artifact spi = new DefaultArtifact("eu.exeris", "exeris-kernel-spi", "1.0", Artifact.SCOPE_COMPILE, "jar",
                null, new DefaultArtifactHandler("jar"));
        Artifact other = new DefaultArtifact("eu.exeris", "exeris-kernel-core", "1.0", Artifact.SCOPE_COMPILE,
                "jar", null, new DefaultArtifactHandler("jar"));
        other.setFile(tmp.resolve("core.jar").toFile());
        mojo.project.setArtifacts(new LinkedHashSet<>(List.of(spi, other)));
        mojo.repositorySystem = (RepositorySystem) java.lang.reflect.Proxy.newProxyInstance(
                RepositorySystem.class.getClassLoader(), new Class<?>[] {RepositorySystem.class},
                (proxy, method, args) -> {
                    throw new ArtifactResolutionException(List.of(new ArtifactResult(new ArtifactRequest())));
                });
        List<String> warnings = new ArrayList<>();
        mojo.setLog(new SystemStreamLog() {
            @Override
            public void warn(CharSequence content) {
                warnings.add(content.toString());
            }
        });

        KernelTypeCatalog.Classpath classpath = mojo.kernelClasspath();

        assertThat(classpath.entries()).containsExactly(tmp.resolve("core.jar"));
        assertThat(classpath.unresolved()).containsExactly(spi.toString());
        assertThat(classpath.complete()).isFalse();
        assertThat(warnings).singleElement().asString().contains(spi.toString()).contains("could not be resolved");
    }

    @Test
    @DisplayName("a classified dependency without a file is unresolved and no other artifact is read for it")
    void kernelClasspathLeavesAClassifiedDependencyUnresolved(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        Artifact classified = new DefaultArtifact("eu.exeris", "exeris-kernel-spi", "1.0", Artifact.SCOPE_COMPILE,
                "jar", "linux", new DefaultArtifactHandler("jar"));
        mojo.project.setArtifacts(new LinkedHashSet<>(List.of(classified)));
        mojo.repositorySystem = (RepositorySystem) java.lang.reflect.Proxy.newProxyInstance(
                RepositorySystem.class.getClassLoader(), new Class<?>[] {RepositorySystem.class},
                (proxy, method, args) -> {
                    throw new AssertionError("no artifact is resolved for a classified dependency");
                });

        KernelTypeCatalog.Classpath classpath = mojo.kernelClasspath();

        assertThat(classpath.entries()).isEmpty();
        assertThat(classpath.unresolved()).containsExactly(classified.toString());
    }

    @Test
    @DisplayName("without a project there is no kernel classpath")
    void kernelClasspathWithoutProject(@TempDir Path tmp) {
        GenerateMojo mojo = mojo(tmp, new ArrayList<>());
        mojo.project = null;

        assertThat(mojo.kernelClasspath().entries()).isEmpty();
    }
}
