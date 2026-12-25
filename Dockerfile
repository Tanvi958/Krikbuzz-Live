# Stage 1: Build the React frontend with Vite
FROM node:22-alpine AS frontend-build
WORKDIR /workspace/frontend

COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci

COPY frontend/ ./
RUN npm run build

# Stage 2: Bundle frontend static assets into Spring Boot and build the JAR
FROM eclipse-temurin:21-jdk-alpine AS backend-build
WORKDIR /workspace/backend

COPY backend/.mvn ./.mvn
COPY backend/mvnw backend/pom.xml ./
RUN chmod +x ./mvnw

COPY backend/src ./src
COPY --from=frontend-build /workspace/frontend/dist ./src/main/resources/static
RUN ./mvnw -B -DskipTests package

# Stage 3: Minimal runtime image serving UI and API from a single origin
FROM eclipse-temurin:21-jre-alpine AS runtime
WORKDIR /app

RUN addgroup -S app && adduser -S app -G app
COPY --from=backend-build /workspace/backend/target/krikbuzz-live-backend.jar /app/app.jar
USER app

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
