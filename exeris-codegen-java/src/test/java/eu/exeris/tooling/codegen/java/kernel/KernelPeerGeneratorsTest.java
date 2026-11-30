package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;
import eu.exeris.tooling.codegen.core.generator.GeneratedFile;
import eu.exeris.tooling.codegen.java.support.PeerModel;
import eu.exeris.tooling.codegen.java.support.PeerPackages;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KernelPeerGeneratorsTest {

    private static final String PEER = "billing";
    private static final String PEER_PACKAGE = "eu.acme.shop.peers.billing";

    private final KernelPeerTypeGenerator types = new KernelPeerTypeGenerator();
    private final KernelPeerClientGenerator clients = new KernelPeerClientGenerator();

    private Map<String, String> typeSources() {
        return byName(types.generate(PeerModel.of(PeerFixtures.billing(PEER)), PEER_PACKAGE));
    }

    private Map<String, String> clientSources() {
        return byName(clients.generate(PeerModel.of(PeerFixtures.billing(PEER)), PEER_PACKAGE));
    }

    private static Map<String, String> byName(List<GeneratedFile> files) {
        return files.stream().collect(Collectors.toMap(GeneratedFile::className, GeneratedFile::content));
    }

    @Test
    @DisplayName("an entity record carries the stored members, typed from the contract alone")
    void recordCarriesStoredMembers() {
        String invoice = typeSources().get("Invoice");

        assertThat(invoice).contains("package " + PEER_PACKAGE + ";")
                .contains("public record Invoice(")
                .contains("UUID id")
                .contains("String number")
                .contains("BigDecimal total")
                .contains("InvoiceStatus status")
                .contains("List<String> tags")
                .contains("Customer customer")
                .contains("@param number The invoice number")
                .doesNotContain("scan")
                .doesNotContain("eu.acme.billing.domain");
    }

    @Test
    @DisplayName("a type the contract names and does not publish is Object, and its Javadoc names it")
    void unpublishedTypeIsObject() {
        String invoice = typeSources().get("Invoice");

        assertThat(invoice).contains("Object address")
                .contains("the producer's type eu.acme.billing.Address");
    }

    @Test
    @DisplayName("an enum lists its constants in ordinal order")
    void enumConstantsInOrdinalOrder() {
        String status = typeSources().get("InvoiceStatus");

        assertThat(status).contains("public enum InvoiceStatus");
        assertThat(status.indexOf("OPEN")).isPositive().isLessThan(status.indexOf("PAID"));
    }

    @Test
    @DisplayName("a restApi=false entity has a type only when a typed entity refers to it")
    void unservedEntityIsTypedWhenReferenced() {
        Map<String, String> sources = typeSources();

        assertThat(sources).containsKeys("Invoice", "Customer", "InvoiceStatus").doesNotContainKey("Audit");
    }

    @Test
    @DisplayName("a client exists for each entity that serves an HTTP API, whatever internalClient says")
    void clientForServedEntitiesOnly() {
        assertThat(clientSources()).containsOnlyKeys("InvoiceClient");
    }

    @Test
    @DisplayName("a standalone saga of the contract gets neither a type nor a client")
    void standaloneSagaIsLeftOut() {
        PeerContract contract = new PeerContract(PEER, PeerFixtures.tree("{\"schemaVersion\":2}"),
                List.of(PeerFixtures.entity("Settlement", "{\"entityName\":\"Settlement\","
                        + "\"packageName\":\"eu.acme.billing\",\"restApi\":true,\"fields\":[],"
                        + "\"standaloneSaga\":true}")),
                List.of(), List.of());

        PeerModel model = PeerModel.of(contract);

        assertThat(model.entities()).isEmpty();
        assertThat(types.generate(model, PEER_PACKAGE)).isEmpty();
        assertThat(clients.generate(model, PEER_PACKAGE)).extracting(GeneratedFile::className)
                .doesNotContain("SettlementClient");
    }

    @Test
    @DisplayName("the client takes the web client and the authority, and defines no resolver")
    void clientTakesAnAuthority() {
        String client = clientSources().get("InvoiceClient");

        assertThat(client).contains("public InvoiceClient(KernelWebClient webClient, String authority)")
                .contains("webClient.withAuthority(authority)")
                .contains("Objects.requireNonNull(authority, \"authority\")")
                .doesNotContain("Resolver")
                .doesNotContain("ServiceResolver");
    }

    @Test
    @DisplayName("the client sends the verbs and paths of the local client")
    void clientSendsTheLocalVerbsAndPaths() {
        String peer = clientSources().get("InvoiceClient");
        String local = new KernelClientGenerator().generate(
                eu.exeris.sdk.sourcemodel.ast.DomainMetadata.builder("Invoice", "eu.acme.billing.domain")
                        .path("/invoices").restApi(true).internalClient(true).build()).content();

        for (String call : List.of(
                "client.get(BASE_PATH + \"/\" + id, Invoice.class)",
                "client.post(BASE_PATH, entity, Invoice.class)",
                "client.put(BASE_PATH + \"/\" + id, entity, Invoice.class)",
                "client.delete(BASE_PATH + \"/\" + id, Void.class)")) {
            assertThat(peer).contains(call);
            assertThat(local).contains(call);
        }
        assertThat(peer).contains("BASE_PATH = \"/invoices\"")
                .contains("client.get(BASE_PATH + \"?\" + \"page=\" + page + \"&size=\" + size, Page.class)");
        assertThat(local).contains("BASE_PATH = \"/invoices\"");
    }

    @Test
    @DisplayName("the same contract gives the same bytes")
    void emissionIsDeterministic() {
        PeerModel model = PeerModel.of(PeerFixtures.billing(PEER));

        List<String> first = types.generate(model, PEER_PACKAGE).stream().map(GeneratedFile::content).toList();
        List<String> second = types.generate(model, PEER_PACKAGE).stream().map(GeneratedFile::content).toList();

        assertThat(first).isNotEmpty().isEqualTo(second);
        assertThat(clients.generate(model, PEER_PACKAGE).stream().map(GeneratedFile::content).toList())
                .isNotEmpty()
                .isEqualTo(clients.generate(model, PEER_PACKAGE).stream().map(GeneratedFile::content).toList());
    }

    @Test
    @DisplayName("a type named like the client of a served entity is refused, naming the peer")
    void typeNamedLikeAClientIsRefused() {
        PeerContract clash = new PeerContract(PEER, PeerFixtures.tree("{\"schemaVersion\":2}"),
                List.of(PeerFixtures.entity("Invoice", "{\"entityName\":\"Invoice\",\"packageName\":\"a.domain\","
                                + "\"fields\":[]}"),
                        PeerFixtures.entity("InvoiceClient", "{\"entityName\":\"InvoiceClient\","
                                + "\"packageName\":\"a.domain\",\"fields\":[]}")),
                List.of(), List.of());

        assertThatThrownBy(() -> PeerModel.of(clash)).isInstanceOf(PeerContractException.class)
                .hasMessageContaining("peer '" + PEER + "'").hasMessageContaining("both named 'InvoiceClient'");
    }

    @Test
    @DisplayName("two types of one peer that share a simple name are refused, naming the peer")
    void sharedSimpleNameIsRefused() {
        PeerContract clash = new PeerContract(PEER, PeerFixtures.tree("{\"schemaVersion\":2}"),
                List.of(PeerFixtures.entity("Status", "{\"entityName\":\"Status\",\"packageName\":\"a.domain\","
                        + "\"fields\":[]}")),
                List.of(new PeerContract.File("enum_Status.json", "b.Status", PeerFixtures.tree(
                        "{\"name\":\"Status\",\"qualifiedName\":\"b.Status\",\"values\":[]}"))),
                List.of());

        assertThatThrownBy(() -> PeerModel.of(clash)).isInstanceOf(PeerContractException.class)
                .hasMessageContaining("peer '" + PEER + "'").hasMessageContaining("both named 'Status'");
    }

    @Test
    @DisplayName("a segment is the name lowercased with its hyphens removed")
    void segmentRule() {
        assertThat(PeerPackages.segment("Billing-Core")).isEqualTo("billingcore");
        assertThat(PeerPackages.packageName("eu.acme.shop", PEER)).isEqualTo(PEER_PACKAGE);
    }

    @Test
    @DisplayName("a keyword, a literal or a non-identifier segment is refused")
    void unusableSegmentsAreRefused() {
        for (String name : List.of("class", "true", "null", "int", "9lives", "a.b", "")) {
            assertThatThrownBy(() -> PeerPackages.segment(name)).as(name)
                    .isInstanceOf(PeerContractException.class).hasMessageContaining("peer '" + name + "'");
        }
    }

    @Test
    @DisplayName("two peers whose segments are equal are refused")
    void equalSegmentsAreRefused() {
        List<PeerContract> peers = List.of(PeerFixtures.billing("my-peer"), PeerFixtures.billing("mypeer"));

        assertThatThrownBy(() -> PeerPackages.requireDistinctSegments(peers))
                .isInstanceOf(PeerContractException.class)
                .hasMessageContaining("segment 'mypeer'");
        assertThat(peers.stream().map(PeerContract::name).collect(Collectors.toMap(Function.identity(),
                PeerPackages::segment))).hasSize(2);
    }
}
