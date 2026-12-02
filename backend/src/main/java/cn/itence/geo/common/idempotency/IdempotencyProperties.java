package cn.itence.geo.common.idempotency;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties("geo.idempotency")
public class IdempotencyProperties {

    /**
     * IN_PROGRESS 的接管期限：请求处理方崩溃后，同键同内容的新请求可在超时后重新接管，
     * 避免永久卡死。业务接口自身的防重复执行由业务唯一约束承担。
     */
    private Duration inProgressTimeout = Duration.ofSeconds(600);

    public Duration getInProgressTimeout() {
        return inProgressTimeout;
    }

    public void setInProgressTimeout(Duration inProgressTimeout) {
        this.inProgressTimeout = inProgressTimeout;
    }
}
