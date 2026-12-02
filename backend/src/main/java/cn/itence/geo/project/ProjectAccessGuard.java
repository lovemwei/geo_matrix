package cn.itence.geo.project;

import org.springframework.stereotype.Component;

import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 项目访问守卫：跨租户与非成员访问统一按不可见处理（404），不泄露资源存在性。
 */
@Component
public class ProjectAccessGuard {

    private final ProjectRepository projects;

    public ProjectAccessGuard(ProjectRepository projects) {
        this.projects = projects;
    }

    /** 纯决策函数：租户不同不可见；租户相同且为租户管理员或项目成员可见。 */
    static boolean canView(String operatorTenantId, String operatorTenantRole,
                           String projectTenantId, boolean isProjectMember) {
        if (!projectTenantId.equals(operatorTenantId)) {
            return false;
        }
        return TenantRole.ADMIN.name().equals(operatorTenantRole) || isProjectMember;
    }

    public ClientProject requireViewable(AuthenticatedOperator operator, String projectId) {
        ClientProject project = projects.findById(projectId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        boolean member = projects.isMember(projectId, operator.memberId());
        if (!canView(operator.tenantId(), operator.tenantRole(), project.tenantId(), member)) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        return project;
    }

    /**
     * 计划草稿的维护权限：可见项目内，租户管理员或该项目运营人员（OPERATOR）。
     * 审核与发布人员（REVIEWER）在确认与对账阶段介入，不在此处放行。
     */
    public ClientProject requirePlanEditor(AuthenticatedOperator operator, String projectId) {
        ClientProject project = requireViewable(operator, projectId);
        if (TenantRole.ADMIN.name().equals(operator.tenantRole())) {
            return project;
        }
        boolean projectOperator = "OPERATOR".equals(
                projects.findMemberRole(projectId, operator.memberId()).orElse(null));
        if (!projectOperator) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, "仅项目运营人员可维护计划");
        }
        return project;
    }

    /**
     * 审核权限：租户管理员或该项目审核与发布人员（REVIEWER）。
     * 运营人员（OPERATOR）只能编辑与提交，不能自行通过审核。
     */
    public ClientProject requireReviewer(AuthenticatedOperator operator, String projectId) {
        ClientProject project = requireViewable(operator, projectId);
        if (TenantRole.ADMIN.name().equals(operator.tenantRole())) {
            return project;
        }
        boolean reviewer = "REVIEWER".equals(
                projects.findMemberRole(projectId, operator.memberId()).orElse(null));
        if (!reviewer) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, "仅项目审核与发布人员可审核稿件");
        }
        return project;
    }

    /** 管理动作仅租户管理员可执行；对不可见项目保持 404 语义。 */
    public ClientProject requireAdminProject(AuthenticatedOperator operator, String projectId) {
        if (!TenantRole.ADMIN.name().equals(operator.tenantRole())) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, null);
        }
        ClientProject project = projects.findById(projectId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!project.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        return project;
    }
}
