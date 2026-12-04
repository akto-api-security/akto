package com.akto.util;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Checks the NVD CVE API does not make: that a CVE was not rejected, and that the installed version is inside the ranges it lists for the product. */
public final class NvdCveFilter {

    // CPE 2.3 field order: cpe:2.3:part:vendor:product:version:update:edition:language:sw_edition:target_sw:target_hw:other
    private static final int VERSION_FIELD_INDEX = 5;
    private static final int TARGET_SW_FIELD_INDEX = 10;

    // operating systems no installed desktop app runs on; a CVE that names only these is about the mobile or Chromebook build of a product
    private static final Set<String> NON_DESKTOP_PLATFORMS = new HashSet<>(Arrays.asList(
            "google:android", "apple:iphone_os", "apple:ipados", "apple:watchos", "apple:tvos", "google:chrome_os"));

    private NvdCveFilter() {}

    /** True for a CVE NVD marks as rejected, which no longer describes a vulnerability. */
    @SuppressWarnings("unchecked")
    public static boolean isRejected(Map<String, Object> cve) {
        if ("rejected".equalsIgnoreCase(String.valueOf(cve.get("vulnStatus")))) {
            return true;
        }
        if (cve.get("descriptions") instanceof List) {
            for (Object entry : (List<Object>) cve.get("descriptions")) {
                if (entry instanceof Map && "en".equals(((Map<String, Object>) entry).get("lang"))
                        && String.valueOf(((Map<String, Object>) entry).get("value")).startsWith("** REJECT **")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True when the CVE names the product as vulnerable at the given version; an unreadable version is matched on the product alone. */
    public static boolean affectsVersion(Map<String, Object> cve, String vendor, String product, String version) {
        String criteriaPrefix = "cpe:2.3:a:" + vendor + ":" + product + ":";
        for (Map<String, Object> match : cpeMatches(cve)) {
            if (matches(match, criteriaPrefix, version)) {
                return true;
            }
        }
        return false;
    }

    /** False when the CVE names operating systems and none is a desktop one, such as "Chrome on Android". */
    public static boolean runsOnDesktop(Map<String, Object> cve) {
        boolean named = false;
        for (Map<String, Object> match : cpeMatches(cve)) {
            Object criteria = match.get("criteria");
            if (criteria == null || !criteria.toString().startsWith("cpe:2.3:o:")) {
                continue;
            }
            String[] fields = criteria.toString().split(":");
            if (fields.length < 5) {
                continue;
            }
            named = true;
            if (!NON_DESKTOP_PLATFORMS.contains(fields[3] + ":" + fields[4])) {
                return true;
            }
        }
        return !named;
    }

    // every cpeMatch of every node of every configuration of the CVE
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> cpeMatches(Map<String, Object> cve) {
        List<Map<String, Object>> matches = new ArrayList<>();
        if (!(cve.get("configurations") instanceof List)) {
            return matches;
        }
        for (Object configObj : (List<Object>) cve.get("configurations")) {
            if (!(configObj instanceof Map) || !(((Map<String, Object>) configObj).get("nodes") instanceof List)) {
                continue;
            }
            for (Object nodeObj : (List<Object>) ((Map<String, Object>) configObj).get("nodes")) {
                if (!(nodeObj instanceof Map) || !(((Map<String, Object>) nodeObj).get("cpeMatch") instanceof List)) {
                    continue;
                }
                for (Object matchObj : (List<Object>) ((Map<String, Object>) nodeObj).get("cpeMatch")) {
                    if (matchObj instanceof Map) {
                        matches.add((Map<String, Object>) matchObj);
                    }
                }
            }
        }
        return matches;
    }

    private static boolean matches(Map<String, Object> match, String criteriaPrefix, String version) {
        Object criteria = match.get("criteria");
        if (criteria == null || !criteria.toString().startsWith(criteriaPrefix) || !Boolean.TRUE.equals(match.get("vulnerable"))) {
            return false;
        }
        String[] fields = criteria.toString().split(":");
        // the lookup wildcards target_sw, so a plugin or extension edition with its own version track must not match a desktop install of the same product
        String targetSw = fields.length > TARGET_SW_FIELD_INDEX ? fields[TARGET_SW_FIELD_INDEX] : "*";
        if (!"*".equals(targetSw)) {
            return false;
        }

        String installed = clean(version);
        if (installed.isEmpty()) {
            return true;
        }
        boolean ranged = false;
        if (match.get("versionStartIncluding") != null) {
            ranged = true;
            if (compareVersions(installed, match.get("versionStartIncluding").toString()) < 0) return false;
        }
        if (match.get("versionStartExcluding") != null) {
            ranged = true;
            if (compareVersions(installed, match.get("versionStartExcluding").toString()) <= 0) return false;
        }
        if (match.get("versionEndIncluding") != null) {
            ranged = true;
            if (compareVersions(installed, match.get("versionEndIncluding").toString()) > 0) return false;
        }
        if (match.get("versionEndExcluding") != null) {
            ranged = true;
            if (compareVersions(installed, match.get("versionEndExcluding").toString()) >= 0) return false;
        }
        if (ranged) {
            return true;
        }
        String listed = fields.length > VERSION_FIELD_INDEX ? fields[VERSION_FIELD_INDEX] : "*";
        // "*" and "-" name no version, so the CVE covers every one
        return "*".equals(listed) || "-".equals(listed) || compareVersions(installed, listed) == 0;
    }

    // an installed version may carry a leading "v" or a build note after a space
    private static String clean(String version) {
        if (version == null) {
            return "";
        }
        String text = version.trim().split("\\s+")[0];
        return text.replaceFirst("^[vV](?=\\d)", "");
    }

    /** Numbers compare as numbers, so 4.10.0 is after 4.6.0; a missing part counts as 0, and a word such as beta sorts before the release it precedes. */
    public static int compareVersions(String a, String b) {
        String[] left = clean(a).toLowerCase(Locale.ROOT).split("[._+\\-]");
        String[] right = clean(b).toLowerCase(Locale.ROOT).split("[._+\\-]");
        for (int i = 0; i < Math.max(left.length, right.length); i++) {
            String l = i < left.length ? left[i] : "0";
            String r = i < right.length ? right[i] : "0";
            int result = comparePart(l, r, i >= left.length, i >= right.length);
            if (result != 0) {
                return result;
            }
        }
        return 0;
    }

    private static int comparePart(String l, String r, boolean leftMissing, boolean rightMissing) {
        boolean lNum = isNumber(l), rNum = isNumber(r);
        if (lNum && rNum) {
            return new BigInteger(l).compareTo(new BigInteger(r));
        }
        if (lNum) {
            // a word on the right (beta, rc) comes before the release it belongs to, unless the right side simply ran out
            return rightMissing ? new BigInteger(l).signum() : 1;
        }
        if (rNum) {
            return leftMissing ? -new BigInteger(r).signum() : -1;
        }
        return l.compareTo(r);
    }

    private static boolean isNumber(String part) {
        return !part.isEmpty() && part.chars().allMatch(Character::isDigit);
    }
}
