package eu.exeris.e2e.codegen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractReader;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.java.kernel.KernelPeerClientGenerator;
import eu.exeris.tooling.codegen.java.support.PeerModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The contract directory {@code contract/peer-client/}, read by the Java peer client generator and
 * held against {@code expected.json}.
 *
 * <p>The TypeScript build reads the same directory and the same expectation
 * ({@code exeris-codegen-ts/test/generators/api/peer-client-parity.spec.ts}), so the two peer
 * clients exist for the same entities, request the same path and send the same verb for each
 * operation, and a rule that one side changes alone fails the other.
 */
@Tag("e2e")
@Tag("codegen")
@DisplayName("Peer client parity: the Java peer client == contract/peer-client/expected.json")
class PeerClientParityE2ETest {

    private static final String PACKAGE = "eu.acme.shop.peers.billing";

    @Test
    @DisplayName("a client exists for each entity that serves an HTTP API and for no other")
    void clientsExistForServedEntitiesOnly() throws Exception {
        JsonNode expected = expected();

        assertThat(clients().keySet()).containsExactlyElementsOf(names(expected.get("clients").fieldNames()));
        for (JsonNode without : expected.get("withoutClient")) {
            assertThat(clients()).doesNotContainKey(without.asText() + "Client");
        }
    }

    @Test
    @DisplayName("each client requests the stated path and sends the stated verb for each operation")
    void clientsSendTheStatedVerbsAndPaths() throws Exception {
        JsonNode expected = expected();

        for (Map.Entry<String, String> client : clients().entrySet()) {
            String entity = client.getKey().substring(0, client.getKey().length() - "Client".length());
            assertThat(client.getValue()).contains("BASE_PATH = \"" + expected.get("clients").get(entity).asText() + "\"");
            for (Iterator<Map.Entry<String, JsonNode>> it = expected.get("verbs").fields(); it.hasNext();) {
                Map.Entry<String, JsonNode> verb = it.next();
                assertThat(client.getValue()).as(verb.getKey()).contains("client." + verb.getValue().asText() + "(");
            }
        }
    }

    private static Map<String, String> clients() throws URISyntaxException {
        PeerContract contract = new PeerContractReader().read("billing", directory());
        Map<String, String> clients = new TreeMap<>();
        for (GeneratedFile file : new KernelPeerClientGenerator().generate(PeerModel.of(contract), PACKAGE)) {
            clients.put(file.className(), file.content());
        }
        return clients;
    }

    private static JsonNode expected() throws IOException, URISyntaxException {
        return new ObjectMapper().readTree(directory().resolve("expected.json").toFile());
    }

    private static Path directory() throws URISyntaxException {
        return Paths.get(PeerClientParityE2ETest.class.getResource("/contract/peer-client/expected.json").toURI())
                .getParent();
    }

    private static List<String> names(Iterator<String> iterator) {
        List<String> names = new ArrayList<>();
        iterator.forEachRemaining(name -> names.add(name + "Client"));
        return names;
    }
}
