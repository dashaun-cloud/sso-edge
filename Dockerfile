# Runtime image for the Nexus SSO edge. The jar is built on juice with Maven
# (see build.sh) and copied in here; this keeps the image small and avoids a
# Maven-in-Docker build that would bypass the local Nexus mirror.
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/sso-edge-*.jar app.jar
EXPOSE 8081 8091
ENTRYPOINT ["java", "-jar", "/app/app.jar"]