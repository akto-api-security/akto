package com.akto.service.agentic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.akto.service.agentic.ComponentContentService.Kind;
import com.mongodb.BasicDBObject;

public class ComponentContentServiceTest {

    private static String sampleWithBody(String bodyJson) {
        return new BasicDBObject("requestPayload", bodyJson).toJson();
    }

    @Test
    public void skillSample_buildsMarkdownHeaderAndEvidenceOffset() {
        String body = "{\"skill_name\":\"Deploy\",\"skill_description\":\"ships it\",\"skill_content\":\"steps\","
                + "\"skill_annotations\":[{\"start\":0,\"end\":2}],\"skill_verdict\":{\"isMalicious\":false}}";
        BasicDBObject out = ComponentContentService.parseSample(Kind.SKILL, sampleWithBody(body), "deploy");

        assertNotNull(out);
        String header = "# Deploy\n\n**ships it**\n\n";
        assertEquals(header + "steps", out.getString("markdown"));
        BasicDBObject evidence = (BasicDBObject) out.get("evidence");
        assertEquals(header.length(), evidence.getInt("contentOffset"));
        assertEquals(1, ((List<?>) evidence.get("annotations")).size());
    }

    @Test
    public void sampleOfAnotherSkill_isNotReturned() {
        String body = "{\"skill_name\":\"Other\",\"skill_content\":\"x\"}";
        assertNull(ComponentContentService.parseSample(Kind.SKILL, sampleWithBody(body), "deploy"));
    }

    // A Claude Compliance audit event stored on /skills/<name>: the name is under details, there is no
    // skill_content. It is not skill content, so it must not be returned as if it were.
    @Test
    public void complianceAuditEvent_isNotSkillContent() {
        String body = "{\"details\":{\"scope\":\"personal\",\"skill_id\":\"skill_01\",\"skill_name\":\"weekly-qa-report\","
                + "\"skill_version\":\"1\"},\"type\":\"claude_skill_created\"}";
        assertNull(ComponentContentService.parseSample(Kind.SKILL, sampleWithBody(body), "weekly-qa-report"));
    }

    @Test
    public void requestBodyFormat_isReadToo() {
        String sample = "{\"request\":{\"body\":\"{\\\"skill_name\\\":\\\"deploy\\\",\\\"skill_content\\\":\\\"c\\\"}\"}}";
        BasicDBObject out = ComponentContentService.parseSample(Kind.SKILL, sample, "deploy");
        assertNotNull(out);
        assertTrue(out.getString("markdown").endsWith("c"));
    }

    @Test
    public void agentSample_returnsContentOnly_evenWhenEmpty() {
        BasicDBObject out = ComponentContentService.parseSample(
                Kind.AGENT, sampleWithBody("{\"agent_name\":\"Helper\"}"), "helper");
        assertNotNull(out);
        assertEquals("", out.getString("markdown"));
        assertFalse(out.containsField("evidence"));
    }

    @Test
    public void malformedOrBlankSamples_areNotAMatch() {
        assertNull(ComponentContentService.parseSample(Kind.SKILL, "not json", "deploy"));
        assertNull(ComponentContentService.parseSample(Kind.SKILL, sampleWithBody(""), "deploy"));
        assertNull(ComponentContentService.parseSample(Kind.SKILL, sampleWithBody("{}"), "deploy"));
    }

    @Test
    public void kindFromString_rejectsUnknown() {
        assertEquals(Kind.SKILL, Kind.fromString("skill"));
        assertEquals(Kind.AGENT, Kind.fromString("AGENT"));
        assertNull(Kind.fromString("plugin"));
        assertNull(Kind.fromString(null));
    }
}
