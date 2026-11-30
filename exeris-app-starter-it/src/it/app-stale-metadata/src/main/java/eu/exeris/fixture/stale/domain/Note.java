package eu.exeris.fixture.stale.domain;

import eu.exeris.sdk.annotation.ExerisDomain;
import eu.exeris.sdk.annotation.Field;

import java.util.UUID;

/** The fixture's entity; {@code rank} is a {@code String} until the {@code change-type} profile runs. */
@ExerisDomain(module = "notes", path = "/notes")
public class Note {

    private UUID id;

    @Field(label = "Rank", required = true, filterable = true)
    private String rank;

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getRank() {
        return rank;
    }

    public void setRank(String rank) {
        this.rank = rank;
    }
}
