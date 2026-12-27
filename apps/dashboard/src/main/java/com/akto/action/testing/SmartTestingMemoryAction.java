package com.akto.action.testing;

import com.akto.action.UserAction;
import com.akto.dao.context.Context;
import com.akto.dao.testing.SmartTestingMemoryDao;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.mongodb.BasicDBObject;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

/**
 * Smart testing memory in the dashboard: which API hosts smart testing remembers facts about, the facts of one host,
 * and forgetting them (one fact, one kind, or everything for a host). The smart testing service writes them through
 * cyborg; nothing here changes a fact, it can only be forgotten.
 */
public class SmartTestingMemoryAction extends UserAction {

    private static final LoggerMaker loggerMaker = new LoggerMaker(SmartTestingMemoryAction.class, LogDb.DASHBOARD);

    // request
    private String host;
    private List<String> kinds;
    private String kind;
    private String key;

    // response
    private List<BasicDBObject> smartTestingMemoryHosts;
    private List<BasicDBObject> smartTestingMemory;
    private long deleted;

    public String fetchSmartTestingMemoryHosts() {
        try {
            smartTestingMemoryHosts = SmartTestingMemoryDao.instance.fetchHosts();
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSmartTestingMemoryHosts " + e.getMessage());
            addActionError("Could not load smart testing memory");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    /** A host's active facts, newest first; expired ones are included so people see (and can forget) everything. */
    public String fetchSmartTestingMemory() {
        if (StringUtils.isBlank(host)) {
            addActionError("Host is required");
            return ERROR.toUpperCase();
        }
        try {
            smartTestingMemory = SmartTestingMemoryDao.instance.fetch(host, kinds, 0, true,
                    SmartTestingMemoryDao.MAX_FETCH_LIMIT, Context.now());
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in fetchSmartTestingMemory " + e.getMessage());
            addActionError("Could not load smart testing memory");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public String forgetSmartTestingMemory() {
        String error = SmartTestingMemoryDao.deleteRequestError(host, kind, key);
        if (error != null) {
            addActionError(StringUtils.capitalize(error));
            return ERROR.toUpperCase();
        }
        try {
            deleted = SmartTestingMemoryDao.instance.delete(host,
                    StringUtils.isBlank(kind) ? null : SmartTestingMemoryDao.parseKind(kind),
                    StringUtils.isBlank(key) ? null : key);
        } catch (Exception e) {
            loggerMaker.errorAndAddToDb(e, "Error in forgetSmartTestingMemory " + e.getMessage());
            addActionError("Could not forget smart testing memory");
            return ERROR.toUpperCase();
        }
        return SUCCESS.toUpperCase();
    }

    public void setHost(String host) { this.host = host; }
    public void setKinds(List<String> kinds) { this.kinds = kinds; }
    public void setKind(String kind) { this.kind = kind; }
    public void setKey(String key) { this.key = key; }

    public List<BasicDBObject> getSmartTestingMemoryHosts() { return smartTestingMemoryHosts; }
    public List<BasicDBObject> getSmartTestingMemory() { return smartTestingMemory; }
    public long getDeleted() { return deleted; }
}
