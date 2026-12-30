package cn.itence.geo.delivery;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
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
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 私信聚合与自动回复：读取与回复按渠道能力位开放。 */
@RestController
@RequestMapping("/api/v1")
public class DeliveryController {

    private final DeliveryService service;
    private final OperatorResolver operators;

    public DeliveryController(DeliveryService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record SyncRequest(@NotBlank String projectId, @NotBlank String accountId) {
    }

    public record ReplyBody(@NotBlank @Size(max = 1000) String content) {
    }

    public record CreateRuleBody(@NotBlank String projectId,
                                 @Size(max = 36) String accountId,
                                 @NotBlank @Pattern(regexp = "^(KEYWORD|DEFAULT)$") String matchType,
                                 @Size(max = 20) List<@Size(max = 20) String> keywords,
                                 @NotBlank @Size(max = 1000) String replyText,
                                 Boolean enabled,
                                 @Min(0) @Max(1000) Integer priority) {
    }

    public record UpdateRuleBody(@Size(max = 36) String accountId,
                                 @Pattern(regexp = "^(KEYWORD|DEFAULT)$") String matchType,
                                 @Size(max = 20) List<@Size(max = 20) String> keywords,
                                 @Size(max = 1000) String replyText,
                                 Boolean enabled,
                                 @Min(0) @Max(1000) Integer priority) {
    }

    @GetMapping("/channel-messages/capabilities")
    public List<DeliveryService.CapabilityView> capabilities(@RequestParam String projectId,
                                                             HttpServletRequest request) {
        return service.capabilities(operators.require(request), projectId);
    }

    @GetMapping("/channel-messages")
    public List<DeliveryService.MessageView> list(@RequestParam String projectId,
                                                  @RequestParam(required = false) String accountId,
                                                  @RequestParam(defaultValue = "false") boolean unreadOnly,
                                                  @RequestParam(required = false) Integer limit,
                                                  HttpServletRequest request) {
        return service.list(operators.require(request), projectId, accountId, unreadOnly, limit);
    }

    @PostMapping("/channel-messages/sync")
    public DeliveryService.SyncResult sync(@Valid @RequestBody SyncRequest body, HttpServletRequest request) {
        return service.sync(operators.require(request),
                new DeliveryService.SyncCommand(body.projectId(), body.accountId()));
    }

    @PostMapping("/channel-messages/{id}/read")
    public DeliveryService.MessageView markRead(@PathVariable String id, HttpServletRequest request) {
        return service.markRead(operators.require(request), id);
    }

    @PostMapping("/channel-messages/{id}/replies")
    public DeliveryService.MessageView reply(@PathVariable String id, @Valid @RequestBody ReplyBody body,
                                             HttpServletRequest request) {
        return service.reply(operators.require(request), id, body.content());
    }

    @GetMapping("/auto-reply-rules")
    public List<DeliveryService.RuleResponse> listRules(@RequestParam String projectId,
                                                        HttpServletRequest request) {
        return service.listRules(operators.require(request), projectId);
    }

    @PostMapping("/auto-reply-rules")
    public ResponseEntity<DeliveryService.RuleResponse> createRule(@Valid @RequestBody CreateRuleBody body,
                                                                   HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.createRule(operators.require(request),
                new DeliveryService.RuleCommand(body.projectId(), body.accountId(), body.matchType(),
                        body.keywords(), body.replyText(), body.enabled(), body.priority())));
    }

    @PatchMapping("/auto-reply-rules/{id}")
    public DeliveryService.RuleResponse updateRule(@PathVariable String id, @Valid @RequestBody UpdateRuleBody body,
                                                   HttpServletRequest request) {
        return service.updateRule(operators.require(request), id,
                new DeliveryService.RuleCommand(null, body.accountId(), body.matchType(), body.keywords(),
                        body.replyText(), body.enabled(), body.priority()));
    }

    @DeleteMapping("/auto-reply-rules/{id}")
    public ResponseEntity<Void> deleteRule(@PathVariable String id, HttpServletRequest request) {
        service.deleteRule(operators.require(request), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/auto-reply-logs")
    public List<DeliveryService.LogResponse> logs(@RequestParam String projectId,
                                                  @RequestParam(required = false) Integer limit,
                                                  HttpServletRequest request) {
        return service.logs(operators.require(request), projectId, limit);
    }
}
