#!/bin/bash
# Auto-size JVM heap from cgroup/container memory for data-ingestion Jetty 12 + virtual threads.

set -e

if [ -f /sys/fs/cgroup/memory.max ]; then
    MEM_LIMIT_BYTES=$(cat /sys/fs/cgroup/memory.max)
elif [ -f /sys/fs/cgroup/memory/memory.limit_in_bytes ]; then
    MEM_LIMIT_BYTES=$(cat /sys/fs/cgroup/memory/memory.limit_in_bytes)
else
    MEM_LIMIT_BYTES=$(free -b | awk '/Mem:/ {print $2}')
fi

if [ "$MEM_LIMIT_BYTES" = "max" ]; then
    MEM_LIMIT_BYTES=$(free -b | awk '/Mem:/ {print $2}')
fi

# cgroup v1 has no "max": an unlimited container reports a huge number instead
# (e.g. 9223372036854771712), which would give a -Xmx far beyond what the JVM can
# reserve, so it fails to start. Treat any limit above host memory as no limit.
HOST_MEM_BYTES=$(free -b 2>/dev/null | awk '/Mem:/ {print $2}')
if [ -n "$HOST_MEM_BYTES" ] && [ "$MEM_LIMIT_BYTES" -gt "$HOST_MEM_BYTES" ] 2>/dev/null; then
    echo "Cgroup memory limit is above host memory, defaulting to host memory"
    MEM_LIMIT_BYTES="$HOST_MEM_BYTES"
fi

MEM_LIMIT_MB=$((MEM_LIMIT_BYTES / 1024 / 1024))
XMX_MEM=$((MEM_LIMIT_MB * 75 / 100))
XMS_MEM=$((MEM_LIMIT_MB * 50 / 100))

NUM_CPUS=$(nproc 2>/dev/null || getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)
PARALLEL_GC_THREADS=$((NUM_CPUS * 3 / 4))
[ "$PARALLEL_GC_THREADS" -lt 2 ] && PARALLEL_GC_THREADS=2
CONC_GC_THREADS=$((PARALLEL_GC_THREADS / 2))
[ "$CONC_GC_THREADS" -lt 1 ] && CONC_GC_THREADS=1

# Carrier threads for virtual threads; must exceed jetty.http.selectors (see tuning ini).
VT_PARALLELISM=$((NUM_CPUS * 2))
[ "$VT_PARALLELISM" -lt 8 ] && VT_PARALLELISM=8

export JAVA_OPTIONS="-XX:+ExitOnOutOfMemoryError \
-Xms${XMS_MEM}m -Xmx${XMX_MEM}m \
-XX:+UseG1GC -XX:MaxGCPauseMillis=200 \
-XX:ParallelGCThreads=${PARALLEL_GC_THREADS} -XX:ConcGCThreads=${CONC_GC_THREADS} \
-Djdk.virtualThreadScheduler.parallelism=${VT_PARALLELISM}"

echo "data-ingestion JVM (Jetty 12 VT): ${MEM_LIMIT_MB}MB limit → -Xms${XMS_MEM}m -Xmx${XMX_MEM}m (${NUM_CPUS} CPUs, VT parallelism=${VT_PARALLELISM})"
echo "JAVA_OPTIONS=${JAVA_OPTIONS}"
