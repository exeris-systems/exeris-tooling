package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.DataScope;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;
import eu.exeris.tooling.codegen.java.support.PeerEventSubscriber;
import eu.exeris.tooling.codegen.java.support.PeerEvents;
import eu.exeris.tooling.codegen.java.support.PeerModel;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Peer events: the entries a consumer lists, and the subscribers they give (ADR-115 obligations 3, 5, 7)")
class PeerEventsTest {

    private static PeerContract shipping(String... listed) {
        return PeerFixtures.shipping("shipping", List.of(listed));
    }

    private static PeerContract withEvents(String eventsJson, String... listed) {
        return PeerFixtures.shipping("shipping", List.of(listed), eventsJson);
    }

    @Test
    @DisplayName("a listed name selects its entries, and a name listed twice is read once")
    void listedNameSelectsItsEntries() {
        PeerContract contract = shipping("ShipmentHeldEvent", "ParcelLostEvent", "ShipmentHeldEvent");

        assertThat(contract.listed()).containsExactly("ParcelLostEvent", "ShipmentHeldEvent");
        assertThat(PeerEvents.selected(contract)).extracting(PeerEvents.Entry::name)
                .containsExactly("ParcelLostEvent", "ShipmentHeldEvent");
    }

    @Test
    @DisplayName("a listed name selects every entry that carries it, and the entries keep their own specs")
    void listedNameSelectsEveryEntryWithThatName() {
        PeerContract contract = withEvents("""
                {"schemaVersion":1,"events":[
                  {"entity":"eu.acme.shipping.domain.Parcel","name":"MovedEvent","ordinal":1,"persistent":true,
                   "ordered":true,"topic":"a","payload":[],"dataScope":"TENANT","ownerField":"tenantId"},
                  {"entity":"eu.acme.shipping.domain.Shipment","name":"MovedEvent","ordinal":2,"persistent":true,
                   "ordered":true,"topic":"b","payload":[],"dataScope":"GLOBAL"}]}""", "MovedEvent");

        assertThat(PeerEvents.selected(contract)).extracting(PeerEvents.Entry::entity, PeerEvents.Entry::ordinal)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("eu.acme.shipping.domain.Parcel", 1),
                        org.assertj.core.groups.Tuple.tuple("eu.acme.shipping.domain.Shipment", 2));
        assertThat(PeerModel.of(contract).subscribers()).extracting(PeerEventSubscriber::className)
                .containsExactly("ParcelEventSubscriber", "ShipmentEventSubscriber");
    }

    @Test
    @DisplayName("persistent and ordered come from the recorded entry")
    void flagsComeFromTheEntry() {
        PeerEvents.Entry entry = PeerEvents.selected(shipping("ShipmentDispatchedEvent")).getFirst();

        assertThat(entry.persistent()).isTrue();
        assertThat(entry.ordered()).isFalse();
        assertThat(entry.topic()).isEqualTo("shipments.dispatched");
        assertThat(entry.ordinal()).isEqualTo(21);
    }

    @Test
    @DisplayName("a payload element that names no field, or whose type or format differs, is left out of the record")
    void untypedElementsAreLeftOut() {
        PeerEventSubscriber shipment = PeerModel.of(shipping("ShipmentDispatchedEvent")).subscribers().getFirst();
        PeerEventSubscriber.Event event = shipment.events().getFirst();

        assertThat(event.components()).extracting(c -> c.element().name()).containsExactly("ref", "weight", "dest");
        assertThat(event.leftOut()).extracting(PeerEvents.Element::name).containsExactly("carrier", "ref2");
        assertThat(event.leftOut().getFirst().describe()).isEqualTo("carrier (string)");
        assertThat(event.leftOut().get(1).describe()).isEqualTo("ref2 (integer, int32)");
    }

    @Test
    @DisplayName("an element whose type differs from its field's is left out although the name is the field's")
    void retypedElementIsLeftOut() {
        PeerContract contract = withEvents("""
                {"schemaVersion":1,"events":[
                  {"entity":"eu.acme.shipping.domain.Shipment","name":"RetypedEvent","ordinal":5,"persistent":true,
                   "ordered":true,"topic":"t","dataScope":"GLOBAL",
                   "payload":[{"name":"ref","type":"integer"},{"name":"weight","type":"number","format":"double"}]}]}""",
                "RetypedEvent");

        PeerEventSubscriber.Event event = PeerModel.of(contract).subscribers().getFirst().events().getFirst();

        assertThat(event.hasRecord()).isFalse();
        assertThat(event.leftOut()).extracting(PeerEvents.Element::name).containsExactly("ref", "weight");
    }

    @Test
    @DisplayName("an event with no typed element has no payload record")
    void noTypedElementNoRecord() {
        PeerEventSubscriber parcel = PeerModel.of(shipping("ParcelLostEvent")).subscribers().getFirst();

        assertThat(parcel.events().getFirst().hasRecord()).isFalse();
        assertThat(parcel.needsCodec()).isFalse();
        assertThat(parcel.scoped()).isTrue();
        assertThat(parcel.dataScope()).isEqualTo(DataScope.TENANT);
        assertThat(parcel.ownerField()).isEqualTo("tenantId");
    }

    @Test
    @DisplayName("unknown members at every level are ignored")
    void unknownMembersAreIgnored() {
        PeerEvents.Entry entry = PeerEvents.selected(shipping("ShipmentDispatchedEvent")).getFirst();

        assertThat(entry.payload()).hasSize(5);
        assertThat(entry.name()).isEqualTo("ShipmentDispatchedEvent");
    }

    @Test
    @DisplayName("a payload element names the entity's own fields, so an entity only a payload names gets a type")
    void entityNamedByAPayloadIsTyped() {
        PeerModel model = PeerModel.of(shipping("ShipmentDispatchedEvent"));

        assertThat(model.typed()).extracting(e -> e.entityName()).containsExactly("Address");
        assertThat(PeerModel.of(shipping()).typed()).isEmpty();
    }

    @Test
    @DisplayName("a selected entry that lacks a member the subscriber needs is refused, naming the peer and the event")
    void incompleteEntryIsRefused() {
        for (String missing : List.of("\"ordinal\":1,", "\"topic\":\"t\",", "\"persistent\":true,",
                "\"dataScope\":\"GLOBAL\",")) {
            String entry = ("{\"entity\":\"eu.acme.shipping.domain.Shipment\",\"name\":\"HeldEvent\",\"ordinal\":1,"
                    + "\"persistent\":true,\"ordered\":true,\"topic\":\"t\",\"dataScope\":\"GLOBAL\","
                    + "\"payload\":[]}").replace(missing, "");
            PeerContract contract = withEvents("{\"schemaVersion\":1,\"events\":[" + entry + "]}", "HeldEvent");

            assertThatThrownBy(() -> PeerEvents.selected(contract)).as(missing)
                    .isInstanceOf(PeerContractException.class)
                    .hasMessageContaining("peer 'shipping'").hasMessageContaining("'HeldEvent'");
        }
    }

    @Test
    @DisplayName("an entry whose entity the contract does not publish is refused")
    void unknownEntityIsRefused() {
        PeerContract contract = withEvents("""
                {"schemaVersion":1,"events":[
                  {"entity":"eu.acme.other.Thing","name":"HeldEvent","ordinal":1,"persistent":true,"ordered":true,
                   "topic":"t","payload":[],"dataScope":"GLOBAL"}]}""", "HeldEvent");

        assertThatThrownBy(() -> PeerModel.of(contract)).isInstanceOf(PeerContractException.class)
                .hasMessageContaining("peer 'shipping'").hasMessageContaining("eu.acme.other.Thing");
    }

    @Test
    @DisplayName("entries of one entity that disagree on the data scope are refused")
    void disagreeingScopesAreRefused() {
        PeerContract contract = withEvents("""
                {"schemaVersion":1,"events":[
                  {"entity":"eu.acme.shipping.domain.Parcel","name":"AEvent","ordinal":1,"persistent":true,
                   "ordered":true,"topic":"t","payload":[],"dataScope":"TENANT","ownerField":"tenantId"},
                  {"entity":"eu.acme.shipping.domain.Parcel","name":"BEvent","ordinal":2,"persistent":true,
                   "ordered":true,"topic":"u","payload":[],"dataScope":"GLOBAL"}]}""", "AEvent", "BEvent");

        assertThatThrownBy(() -> PeerModel.of(contract)).isInstanceOf(PeerContractException.class)
                .hasMessageContaining("peer 'shipping'").hasMessageContaining("disagree");
    }

    @Test
    @DisplayName("an event name that is not a Java identifier is refused, as it lands in a method name")
    void eventNameMustBeAnIdentifier() {
        PeerContract contract = withEvents("""
                {"schemaVersion":1,"events":[
                  {"entity":"eu.acme.shipping.domain.Parcel","name":"A-Event","ordinal":1,"persistent":true,
                   "ordered":true,"topic":"t","payload":[],"dataScope":"GLOBAL"}]}""", "A-Event");

        assertThatThrownBy(() -> PeerEvents.selected(contract)).isInstanceOf(PeerContractException.class)
                .hasMessageContaining("is not a Java identifier");
    }

    @Test
    @DisplayName("a subscriber named like a type of its peer is refused")
    void subscriberNameClashIsRefused() {
        PeerContract base = shipping("ShipmentHeldEvent");
        List<PeerContract.File> entities = new java.util.ArrayList<>(base.entities());
        entities.add(PeerFixtures.entity("ShipmentEventSubscriber", "{\"entityName\":\"ShipmentEventSubscriber\","
                + "\"packageName\":\"" + PeerFixtures.SHIPPING_PACKAGE + "\",\"restApi\":true,\"fields\":[]}"));
        PeerContract clash = new PeerContract(base.name(), base.manifest(), entities, base.enums(), base.warnings(),
                base.events(), base.listed());

        assertThatThrownBy(() -> PeerModel.of(clash)).isInstanceOf(PeerContractException.class)
                .hasMessageContaining("peer 'shipping'").hasMessageContaining("both named 'ShipmentEventSubscriber'");
    }

    @Test
    @DisplayName("a peer that lists nothing has no subscriber, whatever its events.json holds")
    void nothingListedNothingSubscribed() {
        PeerContract contract = PeerFixtures.shipping("shipping", List.of());

        assertThat(PeerEvents.selected(contract)).isEmpty();
        assertThat(PeerModel.of(contract).subscribers()).isEmpty();
    }
}
