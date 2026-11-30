---
title: "0.12.0 migration step: `exeris-codegen-ts`: a peer's contract from a jar or a Maven coordinate"
type: migration-guide
visibility: public
owning-repo: exeris-tooling
status: active
last-verified: 2026-11-30
---

### `exeris-codegen-ts`: a peer's contract from a jar or a Maven coordinate

A peer declared in `exeris-codegen.json` takes `coordinate` where it took only `path`, and `--peer` takes the same two forms:

```json
{
  "peers": [
    { "name": "billing", "coordinate": "eu.acme:billing:1.2.0" },
    { "name": "shipping", "path": "../shipping/target/shipping-1.0.0.jar" }
  ]
}
```

```bash
exeris-gen generate --peer billing=mvn:eu.acme:billing:1.2.0 --peer shipping=../shipping/target/shipping-1.0.0.jar
```

A peer gives exactly one of `path` and `coordinate`; a configuration that gives both or neither fails when it is read. A `path` is a contract directory, a directory that holds `META-INF/exeris/contract/`, or a `.jar`, whose entries directly under `META-INF/exeris/contract/` are read in memory and nothing is extracted. A backend built with `exeris:contract` carries that directory in its main jar.

A coordinate names the backend's main jar. It is looked up in the local Maven repository, then in the remote repositories in order. Two optional keys set them, both file-only:

```json
{
  "mavenLocalRepository": "~/.m2/repository",
  "mavenRepositories": ["https://repo.maven.apache.org/maven2"]
}
```

Those values are the defaults. A remote repository must be an `https://` URL. A download is a release version only, is checked against the repository's `.sha1` before use, and is held in memory, never cached. A version ending in `-SNAPSHOT` resolves from the local repository only. No credential is read, so a repository that needs one is not reachable; install the peer into the local repository instead. The reader does not run Maven or Java.

A directory and a jar share these rules: the manifest is required and its `schemaVersion` is at least 2, members of the manifest the reader does not know are ignored, only `cap-manifest.json`, `enum_*.json` and entity files are read, and peers are processed sorted by declared name. They differ in one respect: a jar is read only directly under `META-INF/exeris/contract/`, while a directory is searched recursively, so the documented `exeris-metadata/` subdirectory of a contract directory is still read. A refusal names the peer. Examples:

```
peer 'billing': eu.acme:billing:1.2.0 is a SNAPSHOT, which resolves from the local repository only, and /home/me/.m2/repository/eu/acme/billing/1.2.0/billing-1.2.0.jar does not exist. Install the peer into the local repository, or declare a release version
peer 'billing': checksum not verified: https://repo.maven.apache.org/maven2/eu/acme/billing/1.2.0/billing-1.2.0.jar hashes to <actual>, its .sha1 says <expected>
```

The change does not apply to an app that declares no peer, or one whose peers are all directories: the configuration and the output are unchanged. The two repository keys have no CLI flag.
