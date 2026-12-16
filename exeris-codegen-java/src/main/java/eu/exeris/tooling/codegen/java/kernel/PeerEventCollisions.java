package eu.exeris.tooling.codegen.java.kernel;

import eu.exeris.sdk.sourcemodel.ast.DomainEventMetadata;
import eu.exeris.sdk.sourcemodel.ast.DomainMetadata;
import eu.exeris.tooling.codegen.core.contract.PeerContract;
import eu.exeris.tooling.codegen.java.support.KernelEventSupport;
import eu.exeris.tooling.codegen.java.support.PeerEvents;
import eu.exeris.tooling.codegen.java.support.PeerModel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Refuses, before anything is written, events that the engine cannot register together
 * (ADR-115 obligation 6).
 *
 * <p>The kernel routes a delivered event by its ordinal and refuses a registration of two names
 * under one ordinal, or of one name with two specifications. The ordinal this repository derives
 * is a hash of the entity's simple name and the event name, so two services with an entity of one
 * name and an event of one name produce the same ordinal.
 *
 * <p>The checked set is the build's own events, every listed peer event, and every other event of
 * a peer that shares a topic with a listed event of that peer, because the binding consumes the
 * topic whole. Two members whose origin or name differ and whose ordinal is one are refused, and so
 * are two members with one name and different specifications. A build that lists no peer event is
 * not checked.
 *
 * @since 0.12
 */
public final class PeerEventCollisions {

    /** The origin of the build's own events. */
    static final String OWN = "this build";

    private PeerEventCollisions() {
    }

    /** One event of the checked set. */
    private record Member(String origin, String entity, String name, int ordinal, boolean persistent,
                          boolean ordered, String topic) {

        /** The specification the engine compares, without the entity. */
        String spec() {
            return ordinal + "/" + persistent + "/" + ordered + "/" + topic;
        }

        String describe() {
            return "event '" + name + "' of " + origin + " (entity " + entity + ", ordinal " + ordinal
                    + ", topic " + (topic == null ? "none" : "'" + topic + "'") + ")";
        }
    }

    /**
     * Checks the build's events against the events its peers list.
     *
     * @param own   the build's entities
     * @param peers the declared peers' contracts
     * @throws PeerEventCollisionException ({@code EXT-PLUG-2009}) when two members collide
     */
    public static void require(List<DomainMetadata> own, List<PeerContract> peers) {
        List<Member> members = new ArrayList<>();
        boolean listed = false;
        for (PeerContract peer : peers) {
            List<PeerEvents.Entry> selected = PeerEvents.selected(peer);
            listed |= !selected.isEmpty();
            for (PeerEvents.Entry entry : selected) {
                members.add(new Member(origin(peer), entry.entity(), entry.name(), entry.ordinal(),
                        entry.persistent(), entry.ordered(), entry.topic()));
            }
            for (PeerEvents.Spec spec : PeerEvents.sharingTopic(peer, selected)) {
                members.add(new Member(origin(peer), spec.entity(), spec.name(), spec.ordinal(), spec.persistent(),
                        spec.ordered(), spec.topic()));
            }
        }
        if (!listed) {
            return;
        }
        for (DomainMetadata domain : own) {
            if (!domain.hasEvents()) {
                continue;
            }
            for (DomainEventMetadata event : domain.events()) {
                String name = KernelEventSupport.eventName(event, domain.entityName());
                members.add(new Member(OWN, PeerModel.qualifiedName(domain), name,
                        KernelEventSupport.ordinal(domain.entityName(), name), true, true,
                        KernelEventSupport.declaredTopic(event)));
            }
        }
        members.sort(Comparator.comparing((Member m) -> !OWN.equals(m.origin())).thenComparing(Member::origin)
                .thenComparing(Member::entity).thenComparing(Member::name));
        for (int i = 0; i < members.size(); i++) {
            for (int j = i + 1; j < members.size(); j++) {
                check(members.get(i), members.get(j));
            }
        }
    }

    private static String origin(PeerContract peer) {
        return "peer '" + peer.name() + "'";
    }

    private static void check(Member a, Member b) {
        boolean sameOrigin = a.origin().equals(b.origin());
        boolean sameName = a.name().equals(b.name());
        if (a.ordinal() == b.ordinal() && !(sameOrigin && sameName)) {
            throw new PeerEventCollisionException(a.describe() + " and " + b.describe() + " share the ordinal "
                    + a.ordinal() + ", and the engine routes a delivered event by its ordinal. The ordinal is a "
                    + "hash of the entity's simple name and the event name: rename the entity or the event on "
                    + "one side to change it, or leave the event out of the peer's list");
        }
        if (sameName && !Objects.equals(a.spec(), b.spec())) {
            throw new PeerEventCollisionException(a.describe() + " and " + b.describe() + " register one name "
                    + "with different specifications, and the engine refuses that. Rename the entity or the "
                    + "event on one side to change the ordinal, or leave the event out of the peer's list");
        }
    }
}
