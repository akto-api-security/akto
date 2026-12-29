package com.akto.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SecretUtilsTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private String fileWith(String contents) throws IOException {
        File file = folder.newFile();
        Files.write(file.toPath(), contents.getBytes(StandardCharsets.UTF_8));
        return file.getPath();
    }

    private static String read(String value, String fileSpec) {
        Map<String, String> env = new HashMap<>();
        env.put("TOKEN", value);
        env.put("TOKEN_FILE", fileSpec);
        return SecretUtils.readSecret("TOKEN", env);
    }

    @Test
    public void readsEnvVarWhenNoFileIsConfigured() {
        assertEquals("from-env", read("from-env", null));
        assertEquals("from-env", read("from-env", " "));
        assertNull(SecretUtils.readSecret("TOKEN", Collections.emptyMap()));
    }

    @Test
    public void fileWinsAndTrailingNewlineIsDropped() throws IOException {
        assertEquals("from-file", read("from-env", fileWith("from-file\n")));
    }

    @Test
    public void readsFieldOfJsonFile() throws IOException {
        assertEquals("abc", read(null, fileWith("{\"token\":\"abc\"}") + ":token"));
    }

    @Test
    public void brokenFileNeverFallsBackToEnvVar() throws IOException {
        assertNull(read("from-env", new File(folder.getRoot(), "missing").getPath()));
        assertNull(read("from-env", fileWith("\n")));
        assertNull(read("from-env", fileWith("{}") + ":token"));
    }
}
