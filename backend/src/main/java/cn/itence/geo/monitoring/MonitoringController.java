package cn.itence.geo.monitoring;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.OperatorResolver;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.TenantRole;
import jakarta.servlet.http.HttpServletRequest;

/** 运行可见性与恢复演练接口（设计文档 §11）。 */
@RestController
@RequestMapping("/api/v1/monitoring")
public class MonitoringController {

    private final MonitoringQuery monitoring;
    private final RecoveryDrillService drill;
    private final OperatorResolver operators;

    public MonitoringController(MonitoringQuery monitoring, RecoveryDrillService drill, OperatorResolver operators) {
        this.monitoring = monitoring;
        this.drill = drill;
        this.operators = operators;
    }

    /** 运行指标：队列积压、最老延迟、阻塞与待确认、回调事件、模型失败率、账号与算粒。 */
    @GetMapping
    public MonitoringQuery.Monitoring metrics(@RequestParam String projectId, HttpServletRequest request) {
        return monitoring.query(operators.require(request), projectId);
    }

    /** 通知汇总：发布侧需人工介入项与账号授权到期提醒。 */
    @GetMapping("/notifications")
    public MonitoringQuery.Notifications notifications(@RequestParam String projectId,
            @RequestParam(defaultValue = "7") int authWarningDays, HttpServletRequest request) {
        return monitoring.notifications(operators.require(request), projectId, authWarningDays);
    }

    /** 需人工介入的待确认、待人工处理与异常项。 */
    @GetMapping("/needs-attention")
    public List<MonitoringQuery.NeedsAttention> needsAttention(@RequestParam String projectId,
            @RequestParam(defaultValue = "20") int limit, HttpServletRequest request) {
        return monitoring.needsAttention(operators.require(request), projectId, limit);
    }

    /** 执行一轮恢复：租约释放、超时转待确认、等待重试重排队、渠道事件重放。 */
    @PostMapping("/recovery/drill")
    public RecoveryDrillService.RecoveryReport drill(HttpServletRequest request) {
        var operator = operators.require(request);
        if (!TenantRole.ADMIN.name().equals(operator.tenantRole())) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, null);
        }
        return drill.run(operator.tenantId());
    }

    /** 核验算粒总账、已确认作品数与尝试一致性，不修改数据。 */
    @GetMapping("/recovery/verify")
    public RecoveryDrillService.Verification verify(HttpServletRequest request) {
        var operator = operators.require(request);
        return drill.verify(operator.tenantId());
    }
}
