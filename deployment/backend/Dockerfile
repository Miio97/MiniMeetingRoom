FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/backend/backend.jar ./
COPY target/backend/lib/ lib/
COPY web_client/build/web/ web/
RUN mkdir -p storage state && chown -R 10001:10001 storage state
USER 10001:10001
ENTRYPOINT ["java","-XX:-UseContainerSupport","-Dmmr.server.config=config/server.properties","-Dmmr.meeting.secrets=state/meeting-server.private.properties","-cp","backend.jar:lib/*","server.launcher.BackendMain"]
