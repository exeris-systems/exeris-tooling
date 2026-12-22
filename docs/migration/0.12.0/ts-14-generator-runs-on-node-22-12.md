---
title: "0.12.0 migration step: `exeris-codegen-ts`: the generator runs on Node 22.12 or newer"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-22
---

### `exeris-codegen-ts`: the generator runs on Node 22.12 or newer

`@exeris/codegen-ts` declares `"node": ">=22.12.0"` under `engines`; it declared `>=18.0.0`. Its
command-line parser, `commander` 15, needs that version. The application the generator writes
already declares Node 22 or newer.

**What to do.** Run `exeris-gen` on Node 22.12 or newer. On an older Node, `npm install` warns about
the engine, and refuses the package where `engine-strict` is set.

**Where it does not apply.** The options of `exeris-gen` and the files it writes are unchanged.
