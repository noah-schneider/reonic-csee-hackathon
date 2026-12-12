package de.pitpath.sitevisit.customerchat;

import de.pitpath.sitevisit.customerchat.funding.FundingCalculator;
import de.pitpath.sitevisit.customerchat.funding.FundingRules;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CustomerChatConfig {

    @Bean
    @ConditionalOnMissingBean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }

    @Bean
    public FundingCalculator fundingCalculator() {
        return new FundingCalculator(FundingRules.load());
    }
}
