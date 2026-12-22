ARG JDK_VERSION=25.0.3_9

FROM eclipse-temurin:${JDK_VERSION}-jre

WORKDIR /opt/homedata

COPY homedata.jar /opt/homedata/homedata.jar

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /opt/homedata/homedata.jar"]
