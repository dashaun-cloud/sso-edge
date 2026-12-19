#!/usr/bin/env bash
# Build an OCI image for the SSO edge with Cloud Native Buildpacks (no Dockerfile).
# Keep TAG in sync with <version> in pom.xml.
set -euo pipefail
cd "$(dirname "$0")"

IMAGE="${IMAGE:-nexus-sso-edge}"
TAG="${TAG:-0.1.0}"

echo "==> mvn spring-boot:build-image ${IMAGE}:${TAG}"
# The Paketo Maven buildpack builds from source inside the builder and is pointed
# at the tetsube Nexus mirror via BP_MAVEN_SETTINGS_PATH (see pom.xml / settings.xml).
mvn -q -Dspring-boot.build-image.imageName="${IMAGE}:${TAG}" spring-boot:build-image

echo "==> Done: ${IMAGE}:${TAG}"
echo "    Load onto tetsube with:"
echo "      docker save ${IMAGE}:${TAG} | ssh tetsube docker load"
