# The SSO edge runs on tetsube (linux/arm64). Paketo builders are amd64-only,
# so bin/oci-build builds this image from the already-built JAR with a plain
# multi-arch base image instead of buildpacks.
FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY app.jar app.jar
# The tetsube stack puts the edge behind oauth2-proxy on the tailnet side;
# the JVM needs no extra tuning at these traffic levels.
ENTRYPOINT ["java", "-jar", "app.jar"]
