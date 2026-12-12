package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent;
import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent.AgentInput;
import de.pitpath.sitevisit.customerchat.agent.CustomerChatAgent.AgentTurn;
import de.pitpath.sitevisit.customerchat.agent.OpenAiCustomerChatAgent;
import de.pitpath.sitevisit.customerchat.agent.RuleBasedCustomerChatAgent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Picks the agent. A failing model call falls back to the rules, so the chat never stalls. */
@Component
public class CustomerChatAgents {
    private static final Logger log = LoggerFactory.getLogger(CustomerChatAgents.class);
    private final OpenAiCustomerChatAgent openAi;
    private final RuleBasedCustomerChatAgent rules;
    private final CustomerChatProperties properties;

    public CustomerChatAgents(OpenAiCustomerChatAgent openAi, RuleBasedCustomerChatAgent rules, CustomerChatProperties properties) {
        this.openAi = openAi;
        this.rules = rules;
        this.properties = properties;
    }

    public CustomerChatAgent active() {
        return switch (properties.agent()) {
            case "rules" -> rules;
            case "openai" -> openAi;
            default -> openAi.available() ? openAi : rules;
        };
    }

    public AgentTurn interpret(AgentInput input) {
        CustomerChatAgent agent = active();
        try {
            return agent.interpret(input);
        } catch (RuntimeException e) {
            if (agent == rules) throw e;
            // Never log message content.
            log.warn("Customer chat agent {} failed ({}); using rules", agent.name(), e.getClass().getSimpleName());
            return rules.interpret(input);
        }
    }
}
