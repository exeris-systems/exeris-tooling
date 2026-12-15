---
title: "0.12.0 migration step: `exeris-codegen-ts`: `--framework` and the `framework` key refuse `react` and `vue`"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-15
---

### `exeris-codegen-ts`: `--framework` and the `framework` key refuse `react` and `vue`

`exeris-gen` emits Angular only. `--framework react`, `--framework vue` and the same value under
`framework` in `exeris-codegen.json` were accepted and changed nothing; the run wrote Angular. They
are now refused before anything is written, with exit status 1:

```text
Error: framework 'react' is not served: exeris-gen emits Angular only. Use 'angular' or drop the key.
```

**What to do.** Pass `--framework angular`, or remove the flag and the `framework` key; both give
the output the run wrote before.

**Where it does not apply.** `angular`, an absent flag and an absent key are unchanged, and so is
`--styling`: it is accepted and printed, and no generator reads it. The `GeneratorConfig` type
narrows `framework` to `'angular'`, so code that assigns `'react'` or `'vue'` to it stops compiling.
