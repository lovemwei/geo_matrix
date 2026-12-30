package cn.itence.geo.support;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 集成测试清库：按外键依赖从子到父删除，V6 之后新增的创作、资源与账务表也在这里统一维护。
 * 只清业务数据，不动 Flyway 历史与系统提示词模板。
 */
public final class DbCleaner {

    private DbCleaner() {
    }

    public static void cleanBusinessData(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM executor_account_grant");
        jdbc.update("DELETE FROM executor_device");
        jdbc.update("DELETE FROM executor_pair_code");
        jdbc.update("DELETE FROM channel_authorization");
        jdbc.update("DELETE FROM channel_event");
        jdbc.update("DELETE FROM publish_evidence");
        jdbc.update("DELETE FROM publish_attempt");
        jdbc.update("DELETE FROM publish_item");
        jdbc.update("DELETE FROM publish_preview");
        jdbc.update("DELETE FROM content_review");
        jdbc.update("DELETE FROM content_revision");
        jdbc.update("DELETE FROM content_draft");
        jdbc.update("DELETE FROM quota_bucket");
        jdbc.update("DELETE FROM account_group_member");
        jdbc.update("DELETE FROM account_group");
        jdbc.update("DELETE FROM auto_reply_log");
        jdbc.update("DELETE FROM auto_reply_rule");
        jdbc.update("DELETE FROM channel_message_sync");
        jdbc.update("DELETE FROM channel_message");
        jdbc.update("DELETE FROM channel_account");
        jdbc.update("DELETE FROM video_mix_task");
        jdbc.update("DELETE FROM agent_definition");
        jdbc.update("DELETE FROM smart_image_task");
        jdbc.update("DELETE FROM image_generation_job");
        jdbc.update("DELETE FROM image_generation");
        jdbc.update("DELETE FROM creation_job");
        jdbc.update("DELETE FROM creation_request");
        jdbc.update("DELETE FROM text_resource");
        jdbc.update("DELETE FROM resource_group");
        jdbc.update("DELETE FROM media_processing_job");
        jdbc.update("DELETE FROM image_template_version");
        jdbc.update("DELETE FROM image_template");
        jdbc.update("DELETE FROM media_variant");
        jdbc.update("DELETE FROM media_asset");
        jdbc.update("DELETE FROM media_group");
        jdbc.update("DELETE FROM knowledge_version");
        jdbc.update("DELETE FROM knowledge_base");
        jdbc.update("DELETE pv FROM prompt_version pv JOIN prompt_template pt ON pt.id = pv.template_id "
                + "WHERE pt.scope = 'PROJECT'");
        jdbc.update("DELETE FROM prompt_template WHERE scope = 'PROJECT'");
        jdbc.update("DELETE FROM publish_plan_version");
        jdbc.update("DELETE FROM publish_plan");
        jdbc.update("DELETE FROM project_member");
        jdbc.update("DELETE FROM client_project");
        jdbc.update("DELETE FROM auth_session");
        jdbc.update("DELETE FROM tenant_member");
        jdbc.update("DELETE FROM grain_ledger");
        jdbc.update("DELETE FROM grain_wallet");
        jdbc.update("DELETE FROM tenant");
    }
}
