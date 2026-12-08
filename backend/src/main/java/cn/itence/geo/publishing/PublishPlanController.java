package cn.itence.geo.publishing;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 发布计划草稿接口。预览、确认与执行在 S2 追加（对应设计文档第 8 节与第 10 节）。
 */
@RestController
@RequestMapping("/api/v1/publish-plans")
public class PublishPlanController {

    private static final String PURPOSE_PATTERN = "^(TRIAL|PRODUCTION)$";
    private static final String CONTENT_TYPE_PATTERN = "^(IMAGE_POST|VIDEO)$";
    private static final String MODE_PATTERN = "^(SERVER_ON_DUE|PLATFORM_NATIVE|TERMINAL|MANUAL)$";

    private final PublishPlanService service;
    private final PublishExecutionService execution;
    private final ExecutorDeviceService executors;
    private final OperatorResolver operators;

    public PublishPlanController(PublishPlanService service, PublishExecutionService execution,
                                 ExecutorDeviceService executors, OperatorResolver operators) {
        this.service = service;
        this.execution = execution;
        this.executors = executors;
        this.operators = operators;
    }

    /** 终端计划启动：设备标识随请求提交，服务端校验项目、账号授权与在线状态后记录审计。 */
    public record StartPlanRequest(@NotBlank String deviceId) {
    }

    public record CreatePlanRequest(
            @NotBlank String projectId,
            @NotBlank @Size(max = 128) String name,
            @Pattern(regexp = PURPOSE_PATTERN) String purpose,
            @Pattern(regexp = CONTENT_TYPE_PATTERN) String contentType,
            @Pattern(regexp = MODE_PATTERN) String mode,
            @Size(max = 64) String timezone,
            @Valid PlanSchedule schedule,
            @Valid PlanSelection selection) {
    }

    public record UpdatePlanRequest(
            @NotNull @Min(1) Integer planRevision,
            @Size(max = 128) String name,
            @Pattern(regexp = PURPOSE_PATTERN) String purpose,
            @Pattern(regexp = CONTENT_TYPE_PATTERN) String contentType,
            @Pattern(regexp = MODE_PATTERN) String mode,
            @Size(max = 64) String timezone,
            @Valid PlanSchedule schedule,
            @Valid PlanSelection selection) {
    }

    @PostMapping
    public ResponseEntity<PublishPlanService.PlanResponse> create(@Valid @RequestBody CreatePlanRequest request,
                                                                  HttpServletRequest httpRequest) {
        PublishPlanService.PlanResponse created = service.create(operators.require(httpRequest),
                request.projectId(), new PublishPlanService.CreateCommand(request.name(), request.purpose(),
                        request.contentType(), request.mode(), request.timezone(),
                        request.schedule(), request.selection()));
        return ResponseEntity.status(201).body(created);
    }

    @PatchMapping("/{id}")
    public PublishPlanService.PlanResponse update(@PathVariable String id,
                                                  @Valid @RequestBody UpdatePlanRequest request,
                                                  HttpServletRequest httpRequest) {
        return service.update(operators.require(httpRequest), id,
                new PublishPlanService.UpdateCommand(request.planRevision(), request.name(), request.purpose(),
                        request.contentType(), request.mode(), request.timezone(),
                        request.schedule(), request.selection()));
    }

    @GetMapping
    public List<PublishPlanService.PlanResponse> list(
            @RequestParam(required = false) String projectId,
            @RequestParam(required = false) String status,
            HttpServletRequest request) {
        return service.list(operators.require(request), projectId, status);
    }

    @GetMapping("/{id}")
    public PublishPlanService.PlanResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @GetMapping("/{id}/versions")
    public List<PublishPlanService.VersionResponse> versions(@PathVariable String id,
                                                             HttpServletRequest request) {
        return service.versions(operators.require(request), id);
    }

    @PostMapping("/{id}/pause")
    public PublishExecutionService.PlanActionResult pause(@PathVariable String id, HttpServletRequest request) {
        return execution.changePlan(operators.require(request), id, PublishExecutionService.PlanAction.PAUSE);
    }

    @PostMapping("/{id}/resume")
    public PublishExecutionService.PlanActionResult resume(@PathVariable String id, HttpServletRequest request) {
        return execution.changePlan(operators.require(request), id, PublishExecutionService.PlanAction.RESUME);
    }

    @PostMapping("/{id}/start")
    public PublishExecutionService.PlanActionResult start(@PathVariable String id,
                                                          @Valid @RequestBody StartPlanRequest request,
                                                          HttpServletRequest httpRequest) {
        return executors.startTerminalPlan(operators.require(httpRequest), id, request.deviceId());
    }

    @PostMapping("/{id}/stop")
    public PublishExecutionService.PlanActionResult stop(@PathVariable String id, HttpServletRequest request) {
        return execution.changePlan(operators.require(request), id, PublishExecutionService.PlanAction.STOP);
    }
}
