package eu.exeris.fixture.launch.domain;

import eu.exeris.sdk.annotation.ExerisDomain;
import eu.exeris.sdk.annotation.Field;

import java.util.UUID;

/** The one entity of the application whose generated {@code Application} the fixture starts. */
@ExerisDomain(module = "gadgets", path = "/gadgets")
public class Gadget {

    private UUID id;

    @Field(label = "Name", required = true)
    private String name;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
