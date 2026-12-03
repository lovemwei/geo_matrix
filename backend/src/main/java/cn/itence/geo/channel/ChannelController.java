package cn.itence.geo.channel;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 渠道账号、账号分组与当日额度。 */
@RestController
@RequestMapping("/api/v1")
public class ChannelController {

    private final ChannelService service;
    private final ChannelAuthorizationService authorizations;
    private final OperatorResolver operators;

    public ChannelController(ChannelService service, ChannelAuthorizationService authorizations,
                             OperatorResolver operators) {
        this.service = service;
        this.authorizations = authorizations;
        this.operators = operators;
    }

    public record RegisterRequest(@NotBlank String projectId,
                                  @NotBlank @Pattern(regexp = "^(DOUYIN|XIAOHONGSHU|VIDEO_ACCOUNT)$") String channel,
                                  @NotBlank @Size(max = 191) String identifier,
                                  @NotBlank @Size(max = 128) String displayName,
                                  @Size(max = 512) String homeUrl,
                                  Integer dailyLimit) {
    }

    public record PatchRequest(@Size(max = 128) String displayName, @Size(max = 512) String homeUrl,
                               Boolean publishEnabled, Integer dailyLimit,
                               @Pattern(regexp = "^(ACTIVE|PENDING|EXPIRED|REVOKED)$") String authStatus,
                               @Pattern(regexp = "^(ACTIVE|ARCHIVED)$") String status) {
    }

    public record CreateGroupRequest(@NotBlank String projectId, @NotBlank @Size(max = 64) String name) {
    }

    public record MembersRequest(int version, List<String> accountIds) {
    }

    @GetMapping("/channel-accounts")
    public List<ChannelService.AccountResponse> list(@RequestParam String projectId,
                                                     @RequestParam(required = false) String channel,
                                                     @RequestParam(required = false) String authStatus,
                                                     @RequestParam(required = false) String status,
                                                     @RequestParam(required = false) String groupId,
                                                     HttpServletRequest request) {
        return service.list(operators.require(request), projectId, channel, authStatus, status, groupId);
    }

    @PostMapping("/channel-accounts/manual")
    public ResponseEntity<ChannelService.AccountResponse> register(@Valid @RequestBody RegisterRequest body,
                                                                   HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.registerManual(operators.require(request),
                new ChannelService.RegisterCommand(body.projectId(), body.channel(), body.identifier(),
                        body.displayName(), body.homeUrl(), body.dailyLimit())));
    }

    @PatchMapping("/channel-accounts/{id}")
    public ChannelService.AccountResponse patch(@PathVariable String id, @Valid @RequestBody PatchRequest body,
                                                HttpServletRequest request) {
        return service.patch(operators.require(request), id,
                new ChannelService.PatchCommand(body.displayName(), body.homeUrl(), body.publishEnabled(),
                        body.dailyLimit(), body.authStatus(), body.status()));
    }

    @PostMapping("/channel-accounts/{id}/revoke")
    public ChannelService.AccountResponse revoke(@PathVariable String id, HttpServletRequest request) {
        return authorizations.revoke(operators.require(request), id);
    }

    public record StartAuthorizationRequest(@NotBlank String projectId, @NotBlank String accountId) {
    }

    public record CompleteAuthorizationRequest(@NotBlank String code, @NotBlank String state) {
    }

    /** 发起官方授权，返回平台授权地址与一次性状态。 */
    @PostMapping("/channel-authorizations")
    public ChannelAuthorizationService.StartResult startAuthorization(@Valid @RequestBody StartAuthorizationRequest body,
            HttpServletRequest request) {
        return authorizations.start(operators.require(request),
                new ChannelAuthorizationService.StartCommand(body.projectId(), body.accountId()));
    }

    /** 提交授权码：用平台返回的授权码换取令牌并落库；需回带发起时返回的一次性状态。 */
    @PostMapping("/channel-authorizations/{id}/complete")
    public ChannelService.AccountResponse completeAuthorization(@PathVariable String id,
            @Valid @RequestBody CompleteAuthorizationRequest body, HttpServletRequest request) {
        return authorizations.complete(operators.require(request), id,
                new ChannelAuthorizationService.CompleteCommand(body.code(), body.state()));
    }

    @GetMapping("/channel-accounts/{id}/quota")
    public QuotaBucket quota(@PathVariable String id, HttpServletRequest request) {
        return service.quota(operators.require(request), id);
    }

    @GetMapping("/account-groups")
    public List<ChannelService.GroupView> groups(@RequestParam String projectId, HttpServletRequest request) {
        return service.listGroups(operators.require(request), projectId);
    }

    @PostMapping("/account-groups")
    public ResponseEntity<ChannelService.GroupView> createGroup(@Valid @RequestBody CreateGroupRequest body,
                                                                HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.createGroup(operators.require(request),
                new ChannelService.GroupCommand(body.projectId(), body.name())));
    }

    @PutMapping("/account-groups/{id}/members")
    public ChannelService.GroupView updateMembers(@PathVariable String id, @RequestBody MembersRequest body,
                                                  HttpServletRequest request) {
        return service.updateMembers(operators.require(request), id,
                new ChannelService.MembersCommand(body.version(), body.accountIds()));
    }
}
