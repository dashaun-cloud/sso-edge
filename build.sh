#!/usr/bin/env bash
# Build the sso-edge jar and Docker image on juice (arm64).
# Keep TAG in sync with <version> in pom.xml.
set -euo pipefail
cd "$(dirname "$0")"

IMAGE="${IMAGE:-nexus-sso-edge}"
TAG="${TAG:-0.1.0}"

echo "==> mvn package"
mvn -q package

echo "==> docker build ${IMAGE}:${TAG}"
docker build -t "${IMAGE}:${TAG}" .

echo "==> Done: ${IMAGE}:${TAG}"
echo "    Load onto tetsube with:"
echo "      docker save ${IMAGE}:${TAG} | ssh tetsube docker load"