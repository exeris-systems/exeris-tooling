package eu.exeris.fixture.ledgers.domain;

import eu.exeris.sdk.annotation.ExerisDomain;
import eu.exeris.sdk.annotation.Field;
import eu.exeris.sdk.annotation.RouteAccess;
import eu.exeris.sdk.annotation.Validation;
import eu.exeris.sdk.annotation.system.TenantId;

import java.util.UUID;

/**
 * A TENANT entity whose routes demand an identity, so the build boots its generated integration
 * tests on PostgreSQL and emits the isolation and row-level-security tests.
 */
@ExerisDomain(module = "ledgers", path = "/ledgers", dataScope = ExerisDomain.DataScope.TENANT)
@RouteAccess(RouteAccess.Level.AUTHENTICATED)
public class Ledger {

    private UUID id;

    @Field(label = "Name", required = true)
    @Validation(minLength = 2, maxLength = 40)
    private String name;

    @Field(label = "Tenant")
    @TenantId
    private UUID tenantId;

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

    public UUID getTenantId() {
        return tenantId;
    }

    public void setTenantId(UUID tenantId) {
        this.tenantId = tenantId;
    }
}
