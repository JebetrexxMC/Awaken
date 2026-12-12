#!/usr/bin/env bash
# Shallow-clone every reference repo at its pinned commit into references/src/ (gitignored).
set -e
cd "$(dirname "$0")/.."
mkdir -p references/src
python3 -c 'import json;[print(r["name"],r["url"],r["commit"]) for r in json.load(open("references/repos.json"))]' |
while read -r name url commit; do
  [ -d "references/src/$name" ] && { echo "skip $name"; continue; }
  git init -q "references/src/$name" && git -C "references/src/$name" fetch -q --depth 1 "$url" "$commit" \
    && git -C "references/src/$name" checkout -q FETCH_HEAD && echo "ok   $name"
done
