---
title: "0.12.0 migration step: a @Requires on a kernel SPI type is satisfied by the kernel"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### A `@Requires` on a kernel SPI type is satisfied by the kernel

A `@Requires` whose service is a type in `eu.exeris.kernel.spi`, or in a subpackage of it, is a
kernel requirement. The capability graph no longer looks for a `@Provides` of it: the kernel the
build pins satisfies it, and the type is looked up on the module's compile classpath by class-file
presence (no class is loaded). A capability that declared such a requirement with `optional = true`
only to get past the build can declare it as it is:

```java
@CapabilityModule
@Requires(service = TransactionalExecutor.class)   // eu.exeris.kernel.spi.persistence.TransactionalExecutor
public final class LedgerCap { }
```

`cap-manifest.json` lists the requirement with no providers and `providedByKernel`, a new member of
the entry that is omitted when false:

```json
{
  "module" : "eu.exeris.fixture.kernelreq.LedgerModule",
  "service" : "eu.exeris.kernel.spi.persistence.TransactionalExecutor",
  "versionRange" : null,
  "optional" : false,
  "satisfied" : true,
  "providers" : [ ],
  "providedByKernel" : true
}
```

`schemaVersion` stays 2: the manifest of a build without a kernel requirement is unchanged, and
the composition runtime reads only `schemaVersion`, `stamp`, `modules` and `initOrder`. A reader of
`resolutions` that rejects unknown members must accept `providedByKernel`. `exeris:verify-capabilities`
and `exeris:generate` log each such requirement as provided by the kernel.

A build now fails, under `EXT-PLUG-2201` with each cause listed as `EXT-PLUG-2207`, when

- the type is not on the compile classpath: the pinned kernel does not have it (an `optional = true`
  requirement on it is a warning); or
- the requirement carries a version range: the kernel version is the build's pin, so a range has
  nothing to compare with, and it is refused whether the requirement is optional or not.

A `@Provides` of a name in `eu.exeris.kernel.spi` does not satisfy a kernel requirement.

Where a caller has no compile classpath, or the classpath is incomplete, the requirement is neither
accepted nor refused: it is reported as `EXT-PLUG-2208`, unverified, not satisfied. That is the
`CodegenMain` command line, and `exeris:generate` when a main-scope dependency cannot be resolved or
a classpath entry cannot be read and the type is not found on the others (each is named in a warning);
`exeris:verify-capabilities` and `exeris:contract` read the module's compile classpath. A type found
on the entries that did resolve is satisfied whatever else is missing. A manifest written with an
unverified requirement that is not optional is stamped `validated: false`, and the composition runtime
refuses to start on it: run `exeris:generate` with the dependency resolved to write a validated one. See [`EXT-PLUG-2207`](../../diagnostics.md).

`CapabilityGraph` in `exeris-codegen-core` has a seventh component, `unverifiedKernelRequirements`,
after `warnings`. Code that calls its constructor or matches it with a record pattern adds the
component; code that gets a graph from `CapabilityGraph.build` needs no change.

This changes only what the validation accepts and what the manifest reports. Nothing is emitted that
wires a kernel SPI type. A requirement outside `eu.exeris.kernel.spi` resolves against `@Provides`
as before.
