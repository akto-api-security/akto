package com.akto.dao;

import com.akto.dao.context.Context;
import com.mongodb.ReadPreference;

abstract public class AccountsContextDao<T> extends MCollection<T> {
    protected AccountsContextDao() {}

    protected AccountsContextDao(ReadPreference readPreference) {
        super(readPreference);
    }

    @Override
    public String getDBName() {
        return Context.accountId.get()+"";
    }
}
