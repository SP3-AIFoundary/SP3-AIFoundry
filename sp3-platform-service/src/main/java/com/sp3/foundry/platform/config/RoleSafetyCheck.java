package com.sp3.foundry.platform.config;

import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Checks the database role the service is connected as. Row-level security is what keeps tenants apart inside the database, and it does
 * not apply to a superuser, a role with BYPASSRLS, or the owner of a table. A deployment that connected as the schema owner (by a mixed-up
 * secret, say) would silently lose tenant isolation, so the cloud profile refuses to start in that case.
 */
public final class RoleSafetyCheck {

    private static final String OWNED_TABLES = """
            SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
            WHERE c.relowner = (SELECT oid FROM pg_roles WHERE rolname = current_user)
              AND c.relkind IN ('r', 'p')
              AND n.nspname IN ('platform', 'identity', 'knowledge', 'assistant', 'conversation', 'usage', 'governance', 'ai_model')
            """;

    private RoleSafetyCheck() {}

    public static List<String> violations(JdbcClient jdbc) {
        List<String> problems = new ArrayList<>();
        var flags = jdbc.sql("SELECT rolsuper, rolbypassrls, rolcreaterole, rolcreatedb FROM pg_roles WHERE rolname = current_user")
                .query((rs, n) -> new boolean[] {rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3), rs.getBoolean(4)})
                .optional();
        if (flags.isEmpty()) {
            problems.add("The database role of this connection could not be read.");
            return problems;
        }
        boolean[] f = flags.get();
        if (f[0]) problems.add("The database role is a superuser.");
        if (f[1]) problems.add("The database role has BYPASSRLS.");
        if (f[2]) problems.add("The database role may create roles.");
        if (f[3]) problems.add("The database role may create databases.");
        Long owned = jdbc.sql(OWNED_TABLES).query(Long.class).single();
        if (owned != null && owned > 0) {
            problems.add("The database role owns " + owned + " table(s); an owner bypasses row-level security.");
        }
        return problems;
    }
}
