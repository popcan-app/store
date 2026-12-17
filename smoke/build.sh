#!/usr/bin/env bash
# Runs on the Docker host: builds the test caller and the throwaway image. build.sh <arch> <base image> <name>
set -euo pipefail
cd "$(dirname "$0")"

arch=$1 base=$2 name=$3
mapfile -t pins <pins
docker pull -q --platform "linux/$arch" "$base"
docker buildx build --platform "linux/$arch" "${pins[@]}" --cache-from "type=registry,ref=ghcr.io/popcan-app/device:cache-16-$arch" \
  --target smoke -o image device
peek=$(docker create --platform "linux/$arch" "$base")
docker cp -q "$peek:/system/product/etc/build.prop" - | tar -xO >image/product.prop
docker rm "$peek" >/dev/null
printf '\nro.control_privapp_permissions=log\n' >>image/product.prop
put() { mkdir -p "image/rootfs/${2%/*}" && cp "image/$1" "image/rootfs/$2"; }
put device.apk priv-app/PopcanDevice/PopcanDevice.apk
put store.apk priv-app/PopcanStore/PopcanStore.apk
put gms.apk priv-app/GmsCore/GmsCore.apk
put vending.apk priv-app/FakeStore/FakeStore.apk
put insider.apk priv-app/Insider/Insider.apk
put stranger.apk app/Stranger/Stranger.apk
put privapp-permissions-smoke.xml etc/permissions/privapp-permissions-smoke.xml
# The system app looks for this file before it offers the signature override, but images since 5c95ae9 carry
# the override in the one services.jar. Drop this line when popcan-app/device is fixed.
mkdir -p image/rootfs/framework/popcan && : >image/rootfs/framework/popcan/services.jar
docker buildx build --platform "linux/$arch" --build-arg "BASE=$base" --load -t "$name:latest" image
docker image inspect "$base" --format 'smoke: base {{index .RepoDigests 0}}'
