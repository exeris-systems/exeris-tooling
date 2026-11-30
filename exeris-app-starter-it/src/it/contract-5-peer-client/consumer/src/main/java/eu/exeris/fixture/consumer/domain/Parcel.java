package eu.exeris.fixture.consumer.domain;

import eu.exeris.sdk.annotation.ExerisDomain;
import eu.exeris.sdk.annotation.Field;

import java.util.UUID;

/** The consumer's own entity; it places the peer's generated types in the consumer's base package. */
@ExerisDomain(module = "parcels", path = "/parcels")
public class Parcel {

    private UUID id;

    @Field(label = "Label", required = true)
    private String label;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }
}
