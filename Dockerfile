FROM node:26-bookworm-slim@sha256:91800df00693b328158b9ed5ed77eb28d63afdba500fed37789eed57dc17e214 AS ui
WORKDIR /build/frontend
COPY frontend/package*.json ./
RUN npm ci --no-fund --no-audit
COPY frontend/ ./
RUN npm run lint && npm test && npm run build

FROM maven:3.9-eclipse-temurin-21@sha256:99e61abcff91a9b1333463bd8451fb18495d6eba9250ac66a338b518f8278320 AS server
WORKDIR /build/backend
COPY backend/pom.xml ./
COPY backend/src ./src
COPY --from=ui /build/frontend/dist ../frontend/dist
RUN mvn -B -ntp verify

FROM eclipse-temurin:21-jre-jammy@sha256:c49679030e6d840bd2ec87f6f0fe4bef44f788db4b80128c2b09f71563aa1a7f
WORKDIR /app
COPY --from=server /build/backend/target/pasto-*.jar /app/pasto.jar
COPY LICENSE /app/LICENSE
USER 10001:10001
ENV PASTO_BIND=0.0.0.0
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app/pasto.jar"]
