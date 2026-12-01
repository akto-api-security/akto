#!/bin/bash

# 1. Detect and read cgroup memory limits
if [ -f /sys/fs/cgroup/memory.max ]; then
    # cgroup v2
    MEM_LIMIT_BYTES=$(cat /sys/fs/cgroup/memory.max)
elif [ -f /sys/fs/cgroup/memory/memory.limit_in_bytes ]; then
    # cgroup v1
    MEM_LIMIT_BYTES=$(cat /sys/fs/cgroup/memory/memory.limit_in_bytes)
else
    # Fallback to free -b (bytes) if cgroup file not found
    echo "Neither cgroup v2 nor v1 memory file found, defaulting to free -m"
    # Convert from kB to bytes
    MEM_LIMIT_BYTES=$(free -b | awk '/Mem:/ {print $2}')
fi

# 2. Handle edge cases: "max" means no strict limit or a very large limit
if [ "$MEM_LIMIT_BYTES" = "max" ]; then
    # Arbitrary fallback (1 GiB in bytes here, but adjust as needed)
    echo "Cgroup memory limit set to 'max', defaulting to free memory"
    MEM_LIMIT_BYTES=$(free -b | awk '/Mem:/ {print $2}')
fi

# 3. Convert the memory limit from bytes to MB (integer division)
MEM_LIMIT_MB=$((MEM_LIMIT_BYTES / 1024 / 1024))
echo "Detected container memory limit: ${MEM_LIMIT_MB} MB"

# 4. Calculate 80% of that limit for Xmx, after keeping memory for the bundled smart testing engine (a separate
#    process in this container): min(1024 MB, 25%) by default, SMART_TESTING_RESERVE_MB overrides (0 = none)
RESERVE_MB=0
if [ -f /app/smart-testing/main.py ]; then
    DEFAULT_RESERVE_MB=$((MEM_LIMIT_MB / 4 < 1024 ? MEM_LIMIT_MB / 4 : 1024))
    RESERVE_MB=${SMART_TESTING_RESERVE_MB:-$DEFAULT_RESERVE_MB}
fi
echo "Memory kept for smart testing: ${RESERVE_MB} MB"
XMX_MEM=$(((MEM_LIMIT_MB - RESERVE_MB) * 80 / 100))
echo "Calculated -Xmx value: ${XMX_MEM} MB"

# 5. Run Java with the dynamically calculated -Xmx
#    --add-opens: Java 17 strong-encapsulation opens needed by reflective libraries
#    (MongoDB POJO codec, etc.). Single-token "=" form.
exec java \
  -XX:+ExitOnOutOfMemoryError \
  -Xmx${XMX_MEM}m \
  --add-opens=java.base/java.lang=ALL-UNNAMED \
  --add-opens=java.base/java.util=ALL-UNNAMED \
  --add-opens=java.base/java.lang.reflect=ALL-UNNAMED \
  --add-opens=java.base/java.time=ALL-UNNAMED \
  -jar /app/testing-1.0-SNAPSHOT-jar-with-dependencies.jar

