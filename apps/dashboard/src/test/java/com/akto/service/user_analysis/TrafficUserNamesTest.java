package com.akto.service.user_analysis;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class TrafficUserNamesTest {

    private static final List<String> KNOWN = Arrays.asList(
        "jane.doe@corp.com", "bob@corp.com", "carol.king@corp.com");

    @Test
    public void aHookDisplayNameResolvesToTheTrafficEmail() {
        assertEquals(List.of("jane.doe@corp.com"), TrafficUserNames.resolve("Jane Doe", KNOWN));
        assertEquals(List.of("jane.doe@corp.com"), TrafficUserNames.resolve("jane-doe", KNOWN));
        assertEquals(List.of("carol.king@corp.com"), TrafficUserNames.resolve("Carol  King", KNOWN));
    }

    @Test
    public void anEmailResolvesToItselfIgnoringCase() {
        assertEquals(List.of("bob@corp.com"), TrafficUserNames.resolve("Bob@Corp.com", KNOWN));
    }

    @Test
    public void oneVariantPerCasingOfTheSamePersonAreAllUsed() {
        List<String> got = TrafficUserNames.resolve("Jane Doe", Arrays.asList("Jane.Doe@corp.com", "jane.doe@corp.com"));
        assertEquals(Arrays.asList("Jane.Doe@corp.com", "jane.doe@corp.com"), got);
    }

    @Test
    public void whenTwoPeopleShareAKeyOnlyTheCallersOwnNameIsUsed() {
        List<String> known = Arrays.asList("j.smith@corp.com", "jsmith@other.com");
        // A display name cannot tell them apart: show neither person's activity.
        assertTrue(TrafficUserNames.resolve("J Smith", known).isEmpty());
        // An email names exactly one of them.
        assertEquals(List.of("jsmith@other.com"), TrafficUserNames.resolve("jsmith@other.com", known));
    }

    @Test
    public void nothingMatchesNothingAndBlankNamesResolveToNothing() {
        assertTrue(TrafficUserNames.resolve("Zed Nobody", KNOWN).isEmpty());
        assertTrue(TrafficUserNames.resolve("  ", KNOWN).isEmpty());
        assertTrue(TrafficUserNames.resolve(null, KNOWN).isEmpty());
        assertTrue(TrafficUserNames.resolve("Jane Doe", null).isEmpty());
    }

    @Test
    public void aNameWithNoLettersOrDigitsDoesNotMatchEveryoneWithAnEmptyKey() {
        assertTrue(TrafficUserNames.resolve("---", Arrays.asList("...@corp.com", "bob@corp.com")).isEmpty());
    }

    @Test
    public void variantsAreCapped() {
        // 16 different casings of one address are one person, but the query list stays bounded.
        List<String> known = new ArrayList<>();
        for (int mask = 0; mask < 16; mask++) {
            StringBuilder sb = new StringBuilder("jane@corp.com");
            for (int bit = 0; bit < 4; bit++) if ((mask & (1 << bit)) != 0) sb.setCharAt(bit, Character.toUpperCase(sb.charAt(bit)));
            known.add(sb.toString());
        }
        assertEquals(TrafficUserNames.MAX_VARIANTS, TrafficUserNames.resolve("Jane", known).size());
    }
}
