package eu.exeris.fixture.kernelreq;

import eu.exeris.kernel.spi.persistence.TransactionalExecutor;
import eu.exeris.sdk.annotation.capability.CapabilityModule;
import eu.exeris.sdk.annotation.capability.Requires;

/** Declares a version range on a kernel requirement, which the build refuses. */
@CapabilityModule
@Requires(service = TransactionalExecutor.class, versionRange = "[1.0,2.0)")
public class LedgerModule {
}
