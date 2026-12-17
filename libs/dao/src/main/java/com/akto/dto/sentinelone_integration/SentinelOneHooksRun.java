package com.akto.dto.sentinelone_integration;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

/** The last time Akto's hooks script was started on Windows and macOS devices, and what came of it on each. */
@Getter
@Setter
@NoArgsConstructor
public class SentinelOneHooksRun {

    public static final String STARTED_TS = "startedTs";
    private int startedTs;

    private boolean remove;
    private List<String> parentTaskIds = new ArrayList<>();
    private List<Device> devices = new ArrayList<>();

    @Getter
    @Setter
    @NoArgsConstructor
    public static class Device {
        // Also the states the dashboard shows
        public static final String WAITING = "waiting";     // not finished; offline devices stay here
        public static final String INSTALLED = "installed";
        public static final String NEEDS_TRUST = "needs_trust";
        public static final String REMOVED = "removed";
        public static final String NO_TOOLS = "no_tools";   // none of the selected tools is on the device
        public static final String SKIPPED = "skipped";     // the Akto agent is installed and manages the hooks
        public static final String FAILED = "failed";

        private String agentId;
        private String computerName;
        private String platform;
        private List<String> needsTrust = new ArrayList<>();
        private String status = WAITING;
        private List<String> hooks = new ArrayList<>();     // <user>/<tool>
        private List<String> failed = new ArrayList<>();    // <user>/<tool>
        private String message;
        private int finishedTs;                             // when a poll first saw the task finished

        public Device(String agentId, String computerName) {
            this.agentId = agentId;
            this.computerName = computerName;
        }
    }
}
