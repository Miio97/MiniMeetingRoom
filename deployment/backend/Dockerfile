FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/backend/backend.jar ./
COPY target/backend/lib/ lib/
COPY web_client/build/web/ web/
RUN mkdir -p storage state && chown -R 10001:10001 storage state
USER 10001:10001
ENTRYPOINT ["java","-XX:-UseContainerSupport","-Djdk.httpserver.maxConnections=256","-Dsun.net.httpserver.maxIdleConnections=32","-Dsun.net.httpserver.idleInterval=15","-Dsun.net.httpserver.maxReqTime=180000","-Dsun.net.httpserver.maxRspTime=1800000","-Dmmr.server.config=config/server.properties","-Dmmr.meeting.secrets=state/meeting-server.private.properties","-cp","backend.jar:lib/*","server.launcher.BackendMain"]
