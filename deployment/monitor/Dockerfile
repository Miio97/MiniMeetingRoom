FROM eclipse-temurin:21-jre
WORKDIR /probe
COPY target/backend/classes/server/admin/HostMonitor*.class server/admin/
COPY target/backend/lib/gson-*.jar lib/
USER 10001:10001
ENTRYPOINT ["java","-XX:-UseContainerSupport","-Xmx64m","-cp",".:lib/*","server.admin.HostMonitor"]
