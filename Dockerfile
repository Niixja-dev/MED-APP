FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY . .
ARG SERVICE
RUN mvn --batch-mode --no-transfer-progress --projects "${SERVICE}" --also-make package \
    && cp "${SERVICE}/target/${SERVICE}.war" /workspace/service.war

FROM icr.io/appcafe/open-liberty:kernel-slim-java21-openj9-ubi-minimal
COPY --chown=1001:0 infra/liberty/server.xml /config/server.xml
RUN features.sh
COPY --chown=1001:0 --from=build /workspace/service.war /config/apps/service.war
RUN configure.sh
