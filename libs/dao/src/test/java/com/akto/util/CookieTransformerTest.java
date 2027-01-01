package com.akto.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class CookieTransformerTest {

    // "=" inside, at the start, at the end and repeated
    private static final List<String> VALUES_WITH_EQUALS = Arrays.asList("uid=42", "=abc", "abc=", "a=b==", "=");

    private static List<String> cookieHeader(String value) {
        return new ArrayList<>(Collections.singletonList(value));
    }

    @Test
    public void testIsKeyPresentWithEqualsInValue() {
        for (String value : VALUES_WITH_EQUALS) {
            List<String> cookieList = cookieHeader("theme=dark; session=" + value);
            assertTrue(value, CookieTransformer.isKeyPresentInCookie(cookieList, "SESSION"));
        }
    }

    @Test
    public void testModifyCookieWithEqualsInValue() {
        for (String value : VALUES_WITH_EQUALS) {
            List<String> cookieList = cookieHeader("session=" + value + ";theme=dark");
            CookieTransformer.modifyCookie(cookieList, "session", "new");
            assertEquals(value, cookieHeader("session=new;theme=dark"), cookieList);
        }
    }

    @Test
    public void testDeleteCookieWithEqualsInValue() {
        for (String value : VALUES_WITH_EQUALS) {
            List<String> cookieList = cookieHeader("session=" + value + ";theme=dark");
            CookieTransformer.deleteCookie(cookieList, "session", null);
            // the "null" left in place of the deleted cookie is handled separately
            assertEquals(value, cookieHeader("null;theme=dark"), cookieList);
        }
    }

    @Test
    public void testDeleteCookieKeepsFullValueOfOtherCookies() {
        List<String> cookieList = cookieHeader("session=abc; pref=lang=en; token=YWI==");
        CookieTransformer.deleteCookie(cookieList, "session", null);
        assertEquals(cookieHeader("null;pref=lang=en;token=YWI=="), cookieList);
    }

    @Test
    public void testCookieWithoutValueIsIgnored() {
        assertFalse(CookieTransformer.isKeyPresentInCookie(cookieHeader("session="), "session"));
        assertFalse(CookieTransformer.isKeyPresentInCookie(cookieHeader("session"), "session"));
    }
}
