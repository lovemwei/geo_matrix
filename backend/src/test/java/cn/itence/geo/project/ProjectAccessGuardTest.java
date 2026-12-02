package cn.itence.geo.project;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProjectAccessGuardTest {

    private static final String TENANT_A = "tenant-a";
    private static final String TENANT_B = "tenant-b";

    @Test
    void crossTenantProjectIsNeverVisible() {
        assertThat(ProjectAccessGuard.canView(TENANT_A, "ADMIN", TENANT_B, true)).isFalse();
        assertThat(ProjectAccessGuard.canView(TENANT_A, "OPERATOR", TENANT_B, false)).isFalse();
    }

    @Test
    void tenantAdminSeesOwnTenantProjects() {
        assertThat(ProjectAccessGuard.canView(TENANT_A, "ADMIN", TENANT_A, false)).isTrue();
    }

    @Test
    void projectMemberSeesAssignedProject() {
        assertThat(ProjectAccessGuard.canView(TENANT_A, "OPERATOR", TENANT_A, true)).isTrue();
        assertThat(ProjectAccessGuard.canView(TENANT_A, "REVIEWER", TENANT_A, true)).isTrue();
    }

    @Test
    void nonMemberOperatorOrReviewerCannotSeeProject() {
        assertThat(ProjectAccessGuard.canView(TENANT_A, "OPERATOR", TENANT_A, false)).isFalse();
        assertThat(ProjectAccessGuard.canView(TENANT_A, "REVIEWER", TENANT_A, false)).isFalse();
    }
}
