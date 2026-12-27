FROM eclipse-temurin:17-jre-resolute
WORKDIR /app

# start.sh launches Java directly, so the base image's Pebble supervisor is unused.
RUN apt-get update -y \
    && apt-get upgrade -y \
    && rm -f /usr/bin/pebble \
    && rm -rf /var/lib/apt/lists/*

COPY ./target/threat-detection-1.0-SNAPSHOT-jar-with-dependencies.jar /app/threat-detection-1.0-SNAPSHOT-jar-with-dependencies.jar

COPY start.sh /app/start.sh
RUN chmod +x /app/start.sh
CMD ["/app/start.sh"]
