package com.akto.account_job_executor.executor.executors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class BinaryConnectorRunnerTest {

    @Test
    public void takesTheLastStateLine() {
        assertEquals("{\"b\":2}", BinaryConnectorRunner.extractState("log\nAKTO_STATE={\"a\":1}\nmore\nAKTO_STATE={\"b\":2}\r\n"));
    }

    @Test
    public void noStateIsNull() {
        assertNull(BinaryConnectorRunner.extractState("done\nSTATE=x\n  AKTO_STATE=indented\n"));
        assertNull(BinaryConnectorRunner.extractState("AKTO_STATE=\n"));
        assertNull(BinaryConnectorRunner.extractState(null));
    }
}
