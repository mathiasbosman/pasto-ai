FROM node:24-bookworm-slim@sha256:57701ab7c5e907b8a28c043c4ae5dad66156fc2016bc05602f07d688cf2c0202 AS ui
WORKDIR /build/frontend
COPY frontend/package*.json ./
RUN npm ci --no-fund --no-audit
COPY frontend/ ./
RUN npm run lint && npm test && npm run build

FROM maven:3.10.2-eclipse-temurin-27@sha256:f290c21ed5f807f94c4d9cb4bfd7d73fa2be3b3905ee508130352935eea0e23f AS server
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
