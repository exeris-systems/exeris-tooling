package eu.exeris.tooling.codegen.java.kernel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.tooling.codegen.core.DomainMetadataDefaults;
import eu.exeris.tooling.codegen.core.contract.PeerContract;

import java.io.IOException;
import java.util.List;

/** A peer contract built from inline JSON, shaped as the processor writes it. */
final class PeerFixtures {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    static final String BILLING_PACKAGE = "eu.acme.billing.domain";

    private PeerFixtures() {
    }

    static PeerContract billing(String name) {
        return new PeerContract(name, tree("{\"schemaVersion\":2}"),
                List.of(
                        entity("Invoice", "{\"entityName\":\"Invoice\",\"packageName\":\"" + BILLING_PACKAGE
                                + "\",\"path\":\"/invoices\",\"restApi\":true,\"fields\":["
                                + "{\"name\":\"id\",\"type\":\"java.util.UUID\"},"
                                + "{\"name\":\"number\",\"type\":\"java.lang.String\",\"required\":true,"
                                + "\"description\":\"The invoice number\"},"
                                + "{\"name\":\"total\",\"type\":\"java.math.BigDecimal\"},"
                                + "{\"name\":\"status\",\"type\":\"" + BILLING_PACKAGE + ".InvoiceStatus\"},"
                                + "{\"name\":\"tags\",\"type\":\"java.util.List<java.lang.String>\"},"
                                + "{\"name\":\"customer\",\"type\":\"" + BILLING_PACKAGE + ".Customer\"},"
                                + "{\"name\":\"address\",\"type\":\"eu.acme.billing.Address\"},"
                                + "{\"name\":\"scan\",\"type\":\"byte[]\",\"blob\":{\"maxBytes\":10}}]}"),
                        entity("Customer", "{\"entityName\":\"Customer\",\"packageName\":\"" + BILLING_PACKAGE
                                + "\",\"path\":\"/customers\",\"restApi\":false,\"fields\":["
                                + "{\"name\":\"id\",\"type\":\"java.util.UUID\"},"
                                + "{\"name\":\"name\",\"type\":\"String\"}]}"),
                        entity("Audit", "{\"entityName\":\"Audit\",\"packageName\":\"" + BILLING_PACKAGE
                                + "\",\"restApi\":false,\"fields\":[{\"name\":\"id\",\"type\":\"java.util.UUID\"}]}")),
                List.of(new PeerContract.File("enum_InvoiceStatus.json", BILLING_PACKAGE + ".InvoiceStatus",
                        tree("{\"name\":\"InvoiceStatus\",\"qualifiedName\":\"" + BILLING_PACKAGE
                                + ".InvoiceStatus\",\"packageName\":\"" + BILLING_PACKAGE + "\",\"values\":["
                                + "{\"name\":\"PAID\",\"ordinal\":1},{\"name\":\"OPEN\",\"ordinal\":0}]}"))),
                List.of());
    }

    static PeerContract.File entity(String name, String json) {
        JsonNode node = tree(json);
        DomainMetadataDefaults.applyAbsentKeyDefaults(node);
        return new PeerContract.File(name + ".json", BILLING_PACKAGE + "." + name, node);
    }

    static JsonNode tree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
