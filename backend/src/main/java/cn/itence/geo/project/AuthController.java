package cn.itence.geo.project;

import java.time.Instant;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.auth.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService auth;
    private final OperatorResolver operators;

    public AuthController(AuthService auth, OperatorResolver operators) {
        this.auth = auth;
        this.operators = operators;
    }

    public record BootstrapRequest(
            @NotBlank @Size(max = 128) String tenantName,
            @Size(max = 64) String timezone,
            @NotBlank @Pattern(regexp = "^[A-Za-z0-9_.@-]{2,64}$") String adminUsername,
            @NotBlank @Size(min = 8, max = 72) String adminPassword,
            @NotBlank @Size(max = 64) String adminDisplayName) {
    }

    public record LoginRequest(@NotBlank String username, @NotBlank String password) {
    }

    public record LoginResponse(String token, Instant expiresAt, OperatorResponse operator) {
    }

    public record OperatorResponse(String memberId, String tenantId, String tenantRole,
                                   String username, String displayName) {

        static OperatorResponse of(AuthenticatedOperator operator) {
            return new OperatorResponse(operator.memberId(), operator.tenantId(),
                    operator.tenantRole(), operator.username(), operator.displayName());
        }
    }

    @PostMapping("/bootstrap")
    public ResponseEntity<AuthService.BootstrapResult> bootstrap(@Valid @RequestBody BootstrapRequest request) {
        String timezone = request.timezone() == null || request.timezone().isBlank()
                ? "Asia/Shanghai" : request.timezone();
        AuthService.BootstrapResult result = auth.bootstrap(request.tenantName(), timezone,
                request.adminUsername(), request.adminPassword(), request.adminDisplayName());
        return ResponseEntity.status(201).body(result);
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        AuthService.LoginResult result = auth.login(request.username(), request.password());
        return new LoginResponse(result.token(), result.expiresAt(), OperatorResponse.of(result.operator()));
    }

    @GetMapping("/me")
    public OperatorResponse me(HttpServletRequest request) {
        return OperatorResponse.of(operators.require(request));
    }
}
