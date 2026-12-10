package com.akto.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class KafkaUtilsMaxRequestSizeTest {

    @Test
    public void validValueIsParsed() {
        assertEquals(Integer.valueOf(10485760), KafkaUtils.parseOptionalPositiveInt(" 10485760 "));
    }

    @Test
    public void unsetBlankInvalidOrNonPositiveFallBackToKafkaDefault() {
        assertNull(KafkaUtils.parseOptionalPositiveInt(null));
        assertNull(KafkaUtils.parseOptionalPositiveInt(""));
        assertNull(KafkaUtils.parseOptionalPositiveInt("10MB"));
        assertNull(KafkaUtils.parseOptionalPositiveInt("0"));
        assertNull(KafkaUtils.parseOptionalPositiveInt("-5"));
    }
}
