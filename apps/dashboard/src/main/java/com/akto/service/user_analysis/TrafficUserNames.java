package com.akto.service.user_analysis;

import com.akto.dao.agentic_sessions.UserAnalysisDataDao;
import com.akto.service.atlas.AtlasPeopleService;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Works out which traffic usernames (the emails the cron stores) a People-list username stands for.
 *
 * The People list names a hook-only person by a display name or handle ("Jane Doe", "jane-doe"),
 * while traffic carries the email ("jane.doe@corp.com"), so equality finds nothing. The same rule the
 * People list uses to fold one person's names together ({@link AtlasPeopleService#personKey}) is
 * applied here: the part before "@", lower-cased, letters and digits only.
 *
 * Two different people can share a key ("j.smith" and "jsmith"). Showing one person the other's
 * activity is worse than showing nothing, so when the key is shared by more than one traffic user only
 * the names equal to the caller's own (ignoring case) are used.
 */
public final class TrafficUserNames {

    /** One person is only ever written a few ways; this bounds the $in that follows. */
    public static final int MAX_VARIANTS = 10;

    private TrafficUserNames() {}

    /** Reads the known traffic usernames from the database; a failed read propagates (it is not "no match"). */
    public static List<String> lookup(String callerName) {
        return resolve(callerName, UserAnalysisDataDao.instance.distinctUserNames());
    }

    /**
     * The traffic usernames to query for, as stored. Always contains the caller's own name when it is
     * a known traffic name; empty only when the caller names no one and nothing matches.
     */
    public static List<String> resolve(String callerName, Collection<String> knownNames) {
        String caller = callerName == null ? "" : callerName.trim();
        if (caller.isEmpty()) return new ArrayList<>();

        // Same person in different casings ("Jane@x.com", "jane@x.com") is one person, not a clash.
        Map<String, List<String>> byPerson = new LinkedHashMap<>();
        String callerKey = AtlasPeopleService.personKey(caller);
        if (knownNames != null) {
            for (String known : knownNames) {
                if (known == null || known.isEmpty()) continue;
                boolean sameName = known.equalsIgnoreCase(caller);
                if (sameName || (!callerKey.isEmpty() && callerKey.equals(AtlasPeopleService.personKey(known)))) {
                    byPerson.computeIfAbsent(known.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(known);
                }
            }
        }

        Set<String> out = new LinkedHashSet<>();
        if (byPerson.size() <= 1) {
            for (List<String> names : byPerson.values()) out.addAll(names);
        } else {
            List<String> own = byPerson.get(caller.toLowerCase(Locale.ROOT));
            if (own != null) out.addAll(own);
        }
        List<String> result = new ArrayList<>(out);
        return result.size() <= MAX_VARIANTS ? result : new ArrayList<>(result.subList(0, MAX_VARIANTS));
    }
}
