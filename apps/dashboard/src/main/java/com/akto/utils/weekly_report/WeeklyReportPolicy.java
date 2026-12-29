package com.akto.utils.weekly_report;

import com.akto.action.UserPermissionsAction;
import com.akto.dao.ConfigsDao;
import com.akto.dao.RBACDao;
import com.akto.dao.RbacCacheVersionDao;
import com.akto.dao.UsersDao;
import com.akto.dto.Config.WeeklyReportConfig;
import com.akto.dto.RBAC;
import com.akto.dto.User;
import com.akto.dto.rbac.UsersCollectionsList;
import com.mongodb.ReadPreference;
import com.mongodb.client.model.Filters;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The whitelist restricts access in addition to ordinary product permissions. Never expose the login to the client. */
public final class WeeklyReportPolicy {
    // Keep aligned with the product switcher's Argus/Atlas-only exception in Headers.js.
    private static final List<Integer> ARGUS_ATLAS_ONLY = Arrays.asList(1767812031);

    private WeeklyReportPolicy() {}

    public static WeeklyReportConfig load() {
        // Also decode plain documents created in mongosh, without the polymorphic Config discriminator.
        WeeklyReportConfig config = ConfigsDao.instance.getMCollection()
                .withDocumentClass(WeeklyReportConfig.class).withReadPreference(ReadPreference.primary())
                .find(Filters.eq("_id", WeeklyReportConfig.CONFIG_ID)).first();
        return config == null ? new WeeklyReportConfig() : config;
    }

    /** Optional local test-only launch must never start live production deliveries. */
    public static boolean canSchedule(WeeklyReportConfig config, boolean local, String localMode) {
        return config.isEnabled() && (!local || "true".equalsIgnoreCase(localMode)
                || ("test".equalsIgnoreCase(localMode) && config.isWhitelistEnabled()));
    }

    public static boolean permits(WeeklyReportConfig config, User user) {
        if (user == null) return false;
        if (!config.isWhitelistEnabled()) return true;
        return user.getLogin() != null && whitelistedLogins(config).contains(user.getLogin().toLowerCase(Locale.ROOT));
    }

    /** Exact candidates for the login index, including the normalized form of mixed-case input. */
    public static Set<String> whitelistedLogins(WeeklyReportConfig config) {
        List<String> configured = config.getWhitelistedEmails();
        if (configured == null) configured = Collections.singletonList(config.getWhitelistedEmail());
        Set<String> logins = new LinkedHashSet<>();
        for (String value : configured) {
            String login = StringUtils.trimToEmpty(value);
            if (login.isEmpty()) continue;
            logins.add(login);
            logins.add(login.toLowerCase(Locale.ROOT));
        }
        return logins;
    }

    public static boolean productAvailable(int accountId, WeeklyReportCategory category) {
        return category != null && (category != WeeklyReportCategory.API || !ARGUS_ATLAS_ONLY.contains(accountId));
    }

    public static boolean member(User user, int accountId) {
        return user != null && user.getAccounts() != null && user.getAccounts().containsKey(String.valueOf(accountId));
    }

    /**
     * Any role in the product may open the report; the report's APIs decide what it shows.
     * Context source must be set to the requested category before resolving the role.
     */
    public static boolean canView(User user, int accountId, WeeklyReportCategory category) {
        if (!productAvailable(accountId, category) || !member(user, accountId)) return false;
        RbacCacheVersionDao.syncIfChanged(accountId);
        return RBACDao.getCurrentRoleForUser(user.getId(), accountId) != RBAC.Role.NO_ACCESS
                && category.isEnabledFor(accountId) && permits(load(), user);
    }

    /** The user's role in the current product: a built-in role's enum name, or a custom role's own name. */
    public static String roleName(int userId, int accountId) {
        RBAC rbac = RBACDao.getCurrentRBACForUser(userId, accountId);
        String name = rbac == null ? null : RBACDao.instance.fetchRole(rbac);
        // Same default as RBACDao.getCurrentRoleForUser
        if (name == null) return RBAC.Role.MEMBER.name();
        RBAC.Role builtIn = RBAC.Role.fromName(name);
        return builtIn == null ? name : builtIn.name();
    }

    /**
     * Changes whenever what the user can see in the current product changes, and only then.
     * Null once they are no longer in the account: the user in their session can be out of date.
     */
    public static String accessFingerprint(User user, int accountId) {
        RbacCacheVersionDao.syncIfChanged(accountId);
        if (!member(UsersDao.instance.findOne(Filters.eq("_id", user.getId())), accountId)) return null;
        List<Integer> collections = UsersCollectionsList.getAssignedCollectionIds(user.getId(), accountId);
        return DigestUtils.sha256Hex(RBACDao.getCurrentRoleForUser(user.getId(), accountId)
                + "|" + new TreeMap<>(UserPermissionsAction.featureAccess(user, accountId))
                + "|" + (collections == null ? "all" : new TreeSet<>(collections)));
    }
}
