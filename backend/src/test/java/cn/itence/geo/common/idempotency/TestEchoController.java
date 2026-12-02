package cn.itence.geo.common.idempotency;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 仅存在于测试 classpath 的幂等验证端点，不进入生产 JAR。
 */
@RestController
@RequestMapping("/api/v1/test-idempotency")
public class TestEchoController {

    public static final AtomicInteger CALLS = new AtomicInteger();

    @PostMapping("/echo")
    public Map<String, Object> echo(@RequestBody(required = false) Map<String, Object> body) {
        return result(body);
    }

    @PostMapping("/slow-echo")
    public Map<String, Object> slowEcho(@RequestBody(required = false) Map<String, Object> body)
            throws InterruptedException {
        // 拉开 IN_PROGRESS 窗口，制造并发同键的确定性竞态
        Thread.sleep(600);
        return result(body);
    }

    @PostMapping("/business-error")
    public Map<String, Object> businessError() {
        // 先计数再抛错：用于验证错误响应被重放时控制器只执行一次
        CALLS.incrementAndGet();
        throw new BusinessException(ErrorCode.VALIDATION_FAILED, "测试业务错误");
    }

    private Map<String, Object> result(Map<String, Object> body) {
        int seq = CALLS.incrementAndGet();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("received", body == null ? Map.of() : body);
        result.put("callSeq", seq);
        return result;
    }
}
