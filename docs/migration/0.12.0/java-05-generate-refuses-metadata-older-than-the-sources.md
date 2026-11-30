---
title: "0.12.0 migration step: exeris:generate refuses metadata older than the entity sources"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris:generate` refuses metadata older than the entity sources

`exeris:generate` reads the metadata the previous `compile` wrote. After an entity source changes,
the tree it writes is therefore the entity's old shape. It now compares the `sourceDigest` each
metadata file carries with the entity's source file, and when they differ it fails before writing
anything:

```text
[ERROR] Failed to execute goal eu.exeris:exeris-codegen-maven-plugin:0.12.0:generate (exeris-generate) on project app: [Exeris] EXT-PLUG-2008: the metadata in target/classes/exeris-metadata was written before eu.exeris.fixture.stale.domain.Note last changed, and generating from it would write the old shape. Refresh it with `mvn compile -Dexeris.codegen.skip=true` (that compile may fail in the old generated code; the metadata is written regardless), then run the build again.
```

A build that passed before can fail now when the old generated tree still compiled against the
changed entity, for example after a field was added: the build passed, and the generated tree
lacked the field. A build whose old tree no longer compiled failed before as well, in `javac`
inside generated code, and now fails at `generate` with the cause named.

Run the two passes, without `clean` between them, then build as usual:

```bash
mvn compile -Dexeris.codegen.skip=true
mvn verify
```

The digest covers the whole text of the entity's file apart from line endings and trailing
whitespace, so a comment edit takes the two passes as well.

The refusal does not apply to a first build with no metadata, to metadata without a `sourceDigest`
or of another `schemaVersion`, to an entity whose file is not found in exactly one compile source
root, to a build run with `-Dexeris.codegen.skip=true`, or to an application that has run
`exeris:detach` and so no longer binds `exeris:generate`. See
[`EXT-PLUG-2008`](../../diagnostics.md).
