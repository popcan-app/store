#!/usr/bin/env bash
# Runs on the Docker host: builds the throwaway image from the prepared copy of popcan-app/device. build.sh <arch> <name>
set -euo pipefail
cd "$(dirname "$0")"

arch=$1 name=$2
mapfile -t pins <pins
docker buildx build --platform "linux/$arch" "${pins[@]}" --cache-from "type=registry,ref=ghcr.io/popcan-app/device:cache-16-$arch" \
  --build-context store=store --build-context microg=microg --load -t "$name:latest" device
