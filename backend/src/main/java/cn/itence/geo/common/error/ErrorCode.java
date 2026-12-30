package cn.itence.geo.common.error;

import org.springframework.http.HttpStatus;

/**
 * 稳定业务错误码。HTTP 状态只表达传输层语义，客户端以 {@link #getCode()} 分支处理。
 * 后续模块按需追加，不得复用语义不同的既有编码。
 */
public enum ErrorCode {

    VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "请求参数校验未通过"),

    MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "请求格式无法解析"),

    METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "请求方法不被该接口支持"),

    /** 未携带有效会话令牌，或令牌已过期。 */
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "未登录或会话已过期"),

    /** 身份有效但不具备执行该操作的角色。 */
    PERMISSION_DENIED(HttpStatus.FORBIDDEN, "当前身份无权执行该操作"),

    /** 跨租户或跨项目访问统一落入此编码，不区分资源是否存在。 */
    RESOURCE_NOT_ACCESSIBLE(HttpStatus.NOT_FOUND, "资源不存在或不可访问"),

    CONFLICT(HttpStatus.CONFLICT, "请求与当前资源状态冲突"),

    /** 同一 Idempotency-Key 已绑定不同的请求内容。 */
    IDEMPOTENCY_KEY_CONFLICT(HttpStatus.CONFLICT, "同一幂等键已用于其他请求内容"),

    /** 同一 Idempotency-Key 的前序请求仍在处理。 */
    IDEMPOTENCY_IN_PROGRESS(HttpStatus.CONFLICT, "同一幂等键的请求正在处理中"),

    /** 计划草稿已被其他请求推进，客户端需重新读取版本后再提交。 */
    PLAN_REVISION_STALE(HttpStatus.CONFLICT, "计划草稿已被修改，请刷新后重试"),

    /** 计划当前状态不接受草稿修改。 */
    PLAN_NOT_EDITABLE(HttpStatus.CONFLICT, "计划当前状态不可编辑"),

    /** 对象存储未配置或暂时不可用。 */
    MEDIA_STORAGE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "对象存储暂不可用"),

    /** 算粒余额不足以预占本次创作。 */
    GRANULE_INSUFFICIENT(HttpStatus.BAD_REQUEST, "算粒余额不足"),

    /** 账号分组成员变更提交的版本已过期。 */
    ACCOUNT_GROUP_VERSION_STALE(HttpStatus.CONFLICT, "账号分组已被修改，请刷新后重试"),

    /** 预览已过期，需要重新生成。 */
    PREVIEW_EXPIRED(HttpStatus.CONFLICT, "预览已过期，请重新预览"),

    /** 预览之后计划被修改，预览与当前版本不一致。 */
    PREVIEW_STALE(HttpStatus.CONFLICT, "计划已修改，请重新预览"),

    /** 账号当日额度不足以容纳本次确认。 */
    PUBLISH_QUOTA_INSUFFICIENT(HttpStatus.CONFLICT, "账号当日额度不足"),

    /** 已发放发送许可但平台结果不明，发布项进入待确认，禁止自动重发。 */
    REMOTE_RESULT_UNKNOWN(HttpStatus.CONFLICT, "平台回执缺失，发布项待确认"),

    /** 平台明确拒绝，内容或账号不合规，需修订稿件或重建计划。 */
    PUBLISH_RESULT_REJECTED(HttpStatus.BAD_REQUEST, "平台已明确拒绝发布"),

    /** 发布项已提交或结果待确认，不能直接按未发布取消。 */
    PUBLISH_ITEM_NOT_CANCELABLE(HttpStatus.CONFLICT, "发布项已提交或待确认，不能直接取消"),

    /** 渠道适配未配置平台凭据或能力未验证。 */
    CHANNEL_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "渠道能力未配置或未验证"),

    /** 授权会话状态或时效不满足。 */
    CHANNEL_AUTHORIZATION_INVALID(HttpStatus.CONFLICT, "授权会话无效或已过期"),

    /** 当前渠道未开放该能力（如私信读取或回复），界面应隐藏对应操作。 */
    CHANNEL_CAPABILITY_UNAVAILABLE(HttpStatus.CONFLICT, "该渠道未开放此能力"),

    /** 设备凭据缺失、无效或设备已撤销。 */
    EXECUTOR_UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "执行终端未通过身份校验"),

    /** 配对码无效、已被使用或已过期。 */
    EXECUTOR_PAIR_CODE_INVALID(HttpStatus.CONFLICT, "配对码无效、已使用或已过期"),

    /** 终端版本低于当前要求的最低版本。 */
    EXECUTOR_VERSION_UNSUPPORTED(HttpStatus.CONFLICT, "终端版本过低，请升级后重试"),

    /** 设备不在线、已撤销或授权范围不覆盖目标账号。 */
    EXECUTOR_DEVICE_NOT_READY(HttpStatus.CONFLICT, "执行终端不在线或未获授权该账号"),

    INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "服务内部错误");

    private final HttpStatus status;
    private final String defaultMessage;

    ErrorCode(HttpStatus status, String defaultMessage) {
        this.status = status;
        this.defaultMessage = defaultMessage;
    }

    public String getCode() {
        return name();
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getDefaultMessage() {
        return defaultMessage;
    }
}
