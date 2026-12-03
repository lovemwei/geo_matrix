package cn.itence.geo.channel;

import java.time.Instant;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 渠道访问令牌读取：把账号上的加密引用解密为可用令牌，供提交与查询使用。
 * 令牌缺失或已过期时返回空，由适配实现决定是否拒绝（真实平台一律拒绝，替身忽略令牌）。
 */
@Component
public class ChannelCredentialService {

    private static final Logger log = LoggerFactory.getLogger(ChannelCredentialService.class);

    private final ChannelRepository accounts;
    private final ChannelTokenCipher cipher;

    public ChannelCredentialService(ChannelRepository accounts, ChannelTokenCipher cipher) {
        this.accounts = accounts;
        this.cipher = cipher;
    }

    public record Credential(String token, String provider, Instant expiresAt) {
        public boolean isExpired(Instant now) {
            return expiresAt != null && !now.isBefore(expiresAt);
        }
    }

    public Optional<Credential> find(String accountId) {
        if (accountId == null || accountId.isBlank()) {
            return Optional.empty();
        }
        return accounts.findAccount(accountId)
                .filter(account -> account.authTokenRef() != null && !account.authTokenRef().isBlank())
                .map(account -> new Credential(cipher.decrypt(account.authTokenRef()), account.authProvider(),
                        account.authExpiresAt()))
                .filter(credential -> {
                    if (credential.isExpired(Instant.now())) {
                        log.warn("渠道令牌已过期 account={} provider={} expiresAt={}", accountId,
                                credential.provider(), credential.expiresAt());
                        return false;
                    }
                    return true;
                });
    }
}
