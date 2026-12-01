# Smart testing's engine, bundled into this module (not deployed separately): only its code is taken from its image;
# the testing module starts it locally when a run turns smart testing on (SmartTestingProcess). Pinned: the engine must
# support what this module sends (AKTO_CALLS_ENABLED=false, HOST, template, agentModels, accountId, /health).
ARG SMART_TESTING_IMAGE=public.ecr.aws/aktosecurity/akto-ai-automated-testing:1.7.3@sha256:a7fbfaea0477f80fbcb9065171e6e28407c3638dfc1909be468ca2f19373653a
FROM ${SMART_TESTING_IMAGE} AS smart-testing

FROM eclipse-temurin:17-jre-noble

# Ubuntu 24.04 LTS base (supported to 2029, ships NO python -> removes the amazoncorretto:17
# (Amazon Linux 2023) python 3.9 EOL finding). Scans grype-clean (0 crit/high) and already
# provides the tools start.sh needs (bash, coreutils, procps `free` for the cgroup fallback),
# so no package install/upgrade step is required.
#
# NOTE: Not yet tested on Red Hat (RHEL/Podman/OpenShift). The image ships its own Ubuntu
# userspace so host distro shouldn't matter, but a real Red Hat run is still unverified.

WORKDIR /app

COPY ./target/testing-1.0-SNAPSHOT-jar-with-dependencies.jar /app/testing-1.0-SNAPSHOT-jar-with-dependencies.jar
COPY start.sh /app/start.sh

# smart testing's engine and its own Python environment; it makes no call to Akto (AKTO_CALLS_ENABLED=false is set
# when the testing module starts it): templates, models and files come from this module's database with each test
COPY --from=smart-testing /app/main.py /app/requirements.txt /app/smart-testing/
COPY --from=smart-testing /app/app /app/smart-testing/app
COPY --from=smart-testing /app/tools /app/smart-testing/tools
RUN apt-get update && apt-get install -y --no-install-recommends python3 python3-venv \
    && python3 -m venv /app/smart-testing/venv \
    && /app/smart-testing/venv/bin/pip install --no-cache-dir -r /app/smart-testing/requirements.txt \
    && mkdir -p /app/smart-testing/state \
    && apt-get purge -y python3-venv && apt-get autoremove -y && rm -rf /var/lib/apt/lists/*
ENV SMART_TESTING_HOME=/app/smart-testing

RUN chmod +x /app/start.sh

CMD ["/app/start.sh"]
