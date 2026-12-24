package com.sp3.foundry.platform.document;

import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import com.sp3.foundry.platform.document.DocumentAccessDtos.AccessRequest;
import com.sp3.foundry.platform.document.DocumentAccessDtos.PrincipalRef;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Checks of an access request that need no database (EPIC-07, decisions G-02, G-05, G-06). */
final class DocumentAccessRules {

    static final String TENANT = "TENANT";
    static final String RESTRICTED = "RESTRICTED";
    static final String USER = "USER";
    static final String DEPARTMENT = "DEPARTMENT";
    static final int MAX_PRINCIPALS = 100;

    /** A request that passed the checks, with the principals split by kind (order kept, no duplicates). */
    record Normalized(String mode, List<UUID> userIds, List<UUID> departmentIds) {
        boolean restricted() {
            return RESTRICTED.equals(mode);
        }
    }

    private DocumentAccessRules() {}

    static Normalized normalize(AccessRequest request) {
        if (request == null) {
            throw ApiException.validation("body", "A request body is required.");
        }
        List<FieldIssue> issues = new ArrayList<>();
        String mode = request.mode() == null ? "" : request.mode().trim();
        if (!TENANT.equals(mode) && !RESTRICTED.equals(mode)) {
            issues.add(new FieldIssue("mode", "The mode must be TENANT or RESTRICTED."));
        }
        List<PrincipalRef> principals = request.principals() == null ? List.of() : request.principals();
        Set<UUID> users = new LinkedHashSet<>();
        Set<UUID> departments = new LinkedHashSet<>();
        if (principals.size() > MAX_PRINCIPALS) {
            issues.add(new FieldIssue("principals", "At most " + MAX_PRINCIPALS + " users and departments can be listed."));
        } else {
            for (PrincipalRef p : principals) {
                if (p == null || p.id() == null || p.type() == null) {
                    issues.add(new FieldIssue("principals", "Every entry needs a type and an id."));
                    break;
                }
                boolean added;
                switch (p.type()) {
                    case USER -> added = users.add(p.id());
                    case DEPARTMENT -> added = departments.add(p.id());
                    default -> {
                        issues.add(new FieldIssue("principals", "The type of an entry must be USER or DEPARTMENT."));
                        added = true;
                    }
                }
                if (!added) {
                    issues.add(new FieldIssue("principals", "A user or department is listed twice."));
                    break;
                }
            }
        }
        if (issues.isEmpty()) {
            boolean empty = users.isEmpty() && departments.isEmpty();
            if (TENANT.equals(mode) && !empty) {
                issues.add(new FieldIssue("principals", "A document open to the whole tenant must not list users or departments."));
            }
            if (RESTRICTED.equals(mode) && empty) {
                issues.add(new FieldIssue("principals", "A restricted document needs at least one user or department."));
            }
        }
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
        return new Normalized(mode, List.copyOf(users), List.copyOf(departments));
    }
}
