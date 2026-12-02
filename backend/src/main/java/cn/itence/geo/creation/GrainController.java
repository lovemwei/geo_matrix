package cn.itence.geo.creation;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.auth.OperatorResolver;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.TenantRole;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 算粒钱包与流水。充值接口仅供开发与试点演示，仅租户管理员可用。 */
@RestController
@RequestMapping("/api/v1/grain-wallet")
public class GrainController {

    private final GrainService service;
    private final OperatorResolver operators;

    public GrainController(GrainService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record GrantRequest(@NotNull @Min(1) @Max(1000000) Long amount) {
    }

    @GetMapping
    public GrainService.WalletView wallet(HttpServletRequest request) {
        return service.wallet(operators.require(request).tenantId());
    }

    @GetMapping("/ledger")
    public List<GrainRepository.LedgerEntry> ledger(@RequestParam(defaultValue = "100") int limit,
                                                    HttpServletRequest request) {
        return service.ledger(operators.require(request).tenantId(), limit);
    }

    @PostMapping("/grant")
    public GrainService.WalletView grant(@Valid @RequestBody GrantRequest body, HttpServletRequest request) {
        AuthenticatedOperator operator = operators.require(request);
        if (!TenantRole.ADMIN.name().equals(operator.tenantRole())) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, "仅租户管理员可充值算粒");
        }
        return service.grant(operator, body.amount());
    }
}
