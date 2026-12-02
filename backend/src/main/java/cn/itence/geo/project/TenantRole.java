package cn.itence.geo.project;

/** 租户级角色。 */
public enum TenantRole {
    /** 企业管理员：管理租户成员、项目与配置。 */
    ADMIN,
    /** 运营人员：在获授项目内维护素材、组稿与排期。 */
    OPERATOR,
    /** 审核与发布人员：审核稿件、处理对账；可与运营为同一成员。 */
    REVIEWER
}
