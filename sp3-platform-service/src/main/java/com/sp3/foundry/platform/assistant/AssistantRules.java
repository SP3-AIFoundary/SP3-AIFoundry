package com.sp3.foundry.platform.assistant;

import com.sp3.foundry.platform.assistant.AssistantDtos.AccessRequest;
import com.sp3.foundry.platform.assistant.AssistantDtos.PrincipalRef;
import com.sp3.foundry.platform.assistant.AssistantDtos.UpdateAssistantRequest;
import com.sp3.foundry.platform.common.api.FieldIssue;
import com.sp3.foundry.platform.common.error.ApiException;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Checks and cleaning of assistant input that need no database (EPIC-08, decisions H-02, H-06..H-09, H-12). The database repeats
 * the same limits as constraints; these checks exist to give the user a precise message instead of a generic failure.
 */
final class AssistantRules {

    static final int NAME_MAX = 100;
    static final int DESCRIPTION_MAX = 500;
    static final int INSTRUCTIONS_MAX = 4000;
    static final int ABSTAIN_MAX = 500;
    static final int MAX_KNOWLEDGE_BASES = 10;
    static final int DEFAULT_RETRIEVAL_LIMIT = 8;
    static final int MAX_RETRIEVAL_LIMIT = 20;
    static final int MAX_OUTPUT_TOKENS = 100_000;
    static final int MAX_ACCESS_PRINCIPALS = 50;

    static final String ALL = "ALL";
    static final String RESTRICTED = "RESTRICTED";
    static final String ROLE = "ROLE";
    static final String DEPARTMENT = "DEPARTMENT";

    private AssistantRules() {}

    /** The name and description of a new assistant. */
    record Basics(String name, String description) {}

    /** The editable part of a draft after cleaning. The fields are valid; completeness is checked at publish. */
    record DraftInput(String name, String description, String instructions, UUID modelId, Integer maxOutputTokens,
                      BigDecimal temperature, int retrievalLimit, BigDecimal minSimilarity, String abstainMessage,
                      List<UUID> knowledgeBaseIds) {}

    /** An access request that passed the checks, with the principals split by kind (order kept, no duplicates). */
    record Access(String mode, List<UUID> roleIds, List<UUID> departmentIds) {
        boolean restricted() {
            return RESTRICTED.equals(mode);
        }
    }

    static Basics basics(String rawName, String rawDescription) {
        List<FieldIssue> issues = new ArrayList<>();
        String name = name(rawName, issues);
        String description = description(rawDescription, issues);
        failIf(issues);
        return new Basics(name, description);
    }

    static DraftInput draft(UpdateAssistantRequest request) {
        if (request == null) {
            throw ApiException.validation("body", "A request body is required.");
        }
        List<FieldIssue> issues = new ArrayList<>();
        String name = name(request.name(), issues);
        String description = description(request.description(), issues);
        String instructions = instructions(request.instructions(), issues);
        Integer maxOutputTokens = request.maxOutputTokens();
        if (maxOutputTokens != null && (maxOutputTokens < 1 || maxOutputTokens > MAX_OUTPUT_TOKENS)) {
            issues.add(new FieldIssue("maxOutputTokens", "Must be between 1 and " + MAX_OUTPUT_TOKENS + "."));
        }
        BigDecimal temperature = decimal(request.temperature(), 2, "temperature", 0, 1, issues);
        BigDecimal minSimilarity = decimal(request.minSimilarity(), 3, "minSimilarity", 0, 1, issues);
        int limit = request.retrievalLimit() == null ? DEFAULT_RETRIEVAL_LIMIT : request.retrievalLimit();
        if (limit < 1 || limit > MAX_RETRIEVAL_LIMIT) {
            issues.add(new FieldIssue("retrievalLimit", "Must be between 1 and " + MAX_RETRIEVAL_LIMIT + "."));
        }
        String abstain = abstainMessage(request.abstainMessage(), issues);
        List<UUID> kbs = knowledgeBases(request.knowledgeBaseIds(), issues);
        failIf(issues);
        return new DraftInput(name, description, instructions, request.modelId(), maxOutputTokens, temperature, limit, minSimilarity,
                abstain, kbs);
    }

    static Access access(AccessRequest request) {
        if (request == null) {
            throw ApiException.validation("body", "A request body is required.");
        }
        List<FieldIssue> issues = new ArrayList<>();
        String mode = request.mode() == null ? "" : request.mode().trim();
        if (!ALL.equals(mode) && !RESTRICTED.equals(mode)) {
            issues.add(new FieldIssue("mode", "The mode must be ALL or RESTRICTED."));
        }
        List<PrincipalRef> principals = request.principals() == null ? List.of() : request.principals();
        Set<UUID> roles = new LinkedHashSet<>();
        Set<UUID> departments = new LinkedHashSet<>();
        if (principals.size() > MAX_ACCESS_PRINCIPALS) {
            issues.add(new FieldIssue("principals", "At most " + MAX_ACCESS_PRINCIPALS + " roles and departments can be listed."));
        } else {
            for (PrincipalRef p : principals) {
                if (p == null || p.id() == null || p.type() == null) {
                    issues.add(new FieldIssue("principals", "Every entry needs a type and an id."));
                    break;
                }
                boolean added;
                switch (p.type()) {
                    case ROLE -> added = roles.add(p.id());
                    case DEPARTMENT -> added = departments.add(p.id());
                    default -> {
                        issues.add(new FieldIssue("principals", "The type of an entry must be ROLE or DEPARTMENT."));
                        added = true;
                    }
                }
                if (!added) {
                    issues.add(new FieldIssue("principals", "A role or department is listed twice."));
                    break;
                }
            }
        }
        if (issues.isEmpty()) {
            boolean empty = roles.isEmpty() && departments.isEmpty();
            if (ALL.equals(mode) && !empty) {
                issues.add(new FieldIssue("principals", "An assistant open to everybody must not list roles or departments."));
            }
            if (RESTRICTED.equals(mode) && empty) {
                issues.add(new FieldIssue("principals", "A restricted assistant needs at least one role or department."));
            }
        }
        failIf(issues);
        return new Access(mode, List.copyOf(roles), List.copyOf(departments));
    }

    // ---- fields --------------------------------------------------------------------------------------------------

    static String name(String raw, List<FieldIssue> issues) {
        String value = raw == null ? "" : Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        int length = value.codePointCount(0, value.length());
        if (length < 1 || length > NAME_MAX) {
            issues.add(new FieldIssue("name", "Must be between 1 and " + NAME_MAX + " characters."));
        } else if (value.codePoints().anyMatch(Character::isISOControl)) {
            issues.add(new FieldIssue("name", "Must not contain control characters or line breaks."));
        }
        return value;
    }

    /** Returns the cleaned description, or null when there is none. */
    static String description(String raw, List<FieldIssue> issues) {
        String value = multiLine(raw, DESCRIPTION_MAX, "description", issues);
        return value.isEmpty() ? null : value;
    }

    /** Plain text, never null (an empty draft has empty instructions). */
    static String instructions(String raw, List<FieldIssue> issues) {
        return multiLine(raw, INSTRUCTIONS_MAX, "instructions", issues);
    }

    /** Returns the cleaned message, or null when there is none (the platform default text is then used). */
    static String abstainMessage(String raw, List<FieldIssue> issues) {
        String value = multiLine(raw, ABSTAIN_MAX, "abstainMessage", issues);
        return value.isEmpty() ? null : value;
    }

    private static String multiLine(String raw, int max, String field, List<FieldIssue> issues) {
        if (raw == null) {
            return "";
        }
        String value = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (value.codePointCount(0, value.length()) > max) {
            issues.add(new FieldIssue(field, "Must be at most " + max + " characters."));
        } else if (value.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
            issues.add(new FieldIssue(field, "Must not contain control characters."));
        }
        return value;
    }

    private static BigDecimal decimal(Double raw, int scale, String field, int min, int max, List<FieldIssue> issues) {
        if (raw == null) {
            return null;
        }
        if (raw.isNaN() || raw.isInfinite()) {
            issues.add(new FieldIssue(field, "Must be a number."));
            return null;
        }
        BigDecimal value = BigDecimal.valueOf(raw).stripTrailingZeros();
        if (value.compareTo(BigDecimal.valueOf(min)) < 0 || value.compareTo(BigDecimal.valueOf(max)) > 0) {
            issues.add(new FieldIssue(field, "Must be between " + min + " and " + max + "."));
            return null;
        }
        if (value.scale() > scale) {
            issues.add(new FieldIssue(field, "Must have at most " + scale + " decimals."));
            return null;
        }
        return value.setScale(scale);
    }

    private static List<UUID> knowledgeBases(List<UUID> raw, List<FieldIssue> issues) {
        if (raw == null) {
            return List.of();
        }
        if (raw.size() > MAX_KNOWLEDGE_BASES) {
            issues.add(new FieldIssue("knowledgeBaseIds", "An assistant can use at most " + MAX_KNOWLEDGE_BASES + " knowledge bases."));
            return List.of();
        }
        Set<UUID> ids = new LinkedHashSet<>();
        for (UUID id : raw) {
            if (id == null || !ids.add(id)) {
                issues.add(new FieldIssue("knowledgeBaseIds", "Every knowledge base must be listed once."));
                return List.of();
            }
        }
        return List.copyOf(ids);
    }

    static void failIf(List<FieldIssue> issues) {
        if (!issues.isEmpty()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "The request is invalid.", issues);
        }
    }
}
