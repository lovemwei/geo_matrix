package cn.itence.geo.project;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.auth.OperatorResolver;
import cn.itence.geo.common.auth.PasswordHasher;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 租户成员管理，仅租户管理员可用。
 */
@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/members")
public class MemberAdminController {

    private final IdentityRepository identities;
    private final OperatorResolver operators;
    private final PasswordHasher passwordHasher;
    private final AuditRecorder audit;

    public MemberAdminController(IdentityRepository identities, OperatorResolver operators,
                                 PasswordHasher passwordHasher, AuditRecorder audit) {
        this.identities = identities;
        this.operators = operators;
        this.passwordHasher = passwordHasher;
        this.audit = audit;
    }

    public record CreateMemberRequest(
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_.@-]{2,64}$") String username,
            @NotBlank @Size(max = 64) String displayName,
            @NotBlank @Size(min = 8, max = 72) String password,
            @NotBlank @Pattern(regexp = "^(ADMIN|OPERATOR|REVIEWER)$") String role) {
    }

    public record MemberResponse(String id, String username, String displayName, String role, String status) {

        static MemberResponse of(TenantMember member) {
            return new MemberResponse(member.id(), member.username(), member.displayName(),
                    member.role(), member.status());
        }
    }

    @PostMapping
    public ResponseEntity<MemberResponse> create(@PathVariable String tenantId,
                                                 @Valid @RequestBody CreateMemberRequest request,
                                                 HttpServletRequest httpRequest) {
        AuthenticatedOperator operator = operators.require(httpRequest);
        requireTenantAdmin(operator, tenantId);
        String memberId = UUID.randomUUID().toString();
        try {
            identities.insertMember(memberId, tenantId, request.username(), request.displayName(),
                    passwordHasher.hash(request.password()), request.role());
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "用户名已存在");
        }
        audit.record(new AuditRecorder.AuditEntry(tenantId, operator.memberId(), "member.created",
                "member", memberId, null, Map.of("username", request.username(), "role", request.role())));
        TenantMember created = identities.findById(memberId)
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null));
        return ResponseEntity.status(201).body(MemberResponse.of(created));
    }

    @GetMapping
    public List<MemberResponse> list(@PathVariable String tenantId, HttpServletRequest request) {
        requireTenantAdmin(operators.require(request), tenantId);
        return identities.listByTenant(tenantId).stream().map(MemberResponse::of).collect(Collectors.toList());
    }

    private void requireTenantAdmin(AuthenticatedOperator operator, String tenantId) {
        if (!TenantRole.ADMIN.name().equals(operator.tenantRole())) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, null);
        }
        if (!operator.tenantId().equals(tenantId)) {
            // 管理其他租户的成员与访问不存在资源同等对待
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
    }
}
