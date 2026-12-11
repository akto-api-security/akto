package com.akto.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class TestCookieTransformer {

    private static List<String> cookieHeader(String value) {
        return new ArrayList<>(Collections.singletonList(value));
    }

    @Test
    public void testDeleteCookieRemovesOnlyThatCookie() {
        List<String> cookieList = cookieHeader("session=abc123; theme=dark");

        CookieTransformer.deleteCookie(cookieList, "session", null);

        assertEquals(Collections.singletonList("theme=dark"), cookieList);
    }

    @Test
    public void testDeleteCookieKeepsOtherCookiesWithEqualsInValue() {
        List<String> cookieList = cookieHeader("session=abc123; pref=lang=en; token=YWJjZA==");

        CookieTransformer.deleteCookie(cookieList, "session", null);

        assertEquals(Collections.singletonList("pref=lang=en;token=YWJjZA=="), cookieList);
    }

    @Test
    public void testDeleteOnlyCookieLeavesEmptyHeader() {
        List<String> cookieList = cookieHeader("session=abc123");

        CookieTransformer.deleteCookie(cookieList, "SESSION", null);

        assertEquals(Collections.singletonList(""), cookieList);
    }

    @Test
    public void testModifyCookieWithEqualsInValue() {
        List<String> cookieList = cookieHeader("session=a=b; theme=dark");

        assertTrue(CookieTransformer.isKeyPresentInCookie(cookieList, "session"));
        CookieTransformer.modifyCookie(cookieList, "session", "xyz");

        assertEquals(Collections.singletonList("session=xyz; theme=dark"), cookieList);
    }
}
