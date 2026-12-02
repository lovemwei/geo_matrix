package cn.itence.geo.project;

/** 项目成员视图：带登录名与显示名，供前端选择与展示。 */
public record ProjectMemberView(String projectId, String memberId, String username,
                                String displayName, String role) {
}
