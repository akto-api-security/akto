package com.akto.testing.smart_testing;

import java.io.File;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.akto.util.Constants;

/**
 * Smart testing runs inside this module: its engine is bundled in the image (SMART_TESTING_HOME) and started here as a
 * local process the first time a run turns smart testing on - never for runs without it. It is told to make no call
 * to Akto (AKTO_CALLS_ENABLED=false): this module sends it everything it needs (SmartTestingInputs). It is stopped
 * when this module exits.
 */
public final class SmartTestingProcess {

    private static final LoggerMaker loggerMaker = new LoggerMaker(SmartTestingProcess.class, LogDb.TESTING);
    private static final String HOME = System.getenv().getOrDefault("SMART_TESTING_HOME", "/app/smart-testing");
    private static final int START_TIMEOUT_SECS = 60;
    // all the engine gets from this module's environment: never its database, blob storage or Kafka credentials
    static final List<String> INHERITED_ENV = Arrays.asList("PATH", "HOME", "LANG", "TZ", "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY",
            "http_proxy", "https_proxy", "no_proxy", "SSL_CERT_FILE", "REQUESTS_CA_BUNDLE", "LOG_LEVEL", "PENTEST_TIMEOUT_SECS",
            "PENTEST_MAX_ATTEMPTS", "AZURE_API_VERSION", "OLLAMA_MODEL_URL", "BLOCKED_NAMES");

    private static Process process;
    private static boolean hookAdded;

    private SmartTestingProcess() {}

    /** True when smart testing answers on its address; starts the bundled engine first when it isn't running. */
    public static synchronized boolean ensureRunning() {
        String baseUrl = Constants.AUTOMATED_AGENT_BASE_URL;
        if (healthy(baseUrl)) return true;
        URI uri = URI.create(baseUrl);
        if (!isLocal(uri.getHost())) {
            loggerMaker.errorAndAddToDb("Smart testing at " + baseUrl + " does not answer", LogDb.TESTING);
            return false;
        }
        File main = new File(HOME, "main.py");
        if (!main.isFile()) {
            loggerMaker.errorAndAddToDb("Smart testing is not bundled in this image (" + main + " missing)", LogDb.TESTING);
            return false;
        }
        if (process != null && process.isAlive()) process.destroy();
        try {
            ProcessBuilder builder = new ProcessBuilder(python(), "main.py").directory(new File(HOME)).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.appendTo(new File(System.getProperty("java.io.tmpdir"), "smart-testing.log")));
            Map<String, String> env = builder.environment();
            env.clear();
            for (String name : INHERITED_ENV) {
                String value = System.getenv(name);
                if (value != null) env.put(name, value);
            }
            env.put("HOST", "127.0.0.1"); // reachable from this container only
            env.put("PORT", String.valueOf(uri.getPort() > 0 ? uri.getPort() : 8000));
            env.put("AKTO_CALLS_ENABLED", "false"); // no cyborg / database-abstractor: everything comes with each request
            env.put("PLANNER_MODEL", System.getenv().getOrDefault("SMART_TESTING_PLANNER_MODEL", "akto-agent"));
            env.put("VALIDATOR_MODEL", System.getenv().getOrDefault("SMART_TESTING_VALIDATOR_MODEL", "akto-agent"));
            env.put("RUN_ARTIFACTS_DIR", new File(System.getProperty("java.io.tmpdir"), "smart-testing-runs").getPath());
            env.put("ENDPOINT_NOTES_FILE", new File(HOME, "state/endpoint_notes.json").getPath());
            process = builder.start();
            if (!hookAdded) {
                Runtime.getRuntime().addShutdownHook(new Thread(SmartTestingProcess::stop));
                hookAdded = true;
            }
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb("Smart testing could not be started: " + e.getMessage(), LogDb.TESTING);
            return false;
        }
        for (int i = 0; i < START_TIMEOUT_SECS * 2; i++) {
            if (healthy(baseUrl)) {
                loggerMaker.infoAndAddToDb("Smart testing started at " + baseUrl, LogDb.TESTING);
                return true;
            }
            if (!process.isAlive()) break;
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        loggerMaker.errorAndAddToDb("Smart testing did not start (see smart-testing.log)", LogDb.TESTING);
        return false;
    }

    public static synchronized void stop() {
        if (process != null && process.isAlive()) {
            process.destroy();
            loggerMaker.infoAndAddToDb("Smart testing stopped", LogDb.TESTING);
        }
        process = null;
    }

    static boolean isLocal(String host) {
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host);
    }

    private static String python() {
        File venv = new File(HOME, "venv/bin/python");
        return venv.canExecute() ? venv.getPath() : "python3";
    }

    private static boolean healthy(String baseUrl) {
        try {
            HttpURLConnection connection = (HttpURLConnection) new URL(baseUrl + "/health").openConnection();
            connection.setConnectTimeout(1000);
            connection.setReadTimeout(2000);
            return connection.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        }
    }
}
