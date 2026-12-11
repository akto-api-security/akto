package com.akto.action;

import com.akto.dao.AgentUsersDao;
import com.akto.dao.agents.AgentModelDao;
import com.akto.dao.agents.LlmServiceConfigDao;
import com.akto.dao.context.Context;
import com.akto.dto.agents.LlmServiceConfig;
import com.akto.dto.agents.Model;
import com.akto.dto.agents.ModelType;
import com.akto.llm.LlmServiceChains;
import com.akto.log.LoggerMaker;
import com.akto.log.LoggerMaker.LogDb;
import com.opensymphony.xwork2.Action;
import com.opensymphony.xwork2.ActionSupport;
import java.util.ArrayList;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

public class AgentModelAction extends ActionSupport {

    private static final LoggerMaker logger = new LoggerMaker(AgentModelAction.class, LogDb.DB_ABS);

    @Setter
    private String type;

    @Setter
    private String name;

    @Getter
    private List<Model> agentModels;

    public String fetchAgentModels() {
        try {
            if (name != null && !name.trim().isEmpty()) {
                agentModels = fetchAgentModelsByName(name.trim());
            } else if (type != null) {
                ModelType modelType = ModelType.valueOf(type.trim().toUpperCase());
                agentModels = AgentModelDao.instance.findAllByType(modelType);
            } else {
                agentModels = AgentModelDao.instance.findAllForAllTypes();
            }
            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error fetching agent models: " + e.getMessage());
            addActionError("Failed to fetch agent models");
            return Action.ERROR.toUpperCase();
        }
    }

    // name is a service key (e.g. llm_response_v2) or an agent_models name. First the account's own
    // model saved under the service's category (insights-analysis / guardrails, see
    // LlmServiceChains.CATEGORY), or under the name itself when the service has no category; otherwise,
    // from the llm_service_config entry whose _id is the name, the chain entry actually called first
    // (whole chain walked: usable entries only, OPENAI ahead of ANTHROPIC, then Azure); otherwise empty.
    // Always a List<Model> of at most one.
    private List<Model> fetchAgentModelsByName(String name) {
        String category = LlmServiceChains.categoryOf(name);
        // Same lookup (and usable check) the call path uses, so this is the model actually called.
        Model model = LlmServiceChains.accountModelFor(Context.accountId.get(), category != null ? category : name);
        if (model == null) {
            model = LlmServiceChains.firstConfigured(name, LlmServiceConfigDao.instance.findByService(name));
        }
        List<Model> result = new ArrayList<>();
        if (model != null) result.add(model);
        return result;
    }

    @Setter
    private String identifier;

    @Setter
    private String accountId;

    @Setter
    private String userId;

    @Setter
    private String email;

    @Setter
    private String deviceId;

    @Setter
    private String userName;

    /**
     * Upserts an agent_users row keyed on {identifier}_{accountId}_{userId} (identifier
     * upper-cased), so the same underlying userId reported under different agents/accounts
     * resolves to distinct identities.
     */
    public String upsertAgentUser() {
        try {
            if (identifier == null || identifier.trim().isEmpty()
                || accountId == null || accountId.trim().isEmpty()
                || userId == null || userId.trim().isEmpty()) {
                addActionError("identifier, accountId and userId are required");
                return Action.ERROR.toUpperCase();
            }

            String composedUserId = identifier.trim().toUpperCase() + "_" + accountId.trim() + "_" + userId.trim();
            AgentUsersDao.instance.upsertAgentUserIdentity(composedUserId, userName, email, deviceId, userName);

            return Action.SUCCESS.toUpperCase();
        } catch (Exception e) {
            logger.error("Error upserting agent user: " + e.getMessage());
            addActionError("Failed to upsert agent user");
            return Action.ERROR.toUpperCase();
        }
    }
}
