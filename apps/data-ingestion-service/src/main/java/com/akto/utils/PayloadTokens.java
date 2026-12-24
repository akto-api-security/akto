package com.akto.utils;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;

/** Stable local measure of payload size, independent of the guard model selected. */
public final class PayloadTokens {
    private static final EncodingRegistry REGISTRY = Encodings.newLazyEncodingRegistry();

    private PayloadTokens() {}

    public static int count(String payload) {
        return REGISTRY.getEncoding(EncodingType.CL100K_BASE).countTokensOrdinary(payload);
    }
}
