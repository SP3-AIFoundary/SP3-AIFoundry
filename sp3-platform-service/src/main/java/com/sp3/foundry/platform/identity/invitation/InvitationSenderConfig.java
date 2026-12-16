package com.sp3.foundry.platform.identity.invitation;

import com.sp3.foundry.platform.identity.IdentityProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class InvitationSenderConfig {

    @Bean
    @ConditionalOnMissingBean(InvitationSender.class)
    InvitationSender localFileInvitationSender(IdentityProperties properties) {
        return new LocalFileInvitationSender(properties.localInvitationDir());
    }
}
