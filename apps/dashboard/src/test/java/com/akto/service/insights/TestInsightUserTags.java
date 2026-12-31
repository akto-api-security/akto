package com.akto.service.insights;

import com.akto.dto.AgenticUsers;
import com.akto.dto.DeviceTag;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;

public class TestInsightUserTags {
    private static AgenticUsers user(DeviceTag... tags) {
        AgenticUsers user = new AgenticUsers();
        user.setUserName("alex");
        user.setDeviceTags(Arrays.asList(tags));
        return user;
    }

    @Test
    public void duplicateLoginsKeepDistinctTagsInEitherOrder() {
        DeviceTag team = new DeviceTag("team", "design", "manual", 0, null);
        DeviceTag group = new DeviceTag("group", "west", "manual", 0, null);
        DeviceTag copy = new DeviceTag("team", "design", "okta", 0, null);
        assertEquals(Arrays.asList(team, group), InsightDataLoader.userTagsOf(
                Arrays.asList(user(team), user(group, copy), user())).get("alex"));
        assertEquals(Arrays.asList(group, copy), InsightDataLoader.userTagsOf(
                Arrays.asList(user(), user(group, copy), user(team))).get("alex"));
    }
}
