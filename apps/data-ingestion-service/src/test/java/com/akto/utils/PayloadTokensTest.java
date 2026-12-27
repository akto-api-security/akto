package com.akto.utils;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PayloadTokensTest {
    @Test
    public void countsOrdinaryPayloadsIncludingLiteralSpecialTokens() {
        assertEquals(0, PayloadTokens.count(""));
        assertEquals(2, PayloadTokens.count("hello world"));
        assertEquals(1, PayloadTokens.count("{}"));
        assertEquals(7, PayloadTokens.count("<|endoftext|>"));
    }
}
