package eu.exeris.e2e.codegen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractReader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The contract jar {@code contract/peer-contract/billing-contract.jar}, read by
 * {@link PeerContractReader} and held against {@code expected.json}.
 *
 * <p>The TypeScript build reads the same jar and the same expectation
 * ({@code exeris-codegen-ts/test/peers/peer-contract-jar-parity.spec.ts}), so the two readers
 * agree on the manifest floor, on which entries are read and on the entities and enums they find.
 * The jar is built from the files under {@code source/}, in the order of {@link #ENTRIES}, with
 * {@code java.util.zip.ZipOutputStream}, DEFLATE and entries stamped 2000-01-01;
 * {@link #theCheckedInJarIsWhatZipOutputStreamWritesFromTheSources} rebuilds it and compares it to
 * the checked-in file, so the fixture's origin is a test and not a claim. It holds besides the contract files an unrelated class entry, a {@code view_} file,
 * {@code events.json} and a file in a subdirectory of the contract directory, none of which is read.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Peer contract jar parity: PeerContractReader == contract/peer-contract/expected.json")
class PeerContractJarParityE2ETest {

    /** The jar's entries, in jar order; each is a file under {@code source/}. */
    private static final List<String> ENTRIES = List.of(
            "META-INF/MANIFEST.MF",
            "eu/acme/billing/Marker.class",
            "META-INF/exeris/contract/cap-manifest.json",
            "META-INF/exeris/contract/Zeta.json",
            "META-INF/exeris/contract/Order.json",
            "META-INF/exeris/contract/enum_Status.json",
            "META-INF/exeris/contract/enum_Kind.json",
            "META-INF/exeris/contract/view_Home.json",
            "META-INF/exeris/contract/events.json",
            "META-INF/exeris/contract/nested/Order.json");

    @Test
    @DisplayName("the checked-in jar is what ZipOutputStream writes from source/: same entries, same order, same bytes")
    void theCheckedInJarIsWhatZipOutputStreamWritesFromTheSources() throws IOException, URISyntaxException {
        Path dir = Paths.get(getClass().getResource("/contract/peer-contract/expected.json").toURI()).getParent();

        ByteArrayOutputStream rebuilt = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(rebuilt)) {
            for (String name : ENTRIES) {
                ZipEntry entry = new ZipEntry(name);
                entry.setTimeLocal(java.time.LocalDateTime.of(2000, 1, 1, 1, 0));
                zip.putNextEntry(entry);
                zip.write(Files.readAllBytes(dir.resolve("source").resolve(name)));
                zip.closeEntry();
            }
        }

        // Inflated bytes, not the DEFLATE stream: that differs between zlib builds.
        assertThat(entriesOf(Files.readAllBytes(dir.resolve("billing-contract.jar"))))
                .containsExactlyEntriesOf(entriesOf(rebuilt.toByteArray()));
        assertThat(new ArrayList<>(entriesOf(Files.readAllBytes(dir.resolve("billing-contract.jar"))).keySet()))
                .isEqualTo(ENTRIES);
    }

    @Test
    @DisplayName("the jar yields the manifest schema, composition version, entities and enums the contract file states")
    void readerMatchesTheContractFile() throws IOException, URISyntaxException {
        Path dir = Paths.get(getClass().getResource("/contract/peer-contract/expected.json").toURI()).getParent();
        JsonNode expected = new ObjectMapper().readTree(Files.readString(dir.resolve("expected.json")));

        PeerContract contract = new PeerContractReader().read("billing", dir.resolve("billing-contract.jar"));

        assertThat(contract.manifest().path("schemaVersion").asInt()).isEqualTo(expected.path("schemaVersion").asInt());
        assertThat(contract.compositionVersion()).isEqualTo(expected.path("compositionVersion").asText());
        assertThat(contract.entities()).extracting(f -> f.metadata().path("entityName").asText())
                .containsExactlyElementsOf(names(expected.path("entities")));
        assertThat(contract.enums()).extracting(f -> f.metadata().path("name").asText())
                .containsExactlyElementsOf(names(expected.path("enums")));
    }

    private static Map<String, String> entriesOf(byte[] jar) throws IOException {
        Map<String, String> entries = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new java.io.ByteArrayInputStream(jar))) {
            for (ZipEntry e = in.getNextEntry(); e != null; e = in.getNextEntry()) {
                entries.put(e.getName(), new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        return entries;
    }

    private static List<String> names(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false).map(JsonNode::asText).toList();
    }
}
