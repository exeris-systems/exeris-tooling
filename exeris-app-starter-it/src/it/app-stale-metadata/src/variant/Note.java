package eu.exeris.fixture.stale.domain;

import eu.exeris.sdk.annotation.ExerisDomain;
import eu.exeris.sdk.annotation.Field;

import java.util.UUID;

/** The fixture's entity; {@code rank} is a {@code Integer}, as the {@code change-type} profile leaves it. */
@ExerisDomain(module = "notes", path = "/notes")
public class Note {

    private UUID id;

    @Field(label = "Rank", required = true, filterable = true)
    private Integer rank;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public Integer getRank() {
        return rank;
    }

    public void setRank(Integer rank) {
        this.rank = rank;
    }
}
