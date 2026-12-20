FROM node:24-bookworm-slim AS ui
WORKDIR /build/frontend
COPY frontend/package*.json ./
RUN npm ci --no-fund --no-audit
COPY frontend/ ./
RUN npm run lint && npm test && npm run build

FROM maven:3.9-eclipse-temurin-21 AS server
WORKDIR /build/backend
COPY backend/pom.xml ./
COPY backend/src ./src
COPY --from=ui /build/frontend/dist ../frontend/dist
RUN mvn -B -ntp verify

FROM eclipse-temurin:21-jre-jammy
WORKDIR /app
COPY --from=server /build/backend/target/pasto-*.jar /app/pasto.jar
USER 10001:10001
ENV PASTO_BIND=0.0.0.0
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "/app/pasto.jar"]
