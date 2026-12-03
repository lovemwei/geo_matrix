package cn.itence.geo.channel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 渠道官方授权：发起授权会话（一次性 state、10 分钟时效）、提交授权码换取令牌、令牌加密落库与撤销。
 * 人工登记与官方授权共用一条账号记录，授权状态与发布开关独立。
 * 授权码由操作者在平台完成授权后回填，不是平台侧回调；会话的 state 在完成时校验。
 */
@Component
public class ChannelAuthorizationService {

    private static final Duration STATE_TTL = Duration.ofMinutes(10);
    private final SecureRandom random = new SecureRandom();

    private final ChannelRepository accounts;
    private final ChannelAuthorizationRepository authorizations;
    private final ChannelAdapterRegistry registry;
    private final ChannelTokenCipher cipher;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    @Value("${geo.channel.redirect-uri:}")
    private String redirectUri;

    public ChannelAuthorizationService(ChannelRepository accounts, ChannelAuthorizationRepository authorizations,
                                       ChannelAdapterRegistry registry, ChannelTokenCipher cipher,
                                       ProjectAccessGuard guard, AuditRecorder audit) {
        this.accounts = accounts;
        this.authorizations = authorizations;
        this.registry = registry;
        this.cipher = cipher;
        this.guard = guard;
        this.audit = audit;
    }

    public record StartCommand(String projectId, String accountId) {
    }

    public record StartResult(String authorizationId, String authorizeUrl, String state, Instant expiresAt) {
    }

    public record CompleteCommand(String code, String state) {
    }

    @Transactional
    public StartResult start(AuthenticatedOperator operator, StartCommand command) {
        ChannelAccount account = requireAccount(operator, command.accountId());
        if (command.projectId() != null && !command.projectId().isBlank()
                && !command.projectId().equals(account.projectId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "账号不属于该客户项目");
        }
        if ("ACTIVE".equals(account.authStatus()) && account.authTokenRef() != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "账号已处于授权状态，如需更换凭据请先撤销授权");
        }
        Instant now = Instant.now();
        String state = newState();
        String redirect = configuredRedirectUri();
        ChannelAuthorizationRepository.Authorization auth = new ChannelAuthorizationRepository.Authorization(
                UUID.randomUUID().toString(), account.tenantId(), account.projectId(), account.id(),
                account.channel(), state, "PENDING", redirect, operator.memberId(), now, now.plus(STATE_TTL), null);
        authorizations.insert(auth);

        ChannelAdapter adapter = registry.forChannel(account.channel());
        var result = adapter.authorize(new ChannelAdapter.AuthorizeRequest(account.accountIdentifier(), redirect, state));
        audit.record(new AuditRecorder.AuditEntry(account.tenantId(), operator.memberId(), "channel.auth.started",
                "channel_authorization", auth.id(), null,
                Map.of("channel", account.channel(), "provider", adapter.provider(),
                        "expiresAt", auth.expiresAt().toString())));
        return new StartResult(auth.id(), result.authorizeUrl(), state, auth.expiresAt());
    }

    @Transactional
    public ChannelService.AccountResponse complete(AuthenticatedOperator operator, String authorizationId,
                                                   CompleteCommand command) {
        ChannelAuthorizationRepository.Authorization auth = requireAuthorization(operator, authorizationId);
        if (!"PENDING".equals(auth.status())) {
            throw new BusinessException(ErrorCode.CHANNEL_AUTHORIZATION_INVALID, "授权会话状态为 " + auth.status());
        }
        if (Instant.now().isAfter(auth.expiresAt())) {
            authorizations.expire(auth.id());
            throw new BusinessException(ErrorCode.CHANNEL_AUTHORIZATION_INVALID, "授权会话已过期，请重新发起授权");
        }
        if (!stateMatches(auth.state(), command.state())) {
            throw new BusinessException(ErrorCode.CHANNEL_AUTHORIZATION_INVALID, "授权状态不匹配，请重新发起授权");
        }
        ChannelAccount account = accounts.findAccount(auth.accountId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        ChannelAdapter adapter = registry.forChannel(account.channel());
        var token = adapter.exchangeCode(
                new ChannelAdapter.AuthorizeRequest(account.accountIdentifier(), auth.redirectUri(), auth.state()),
                command.code());
        if (token.token() == null || token.token().isBlank()) {
            throw new BusinessException(ErrorCode.CHANNEL_NOT_CONFIGURED, "平台未返回访问令牌，授权未完成");
        }
        // 会话行的状态流转是唯一权威：并发完成只有一次能成功
        if (authorizations.complete(auth.id(), Instant.now()) != 1) {
            throw new BusinessException(ErrorCode.CONFLICT, "授权会话已被其他请求完成，请刷新账号状态");
        }
        accounts.updateAuthorization(account.id(), cipher.encrypt(token.token()), token.expiresAt(),
                adapter.provider());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("provider", adapter.provider());
        detail.put("expiresAt", token.expiresAt() == null ? null : token.expiresAt().toString());
        audit.record(new AuditRecorder.AuditEntry(account.tenantId(), operator.memberId(), "channel.auth.completed",
                "channel_account", account.id(), null, detail));
        return ChannelService.AccountResponse.of(accounts.findAccount(account.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    /** 撤销授权：清除令牌、关闭发布开关并作废未完成的授权会话，历史发布项不受影响。 */
    @Transactional
    public ChannelService.AccountResponse revoke(AuthenticatedOperator operator, String accountId) {
        ChannelAccount account = requireAccount(operator, accountId);
        accounts.clearAuthorization(account.id());
        accounts.updateAccount(account.id(), null, null, false, null, "REVOKED", null);
        int pending = authorizations.revokePendingByAccount(account.id());
        audit.record(new AuditRecorder.AuditEntry(account.tenantId(), operator.memberId(), "channel.auth.revoked",
                "channel_account", account.id(), null,
                Map.of("channel", account.channel(), "pendingRevoked", pending)));
        return ChannelService.AccountResponse.of(accounts.findAccount(account.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    private ChannelAuthorizationRepository.Authorization requireAuthorization(AuthenticatedOperator operator,
                                                                             String authorizationId) {
        var auth = authorizations.findByIdForUpdate(authorizationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!auth.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, auth.projectId());
        return auth;
    }

    private ChannelAccount requireAccount(AuthenticatedOperator operator, String accountId) {
        ChannelAccount account = accounts.findAccount(accountId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!account.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, account.projectId());
        return account;
    }

    private String configuredRedirectUri() {
        return redirectUri == null || redirectUri.isBlank() ? null : redirectUri.trim();
    }

    private boolean stateMatches(String expected, String actual) {
        if (expected == null || actual == null || actual.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private String newState() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
