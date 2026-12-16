package com.akto;

import com.akto.dao.CustomRoleDao;
import com.akto.dao.RBACDao;
import com.akto.dao.context.Context;
import com.akto.dto.rbac.UsersCollectionsList;
import com.akto.util.enums.GlobalEnums.CONTEXT_SOURCE;
import com.mongodb.ConnectionString;

import org.junit.AfterClass;
import org.junit.BeforeClass;

import de.flapdoodle.embed.mongo.MongodExecutable;
import de.flapdoodle.embed.mongo.MongodProcess;
import de.flapdoodle.embed.mongo.MongodStarter;
import de.flapdoodle.embed.mongo.config.ImmutableMongodConfig;
import de.flapdoodle.embed.mongo.config.Net;
import de.flapdoodle.embed.mongo.distribution.Version;

public class MongoBasedTest {

    public static final int ACCOUNT_ID = 12389;

    public static MongodExecutable mongodExe;
    public static MongodProcess mongod;


    @BeforeClass
    public static void beforeClass() throws Exception {
        resetRequestState();
        MongodStarter starter = MongodStarter.getDefaultInstance();
        String bindIp = "localhost";
        ImmutableMongodConfig mongodConfig = ImmutableMongodConfig.builder()
        .version(Version.Main.PRODUCTION)
        .net(new Net(bindIp, 27019, false))
        .build();
        mongodExe = starter.prepare(mongodConfig);
        mongod = mongodExe.start();
        DaoInit.init(new ConnectionString("mongodb://localhost:27019"));
        Context.accountId.set(ACCOUNT_ID);
    }

    // No reset: each class resets on start, and later non-Mongo classes still read the account id.
    @AfterClass
    public static void afterClass() throws Exception {
        if (mongod != null) {
            mongod.stop();
            mongodExe.stop();
        }
    }

    private static void resetRequestState() {
        // Surefire reuses the JVM and all classes use the same account with a fresh database.
        Context.resetContextThreadLocals();
        RBACDao.clearAccountCache(ACCOUNT_ID);
        CustomRoleDao.clearRoleCache(ACCOUNT_ID);
        UsersCollectionsList.deleteAccountCollectionIdsFromCache(ACCOUNT_ID);
        for (CONTEXT_SOURCE source : CONTEXT_SOURCE.values()) {
            UsersCollectionsList.deleteContextCollectionsForUser(ACCOUNT_ID, source);
        }
    }
}
