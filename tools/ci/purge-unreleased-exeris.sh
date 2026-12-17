#!/usr/bin/env bash
# Removes the exeris-kernel and exeris-sdk artefacts of a local Maven repository that did not come
# from Maven Central, and keeps the ones that did.
#
# Maven never fetches a release again that it already holds, so a jar installed from source, or
# resolved from another repository, would keep being served under the final version. A release on
# Central does not change, so a copy fetched from there is safe to keep. Keeping it matters: the jobs
# of one push run at the same time, and Central answers 429 when each of them fetches every jar again.
#
# Maven records where each file came from in _remote.repositories, one "<file>><repository id>="
# line per file, with an empty id for an installed one. A version directory is kept only when that
# file exists and every line names central.
#
# Usage: purge-unreleased-exeris.sh [local repository, default ~/.m2/repository]
set -euo pipefail

repository=${1:-$HOME/.m2/repository}
kept=0
purged=0
for version in "$repository"/eu/exeris/exeris-kernel*/*/ "$repository"/eu/exeris/exeris-sdk*/*/; do
  [ -d "$version" ] || continue
  origins=$version/_remote.repositories
  if [ -f "$origins" ] && grep -q '>central=$' "$origins" && ! grep -v '^#' "$origins" | grep -v '>central=$' > /dev/null; then
    kept=$((kept + 1))
  else
    rm -rf "$version"
    purged=$((purged + 1))
  fi
done
echo "exeris-kernel and exeris-sdk artefacts: kept $kept version directories from Central, purged $purged"
