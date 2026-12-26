#!/bin/sh
set -eu
root="${TMPDIR:-/tmp}/agent-scratch/zen-mode"
mkdir -p "$root"
scratch="$(mktemp -d "$root/visit-tests.XXXXXX")"
trap 'rm -rf "$scratch"' EXIT
swiftc -D PLAN_TESTS apple/Shared/Plan.swift apple/Shared/Visit.swift apple/Tests/main.swift -o "$scratch/visits"
"$scratch/visits" policy/visits-v1.json
