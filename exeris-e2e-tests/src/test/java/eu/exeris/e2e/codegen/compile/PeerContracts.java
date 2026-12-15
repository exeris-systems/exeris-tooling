package eu.exeris.e2e.codegen.compile;

import eu.exeris.tooling.codegen.core.MetadataLoader;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractReader;
import eu.exeris.tooling.codegen.java.CodegenPipeline;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * What a backend's {@code exeris:contract} publishes, written by a real producer build and read as a
 * consumer that lists some of its events.
 */
public final class PeerContracts {

    private PeerContracts() {
    }

    /**
     * Builds a producer from annotated sources and reads its contract.
     *
     * @param root    a fresh directory the producer is built under
     * @param peer    the name the consumer declares the peer under
     * @param listed  the event type names the consumer lists
     * @param sources the producer's annotated sources, relative path to text
     * @return the contract as the consumer reads it
     * @throws IOException if a file cannot be written or read
     */
    public static PeerContract read(Path root, String peer, List<String> listed, Map<String, String> sources)
            throws IOException {
        Path classes = root.resolve("target/classes");
        ProcessorCompiler.compile(root.resolve("src/main/java"), classes, null, sources);
        Path contract = Files.createDirectories(root.resolve("META-INF/exeris/contract"));
        CodegenPipeline.createDefault().writeContract(classes.resolve(MetadataLoader.METADATA_DIR), contract);
        Files.writeString(contract.resolve("cap-manifest.json"), "{\"schemaVersion\":2,\"stamp\":{}}");
        return new PeerContractReader().read(peer, contract, listed);
    }
}
