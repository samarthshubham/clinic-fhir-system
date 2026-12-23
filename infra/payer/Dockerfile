FROM hapiproject/hapi:v7.4.0 AS build
COPY HealthCheck.java /tmp/HealthCheck.java
RUN ["java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "-d", "/tmp", "/tmp/HealthCheck.java"]

FROM hapiproject/hapi:v9.0.0-1
COPY --from=build /tmp/HealthCheck.class /healthcheck/HealthCheck.class
