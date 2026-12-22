---
title: "0.12.0 migration step: metadata and ZIP bytes do not depend on the machine"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-12-17
---

### Metadata and ZIP bytes do not depend on the machine

The processor writes `exeris-metadata/*.json` as UTF-8 with LF line ends on every machine. In earlier
versions the files followed the compiler's `-encoding` and the platform line separator, so a build on
Windows, or one that reads non-UTF-8 sources, wrote other bytes than a Linux UTF-8 build. The enum
files are also written in the order of their qualified names.

`exeris-initializr` writes the entries of its ZIP archive with the local modification time
2000-01-01T00:00, whatever the default time zone. In earlier versions the stored time moved with the
zone of the JVM that wrote the archive.

The content of the files and what is generated from it are unchanged, so there is nothing to do. The
processor on Linux with UTF-8 sources writes the bytes it wrote before. A tool that compares metadata
built on Windows or from non-UTF-8 sources byte for byte sees it change once, and so does one that
compares ZIP archives from any machine, because an entry holds no extended timestamp.
