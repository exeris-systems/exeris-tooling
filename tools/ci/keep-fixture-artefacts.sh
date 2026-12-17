#!/usr/bin/env bash
# Copies what the fixture builds of exeris-app-starter-it fetched from Maven Central into the local
# Maven repository the CI cache saves.
#
# A fixture builds in a local repository of its own, target/it-repo, and asks the job's local
# repository before Central. What only a fixture needs is therefore never in the cached repository, and
# every run would fetch it again. Central answers 429 when several jobs do that at the same time.
#
# Only files Maven recorded as fetched from Central are copied, so nothing this reactor built reaches
# the cache. _remote.repositories has one "<file>><repository id>=" line per file; the copy gets the
# same line, without which Maven would not use it.
#
# Usage: keep-fixture-artefacts.sh <fixture repository> [local repository, default ~/.m2/repository]
set -euo pipefail

fixtures=${1:?the fixture repository}
repository=${2:-$HOME/.m2/repository}
[ -d "$fixtures" ] || { echo "no fixture repository at $fixtures" >&2; exit 1; }
copied=0
while IFS= read -r origins; do
  directory=$(dirname "$origins")
  target=$repository/${directory#"$fixtures"/}
  while IFS= read -r file; do
    [ -f "$directory/$file" ] && [ ! -e "$target/$file" ] || continue
    mkdir -p "$target"
    cp -p "$directory/$file" "$target/$file"
    echo "$file>central=" >> "$target/_remote.repositories"
    copied=$((copied + 1))
  done < <(sed -n 's/>central=$//p' "$origins")
done < <(find "$fixtures" -name _remote.repositories)
echo "copied $copied files the fixtures fetched from Central into $repository"
