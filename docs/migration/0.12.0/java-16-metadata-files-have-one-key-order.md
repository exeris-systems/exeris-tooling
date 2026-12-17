---
title: "0.12.0 migration step: metadata files have one key order"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

### Metadata files have one key order

The processor writes the keys of `exeris-metadata/*.json` in one order: the members of the SDK record
as it declares them, then the values it derives, such as `internal` and `saga`, by name. In earlier
versions the order of the derived keys could differ between two compiles of one source, and with it
the bytes of a jar that carries the files under `META-INF/exeris/contract/`.

The keys, their values and what is generated from them are unchanged, so there is nothing to do. A
tool that compares metadata or contract files of 0.12.0 with earlier ones byte for byte sees the
derived keys in another place.
