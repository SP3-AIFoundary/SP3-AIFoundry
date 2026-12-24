package com.sp3.foundry.platform.department;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API shapes of the department endpoints (EPIC-07). */
public final class DepartmentDtos {

    private DepartmentDtos() {}

    public record DepartmentRequest(String name, String description) {}

    /** The full member list, replacing the current one. Users must be active or invited members of the tenant. */
    public record MembersRequest(List<UUID> userIds) {}

    public record DepartmentResponse(UUID departmentId, String name, String description, long memberCount, Instant createdAt,
                                     Instant updatedAt, long version) {}

    public record MemberResponse(UUID userId, String email, String displayName, String status) {}

    public record DepartmentDetailResponse(DepartmentResponse department, List<MemberResponse> members) {}
}
