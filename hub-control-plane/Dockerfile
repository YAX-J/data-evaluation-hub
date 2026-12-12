# 每个服务使用独立构建产物，构建上下文为仓库根目录。
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY target/isolated-build/hub-control-plane/hub-control-plane-*.jar /app/app.jar
USER 10001:10001
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
