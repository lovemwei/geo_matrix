package cn.itence.geo.publishing;

import java.time.Instant;
import java.util.List;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/**
 * 终端设备接口：配对、心跳、认领、发送许可与结果回传（设计文档 §9.2）。
 * 身份只认请求头里的设备凭据，与操作者会话完全分离；权限窄到本项目已授权账号。
 */
@RestController
@RequestMapping("/api/v1")
public class ExecutorGatewayController {

    private final ExecutorDeviceService service;

    public ExecutorGatewayController(ExecutorDeviceService service) {
        this.service = service;
    }

    public record PairRequest(@NotBlank String code, String name, String platform, String version) {
    }

    /** 心跳只需上报版本；在线与否由服务端按 GEO_EXECUTOR_OFFLINE_SECONDS 判定。 */
    public record HeartbeatRequest(String version) {
    }

    public record ClaimRequest(Integer limit) {
    }

    public record ReportRequest(String outcome, String externalId, String receiptUrl, String note,
                                Instant publishedAt, String eventId) {
    }

    @PostMapping("/executors/pair")
    public ExecutorDeviceService.PairResult pair(@Valid @RequestBody PairRequest request) {
        return service.pair(request.code(), request.name(), request.platform(), request.version());
    }

    @PostMapping("/executors/heartbeat")
    public ExecutorDeviceService.HeartbeatView heartbeat(
            @RequestHeader(name = ExecutorDeviceService.TOKEN_HEADER, required = false) String token,
            @RequestBody(required = false) HeartbeatRequest request) {
        return service.heartbeat(token, request == null ? null : request.version());
    }

    @PostMapping("/executors/claim")
    public List<ExecutorDeviceService.TaskView> claim(
            @RequestHeader(name = ExecutorDeviceService.TOKEN_HEADER, required = false) String token,
            @RequestBody(required = false) ClaimRequest request) {
        return service.claim(token, request == null ? null : request.limit());
    }

    @PostMapping("/publish-attempts/{attemptId}/begin")
    public ExecutorDeviceService.BeginView begin(@PathVariable String attemptId,
            @RequestHeader(name = ExecutorDeviceService.TOKEN_HEADER, required = false) String token) {
        return service.begin(token, attemptId);
    }

    /** 续租：发布耗时超过默认租约时延长本次发送许可，避免租约到期被判成待确认。 */
    @PostMapping("/publish-attempts/{attemptId}/extend")
    public ExecutorDeviceService.ExtendView extend(@PathVariable String attemptId,
            @RequestHeader(name = ExecutorDeviceService.TOKEN_HEADER, required = false) String token) {
        return service.extend(token, attemptId);
    }

    @PostMapping("/publish-attempts/{attemptId}/report")
    public ExecutorDeviceService.ReportView report(@PathVariable String attemptId,
            @RequestHeader(name = ExecutorDeviceService.TOKEN_HEADER, required = false) String token,
            @RequestBody ReportRequest request) {
        return service.report(token, attemptId, new ExecutorDeviceService.ReportCommand(request.outcome(),
                request.externalId(), request.receiptUrl(), request.note(), request.publishedAt(), request.eventId()));
    }
}
