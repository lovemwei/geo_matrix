package cn.itence.geo.publishing;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;

/**
 * 执行终端管理接口（设计文档 §9.2、§10）：签发配对码、查看设备与授权范围、撤销设备。
 * 全部要求项目计划维护权限；设备凭据不在这些接口返回。
 */
@RestController
@RequestMapping("/api/v1/executors")
public class ExecutorController {

    private final ExecutorDeviceService service;
    private final OperatorResolver operators;

    public ExecutorController(ExecutorDeviceService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record PairCodeRequest(@NotBlank String projectId, List<String> accountIds) {
    }

    public record GrantsRequest(List<String> accountIds) {
    }

    @PostMapping("/pair-codes")
    public ExecutorDeviceService.PairCodeView issuePairCode(@Valid @RequestBody PairCodeRequest request,
                                                            HttpServletRequest httpRequest) {
        return service.issuePairCode(operators.require(httpRequest), request.projectId(), request.accountIds());
    }

    @GetMapping
    public List<ExecutorDeviceService.DeviceView> list(@RequestParam String projectId,
                                                       HttpServletRequest request) {
        return service.listDevices(operators.require(request), projectId);
    }

    @PutMapping("/{id}/grants")
    public ExecutorDeviceService.DeviceView updateGrants(@PathVariable String id,
                                                         @RequestBody GrantsRequest request,
                                                         HttpServletRequest httpRequest) {
        return service.updateGrants(operators.require(httpRequest), id, request.accountIds());
    }

    @PostMapping("/{id}/revoke")
    public ExecutorDeviceService.DeviceView revoke(@PathVariable String id, HttpServletRequest request) {
        return service.revoke(operators.require(request), id);
    }
}
