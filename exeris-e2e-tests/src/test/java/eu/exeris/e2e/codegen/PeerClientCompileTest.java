package eu.exeris.e2e.codegen;

import eu.exeris.e2e.codegen.compile.EmittedJavac;
import eu.exeris.e2e.codegen.compile.ProcessorCompiler;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractReader;
import eu.exeris.tooling.codegen.java.CodegenPipeline;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The peer types and the peer client, written from a contract a real producer build published and
 * compiled by a consumer that never sees the producer's classes (ADR-048 Amendment 3).
 *
 * <p>The producer's entities go through {@code javac} and the processor into a class output of
 * their own; its contract is what {@code exeris:contract} writes, the processor's metadata beside a
 * manifest. The consumer is a second build with an entity of its own, generated with the producer
 * as a peer, and compiled against the test classpath, which carries the pinned kernel and not the
 * producer's classes. A client call the kernel's {@code KernelWebClient} does not offer, or a type
 * the contract does not publish, fails the compile.
 */
@Tag("e2e")
@Tag("codegen")
@Tag("compile")
@DisplayName("Peer types and peer client compile against the pinned kernel, without the producer's classes")
class PeerClientCompileTest {

    private static final String CONSUMER_PACKAGE = "eu.exeris.e2e.peerconsumer";
    private static final String PEER_DIRECTORY = "eu/exeris/e2e/peerconsumer/peers/billing/";
    private static final String PRODUCER_PACKAGE = "eu.exeris.e2e.peerproducer";

    @TempDir
    Path workspace;

    @Test
    @DisplayName("the consumer compiles its generated tree, and the peer package holds no producer type")
    void consumerCompilesAgainstTheContract() throws IOException {
        Path generated = generateConsumer(workspace.resolve("first"));

        List<String> files = javaFiles(generated);
        EmittedJavac.Result result = EmittedJavac.compile(files, workspace.resolve("classes"), classpath(workspace.resolve("first")));

        assertThat(result.clean()).as("emitted tree compiles without errors or warnings:%n%s", result.render())
                .isTrue();
        assertThat(generated.resolve(PEER_DIRECTORY + "InvoiceClient.java")).exists();
        assertThat(generated.resolve(PEER_DIRECTORY + "Invoice.java")).exists();
        assertThat(generated.resolve(PEER_DIRECTORY + "InvoiceStatus.java")).exists();
        assertThat(generated.resolve(PEER_DIRECTORY + "Customer.java")).as("restApi=false, unreferenced").doesNotExist();
        assertThat(files).filteredOn(f -> f.contains("/peers/")).isNotEmpty().allSatisfy(f ->
                assertThat(read(f)).doesNotContain(PRODUCER_PACKAGE));
    }

    @Test
    @DisplayName("the peer client is emitted for restApi alone: the producer's internalClient is false")
    void clientIsGatedOnRestApiAlone() throws IOException {
        Path generated = generateConsumer(workspace.resolve("gate"));

        assertThat(read(generated.resolve(PEER_DIRECTORY + "InvoiceClient.java")))
                .contains("public InvoiceClient(KernelWebClient webClient, String authority)")
                .contains("webClient.withAuthority(authority)");
    }

    @Test
    @DisplayName("the same contract and consumer write the same bytes twice")
    void emissionIsDeterministic() throws IOException {
        Path first = generateConsumer(workspace.resolve("a"));
        Path second = generateConsumer(workspace.resolve("b"));

        List<String> names = javaFiles(first).stream().map(f -> first.relativize(Path.of(f)).toString()).toList();
        assertThat(names).isNotEmpty();
        for (String name : names) {
            assertThat(read(second.resolve(name).toString())).as(name).isEqualTo(read(first.resolve(name).toString()));
        }
        assertThat(javaFiles(second)).hasSameSizeAs(names);
    }

    private Path generateConsumer(Path root) throws IOException {
        PeerContract contract = producerContract(root.resolve("producer"));

        Path classes = root.resolve("consumer/target/classes");
        ProcessorCompiler.compile(root.resolve("consumer/src/main/java"), classes, null, Map.of(
                "eu/exeris/e2e/peerconsumer/domain/Shipment.java", """
                        package eu.exeris.e2e.peerconsumer.domain;

                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;

                        import java.util.UUID;

                        @ExerisDomain(module = "shipping", path = "/shipments")
                        public class Shipment {
                            private UUID id;
                            @Field(label = "Tracking", required = true)
                            private String tracking;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }
                            public String getTracking() { return tracking; }
                            public void setTracking(String tracking) { this.tracking = tracking; }
                        }
                        """));
        Path generated = root.resolve("consumer/src/main/generated/java");
        CodegenPipeline.createDefault().run(classes.resolve("exeris-metadata"), generated, CONSUMER_PACKAGE, false,
                false, List.of(contract));
        return generated;
    }

    /** What a backend's {@code exeris:contract} publishes: the processor's entity and enum files and a manifest. */
    private static PeerContract producerContract(Path root) throws IOException {
        Path classes = root.resolve("target/classes");
        ProcessorCompiler.compile(root.resolve("src/main/java"), classes, null, Map.of(
                "eu/exeris/e2e/peerproducer/domain/Invoice.java", """
                        package eu.exeris.e2e.peerproducer.domain;

                        import eu.exeris.sdk.annotation.ExerisDomain;
                        import eu.exeris.sdk.annotation.Field;

                        import java.math.BigDecimal;
                        import java.util.List;
                        import java.util.UUID;

                        @ExerisDomain(module = "billing", path = "/invoices")
                        public class Invoice {
                            private UUID id;
                            @Field(label = "Number", required = true)
                            private String number;
                            @Field(label = "Total")
                            private BigDecimal total;
                            @Field(label = "Status")
                            private InvoiceStatus status;
                            @Field(label = "Tags")
                            private List<String> tags;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }
                            public String getNumber() { return number; }
                            public void setNumber(String number) { this.number = number; }
                            public BigDecimal getTotal() { return total; }
                            public void setTotal(BigDecimal total) { this.total = total; }
                            public InvoiceStatus getStatus() { return status; }
                            public void setStatus(InvoiceStatus status) { this.status = status; }
                            public List<String> getTags() { return tags; }
                            public void setTags(List<String> tags) { this.tags = tags; }
                        }
                        """,
                "eu/exeris/e2e/peerproducer/domain/InvoiceStatus.java", """
                        package eu.exeris.e2e.peerproducer.domain;

                        public enum InvoiceStatus { OPEN, PAID }
                        """,
                "eu/exeris/e2e/peerproducer/domain/Customer.java", """
                        package eu.exeris.e2e.peerproducer.domain;

                        import eu.exeris.sdk.annotation.ExerisDomain;

                        import java.util.UUID;

                        @ExerisDomain(module = "billing", path = "/customers", restApi = false)
                        public class Customer {
                            private UUID id;
                            public UUID getId() { return id; }
                            public void setId(UUID id) { this.id = id; }
                        }
                        """));
        Path contract = Files.createDirectories(root.resolve("contract"));
        try (Stream<Path> metadata = Files.list(classes.resolve("exeris-metadata"))) {
            for (Path file : metadata.toList()) {
                String name = file.getFileName().toString();
                if (name.endsWith(".json") && !name.startsWith("view_") && !name.startsWith("capability_")) {
                    Files.copy(file, contract.resolve(name));
                }
            }
        }
        Files.writeString(contract.resolve("cap-manifest.json"), "{\"schemaVersion\":2,\"stamp\":{}}");
        return new PeerContractReader().read("billing", contract);
    }

    /** The test classpath, which carries the pinned kernel, and the consumer's own entity classes. */
    private static String classpath(Path root) {
        return System.getProperty("java.class.path") + File.pathSeparator + root.resolve("consumer/target/classes");
    }

    private static List<String> javaFiles(Path root) throws IOException {
        try (Stream<Path> tree = Files.walk(root)) {
            return tree.filter(p -> p.toString().endsWith(".java")).map(Path::toString).sorted().toList();
        }
    }

    private static String read(String file) {
        try {
            return Files.readString(Path.of(file));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(Path file) {
        return read(file.toString());
    }
}
