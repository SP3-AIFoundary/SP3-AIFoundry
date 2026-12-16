package com.sp3.foundry.platform.identity.bootstrap;

import com.sp3.foundry.platform.governance.AuditEvent;
import com.sp3.foundry.platform.governance.AuditOutcome;
import com.sp3.foundry.platform.governance.AuditRecorder;
import com.sp3.foundry.platform.identity.data.AccessRepository;
import com.sp3.foundry.platform.identity.data.UserRepository;
import com.sp3.foundry.platform.identity.password.PasswordService;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/**
 * One-time creation of the first platform administrator (decision A-10). Runs only when BOTH
 * SP3_BOOTSTRAP_ADMIN_EMAIL and SP3_BOOTSTRAP_ADMIN_PASSWORD are supplied through the environment, and only when no
 * platform operator exists yet. The account must change the password at first sign-in. The password is never logged or
 * stored anywhere except as an Argon2id hash; remove both variables after the first start.
 */
@Component
public class BootstrapAdminRunner implements ApplicationRunner {

    static final String EMAIL = "SP3_BOOTSTRAP_ADMIN_EMAIL";
    static final String PASSWORD = "SP3_BOOTSTRAP_ADMIN_PASSWORD";
    static final String NAME = "SP3_BOOTSTRAP_ADMIN_NAME";

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminRunner.class);

    private final Environment env;
    private final UserRepository users;
    private final AccessRepository access;
    private final PasswordService passwords;
    private final AuditRecorder audit;
    private final Clock clock;
    private final TransactionTemplate tx;

    public BootstrapAdminRunner(Environment env, UserRepository users, AccessRepository access, PasswordService passwords,
                                AuditRecorder audit, Clock clock, PlatformTransactionManager transactionManager) {
        this.env = env;
        this.users = users;
        this.access = access;
        this.passwords = passwords;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Override
    public void run(ApplicationArguments args) {
        String email = env.getProperty(EMAIL);
        String password = env.getProperty(PASSWORD);
        if (!StringUtils.hasText(email) || !StringUtils.hasText(password)) {
            return;
        }
        String normalised = email.trim().toLowerCase(Locale.ROOT);
        String name = StringUtils.hasText(env.getProperty(NAME)) ? env.getProperty(NAME).trim() : "Platform administrator";

        Boolean created = tx.execute(status -> {
            if (users.existsPlatformUser()) {
                return false;
            }
            List<String> problems = passwords.violations(password, normalised);
            if (!problems.isEmpty()) {
                // Message names the rule, never the password.
                throw new IllegalStateException("SP3_BOOTSTRAP_ADMIN_PASSWORD does not meet the password policy: " + problems);
            }
            UUID id = users.insertActive(normalised, name, "PLATFORM", passwords.hash(password), true, clock.instant());
            access.assignPlatformRole(id, "PLATFORM_ADMIN", null);
            audit.record(new AuditEvent(null, id, "BOOTSTRAP_ADMIN_CREATED", "USER", id.toString(), AuditOutcome.SUCCESS,
                    Map.of("mustChangePassword", true)));
            return true;
        });
        if (Boolean.TRUE.equals(created)) {
            log.info("The initial platform administrator was created. Remove {} and {} from the environment now.", EMAIL, PASSWORD);
        } else {
            log.info("A platform operator already exists; the bootstrap variables were ignored. Remove them from the environment.");
        }
    }
}
