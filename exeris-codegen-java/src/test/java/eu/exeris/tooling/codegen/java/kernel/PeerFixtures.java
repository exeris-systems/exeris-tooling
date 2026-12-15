package eu.exeris.tooling.codegen.java.kernel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import eu.exeris.tooling.codegen.core.DomainMetadataDefaults;
import eu.exeris.tooling.codegen.core.contract.PeerContract;

import java.io.IOException;
import java.util.List;

/** A peer contract built from inline JSON, shaped as the processor writes it. */
public final class PeerFixtures {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static final String BILLING_PACKAGE = "eu.acme.billing.domain";

    private PeerFixtures() {
    }

    public static PeerContract billing(String name) {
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

    public static final String SHIPPING_PACKAGE = "eu.acme.shipping.domain";

    /**
     * A peer with events: a {@code GLOBAL} entity with {@code restApi = false} whose payload names
     * another entity with {@code restApi = false}, and a {@code TENANT} entity.
     */
    public static PeerContract shipping(String name, List<String> listed) {
        return shipping(name, listed, SHIPPING_EVENTS);
    }

    /** {@link #shipping(String, List)} with the {@code events.json} given. */
    public static PeerContract shipping(String name, List<String> listed, String eventsJson) {
        return new PeerContract(name, tree("{\"schemaVersion\":2}"),
                List.of(
                        shippingEntity("Shipment", "GLOBAL", "{\"name\":\"ref\",\"type\":\"java.lang.String\"},"
                                + "{\"name\":\"weight\",\"type\":\"java.math.BigDecimal\"},"
                                + "{\"name\":\"dest\",\"type\":\"" + SHIPPING_PACKAGE + ".Address\"}"),
                        shippingEntity("Address", "GLOBAL", "{\"name\":\"street\",\"type\":\"String\"}"),
                        shippingEntity("Parcel", "TENANT", "{\"name\":\"code\",\"type\":\"String\"},"
                                + "{\"name\":\"tenantId\",\"type\":\"java.util.UUID\"}")),
                List.of(), List.of(), tree(eventsJson), listed);
    }

    private static PeerContract.File shippingEntity(String entity, String scope, String fields) {
        JsonNode node = tree("{\"entityName\":\"" + entity + "\",\"packageName\":\"" + SHIPPING_PACKAGE
                + "\",\"path\":\"/" + entity.toLowerCase() + "s\",\"restApi\":false,\"dataScope\":\"" + scope
                + "\",\"fields\":[{\"name\":\"id\",\"type\":\"java.util.UUID\"}," + fields + "]}");
        DomainMetadataDefaults.applyAbsentKeyDefaults(node);
        return new PeerContract.File(entity + ".json", SHIPPING_PACKAGE + "." + entity, node);
    }

    /** The events of {@link #shipping}, shaped as {@code EventsContract} writes them. */
    public static final String SHIPPING_EVENTS = """
            {"schemaVersion":1,"events":[
              {"entity":"eu.acme.shipping.domain.Parcel","name":"ParcelDeliveredEvent","ordinal":11,
               "persistent":true,"ordered":true,"topic":"parcels.delivered","contentType":"application/json",
               "payload":[{"name":"tenantId","type":"string","format":"uuid"},{"name":"code","type":"string"}],
               "dataScope":"TENANT","ownerField":"tenantId"},
              {"entity":"eu.acme.shipping.domain.Parcel","name":"ParcelLostEvent","ordinal":12,
               "persistent":true,"ordered":true,"topic":"ParcelLostEvent","contentType":"application/json",
               "payload":[],"dataScope":"TENANT","ownerField":"tenantId"},
              {"entity":"eu.acme.shipping.domain.Shipment","name":"ShipmentDispatchedEvent","ordinal":21,
               "persistent":true,"ordered":false,"topic":"shipments.dispatched","contentType":"application/json",
               "payload":[{"name":"ref","type":"string"},{"name":"weight","type":"number"},
                          {"name":"dest","type":"string"},
                          {"name":"carrier","type":"string"},{"name":"ref2","type":"integer","format":"int32"}],
               "dataScope":"GLOBAL","later":{"x":1}},
              {"entity":"eu.acme.shipping.domain.Shipment","name":"ShipmentHeldEvent","ordinal":22,
               "persistent":true,"ordered":true,"topic":"shipments.dispatched","contentType":"application/json",
               "payload":[{"name":"ref","type":"string"}],"dataScope":"GLOBAL"},
              {"entity":"eu.acme.shipping.domain.Shipment","name":"ShipmentDroppedEvent","ordinal":23,
               "persistent":true,"ordered":true,"topic":"shipments.dropped","contentType":"application/json",
               "payload":[],"dataScope":"GLOBAL"}]}
            """;

    public static PeerContract.File entity(String name, String json) {
        JsonNode node = tree(json);
        DomainMetadataDefaults.applyAbsentKeyDefaults(node);
        return new PeerContract.File(name + ".json", BILLING_PACKAGE + "." + name, node);
    }

    public static JsonNode tree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (IOException e) {
            throw new IllegalArgumentException(e);
        }
    }
}
