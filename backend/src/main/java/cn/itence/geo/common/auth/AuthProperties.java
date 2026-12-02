package cn.itence.geo.common.auth;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("geo.auth")
public class AuthProperties {

    /** 会话令牌有效期：到期后需重新登录。 */
    private Duration tokenTtl = Duration.ofHours(12);

    public Duration getTokenTtl() {
        return tokenTtl;
    }

    public void setTokenTtl(Duration tokenTtl) {
        this.tokenTtl = tokenTtl;
    }
}
