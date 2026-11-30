package eu.exeris.fixture.kernelreq;

import eu.exeris.kernel.spi.persistence.TransactionalExecutor;
import eu.exeris.sdk.annotation.capability.CapabilityModule;
import eu.exeris.sdk.annotation.capability.Requires;

/** Needs the kernel's transactional executor to start, and says so without {@code optional}. */
@CapabilityModule
@Requires(service = TransactionalExecutor.class)
public class LedgerModule {
}
