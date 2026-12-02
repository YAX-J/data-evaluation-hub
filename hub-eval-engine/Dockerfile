# 每个服务使用独立构建产物，构建上下文为仓库根目录。
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY hub-eval-engine/target/hub-eval-engine-*.jar /app/app.jar
USER 10001:10001
EXPOSE 8083
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
