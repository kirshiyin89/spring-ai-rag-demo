# Multi-stage build: compile in one image, run in a smaller one.
# Build:  docker build -t finflow-assistant .
# Run:    see the docker run command in the deployment notes.

# ---------- Stage 1: build the Spring Boot JAR ----------
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline
COPY src src
RUN ./mvnw -B -DskipTests package

# ---------- Stage 2: download the embedding model once, verified ----------
# The Spring AI jar only holds a Git LFS pointer for model.onnx, so the real file
# is fetched here. Baking it in means a cold start never downloads anything.
# The SHA-256 and size come from that LFS pointer; the build fails if they differ.
FROM alpine:3.20 AS model
RUN apk add --no-cache curl \
 && mkdir -p /models \
 && curl -fsSL -o /models/model.onnx \
      "https://media.githubusercontent.com/media/spring-projects/spring-ai/refs/heads/main/models/spring-ai-transformers/src/main/resources/onnx/all-MiniLM-L6-v2/model.onnx" \
 && echo "e3dde332c13808c718680e7bf74a574e7e5d06f55bd6e1527e51509dcb8206f3  /models/model.onnx" | sha256sum -c -

# ---------- Stage 3: the runtime image (JRE only, no compiler) ----------
FROM eclipse-temurin:25-jre
RUN useradd --system --uid 10001 --no-create-home app
WORKDIR /app
COPY --from=model /models/model.onnx /app/models/model.onnx
COPY --from=build /src/target/*.jar /app/app.jar

# Point the embedding model at the baked-in file instead of GitHub.
# The tokenizer is already inside the Spring AI jar, so it comes from the classpath.
# Caching is off because the file is already local.
ENV SPRING_AI_EMBEDDING_TRANSFORMER_ONNX_MODELURI=file:/app/models/model.onnx \
    SPRING_AI_EMBEDDING_TRANSFORMER_TOKENIZER_URI=classpath:/onnx/all-MiniLM-L6-v2/tokenizer.json \
    SPRING_AI_EMBEDDING_TRANSFORMER_CACHE_ENABLED=false \
    SERVER_PORT=7860

USER app
EXPOSE 7860

# Use 75% of the container's memory for the Java heap; the rest is for the model and the OS.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
