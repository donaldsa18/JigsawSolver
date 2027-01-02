FROM maven:3.9.9-eclipse-temurin-21-noble AS native-build
SHELL ["/bin/bash", "-o", "pipefail", "-c"]

RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential cmake ninja-build curl ca-certificates \
    libavcodec-dev libavformat-dev libavutil-dev libswscale-dev \
    && rm -rf /var/lib/apt/lists/*

RUN apt-get update && apt-get install -y --no-install-recommends \
    ant pkg-config python3 \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /opt/opencv-build
RUN curl --fail --location --retry 3 \
    https://codeload.github.com/opencv/opencv/tar.gz/refs/tags/4.9.0 \
    --output source.tar.gz \
    && echo 'ddf76f9dffd322c7c3cb1f721d0887f62d747b82059342213138dc190f28bc6c  source.tar.gz' | sha256sum --check \
    && tar -xzf source.tar.gz \
    && cmake -S opencv-4.9.0 -B build -G Ninja \
       -DCMAKE_BUILD_TYPE=Release \
       -DCMAKE_INSTALL_PREFIX=/opt/opencv \
       -DBUILD_SHARED_LIBS=OFF \
       -DBUILD_LIST=core,imgproc,imgcodecs,videoio,photo,calib3d,features2d,flann,ml,video,java \
       -DBUILD_JAVA=ON \
       -DBUILD_FAT_JAVA_LIB=ON \
       -DOPENCV_JNI_INSTALL_PATH=share/java/opencv4 \
       -DBUILD_TESTS=OFF -DBUILD_PERF_TESTS=OFF -DBUILD_EXAMPLES=OFF \
       -DBUILD_opencv_apps=OFF \
       -DBUILD_opencv_python2=OFF -DBUILD_opencv_python3=OFF \
       -DWITH_FFMPEG=ON -DWITH_GSTREAMER=OFF \
       -DWITH_GTK=OFF -DWITH_QT=OFF -DWITH_OPENEXR=OFF | tee configure.log \
    && grep -Eq 'FFMPEG:[[:space:]]+YES' configure.log \
    && cmake --build build --parallel 2 \
    && cmake --install build \
    && mkdir -p /opt/native-resources/nu/pattern/opencv/linux/x86_64 \
    && cp /opt/opencv/share/java/opencv4/libopencv_java490.so \
       /opt/native-resources/nu/pattern/opencv/linux/x86_64/

FROM node:24-bookworm-slim AS node

FROM maven:3.9.9-eclipse-temurin-21-noble

RUN apt-get update && apt-get install -y --no-install-recommends \
    ffmpeg python3 python3-venv \
    && rm -rf /var/lib/apt/lists/*
COPY --from=node /usr/local/bin/node /usr/local/bin/node
COPY --from=native-build /opt/native-resources /opt/native-resources

ENV MAVEN_ARGS="--batch-mode --no-transfer-progress -Dmaven.repo.local=/opt/maven-repository"
RUN mvn org.apache.maven.plugins:maven-dependency-plugin:3.8.1:get \
       -Dartifact=org.openpnp:opencv:4.9.0-0 -Dtransitive=false \
    && jar --update \
       --file /opt/maven-repository/org/openpnp/opencv/4.9.0-0/opencv-4.9.0-0.jar \
       -C /opt/native-resources nu/pattern/opencv/linux/x86_64/libopencv_java490.so \
    && sha1sum /opt/maven-repository/org/openpnp/opencv/4.9.0-0/opencv-4.9.0-0.jar \
       | cut -d ' ' -f 1 > /opt/maven-repository/org/openpnp/opencv/4.9.0-0/opencv-4.9.0-0.jar.sha1 \
    && ldd /opt/native-resources/nu/pattern/opencv/linux/x86_64/libopencv_java490.so > /opt/opencv-dependencies.txt \
    && cat /opt/opencv-dependencies.txt \
    && ! grep -q 'not found' /opt/opencv-dependencies.txt

COPY .github/docker/VideoBackendCheck.java /opt/check/VideoBackendCheck.java
RUN javac -cp /opt/maven-repository/org/openpnp/opencv/4.9.0-0/opencv-4.9.0-0.jar \
       -d /opt/check /opt/check/VideoBackendCheck.java \
    && java -cp /opt/check:/opt/maven-repository/org/openpnp/opencv/4.9.0-0/opencv-4.9.0-0.jar \
       com.jigsaw.ci.VideoBackendCheck

WORKDIR /workspace
CMD ["mvn", "-Djava.awt.headless=true", "clean", "verify"]
