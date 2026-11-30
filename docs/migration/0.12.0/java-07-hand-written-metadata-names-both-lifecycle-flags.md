---
title: "0.12.0 migration step: a hand-written metadata file names both inCreate and inUpdate"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### A hand-written metadata file names both inCreate and inUpdate

The processor pinned with SDK 0.13.3 writes `inCreate` and `inUpdate` for every field, `true` or
`false`:

```json
{ "name": "title", "type": "java.lang.String", "inCreate": true, "inUpdate": true }
```

A field whose file carries neither key is read as `inCreate: false` and `inUpdate: false`, and is
left out of the create and update bodies. Both loaders read it so, the Java ones
(`MetadataLoader` and the `generate` goal) and `exeris-codegen-ts`, whichever SDK wrote the file.
A file written by an earlier SDK, which omitted a `false`, is therefore read unchanged: nothing
regenerates differently and the generated output is byte-identical to the previous release.

**What to do.** A metadata file you write or edit by hand names both keys, as above: `true` for a
field the create and update bodies offer. A hand-written field that names neither key is offered
in neither body.

**Where it applies.** Only to a metadata file written by hand, or edited by hand to drop a key. A
file the processor wrote needs no change.
