package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.contract.PeerContractException;
import eu.exeris.tooling.codegen.java.support.PeerEventSubscriber;
import eu.exeris.tooling.codegen.java.support.PeerModel;
import eu.exeris.tooling.codegen.java.support.PeerPackages;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A peer event subscriber as {@code RuntimeComponents} and {@code RuntimeLifecycle} see it
 * (ADR-115 obligation 13): the accessor it is built through, its class, and whether the lifecycle
 * subscribes it at boot.
 *
 * <p>The accessor is {@code <segment>Peer<Entity>EventSubscriber}, where the segment is the peer
 * package's last name. Two subscribers with one accessor are refused.
 *
 * @param accessor     the {@code RuntimeComponents} accessor, lower-camel
 * @param packageName  the package of the subscriber class
 * @param className    the simple name of the subscriber class
 * @param scoped       whether it subscribes once per isolation key, and so is left to the application
 * @param needsCodec   whether an event decodes a payload
 * @since 0.12
 */
public record PeerSubscriberComponent(String accessor, String packageName, String className, boolean scoped,
                                      boolean needsCodec) {

    /**
     * Lists the subscribers of the declared peers, in peer order, then entity order.
     *
     * @param peers       the bound peers, sorted by declared name
     * @param basePackage the build's base package
     * @param domains     the build's entities, whose own subscribers take accessors of their own
     * @return the components; empty when no peer lists an event
     * @throws PeerContractException naming the peer, when two subscribers get one accessor
     */
    public static List<PeerSubscriberComponent> of(List<PeerModel> peers, String basePackage,
                                                   List<DomainMetadata> domains) {
        List<PeerSubscriberComponent> components = new ArrayList<>();
        Map<String, String> seen = new HashMap<>();
        for (DomainMetadata domain : domains) {
            if (domain.hasEvents()) {
                String entity = domain.entityName();
                seen.put(Character.toLowerCase(entity.charAt(0)) + entity.substring(1) + PeerEventSubscriber.SUFFIX,
                        "an event subscriber of this build");
            }
        }
        for (PeerModel peer : peers) {
            String packageName = PeerPackages.packageName(basePackage, peer.peer());
            String segment = PeerPackages.segment(peer.peer());
            for (PeerEventSubscriber subscriber : peer.subscribers()) {
                String entity = subscriber.entity().entityName();
                String accessor = segment + "Peer" + entity + PeerEventSubscriber.SUFFIX;
                String first = seen.putIfAbsent(accessor, "peer '" + peer.peer() + "'");
                if (first != null) {
                    throw new PeerContractException(peer.peer(), "its event subscriber for " + entity
                            + " would be built through the accessor '" + accessor + "', which " + first
                            + " already uses");
                }
                components.add(new PeerSubscriberComponent(accessor, packageName, subscriber.className(),
                        subscriber.scoped(), subscriber.needsCodec()));
            }
        }
        return List.copyOf(components);
    }
}
