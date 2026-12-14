FROM europe-north1-docker.pkg.dev/cgr-nav/pull-through/nav.no/jre:openjdk-21

ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENV LANG='nb_NO.UTF-8' LANGUAGE='nb_NO:nb' LC_ALL='nb:NO.UTF-8' TZ="Europe/Oslo"

COPY innsender/target/*.jar /app/app.jar

WORKDIR /app

CMD ["-jar", "app.jar"]
