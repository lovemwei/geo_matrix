package cn.itence.geo.creation;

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
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 文本资源与分组：手工录入、列表与归档（AI 产物由创作 Worker 写入）。 */
@RestController
@RequestMapping("/api/v1")
public class TextResourceController {

    private final TextResourceService service;
    private final OperatorResolver operators;

    public TextResourceController(TextResourceService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateTextRequest(@NotBlank String projectId,
                                    @NotBlank @Pattern(regexp = "^(TITLE|TOPIC|KEYWORD|DESCRIPTION)$") String kind,
                                    @NotBlank @Size(max = 4000) String content,
                                    @Size(max = 36) String groupId,
                                    @Size(max = 64) String category) {
    }

    public record CategoryRequest(@Size(max = 64) String category) {
    }

    public record ArchiveRequest(@NotBlank @Pattern(regexp = "^(true|false)$") String archive) {
    }

    public record CreateGroupRequest(@NotBlank String projectId,
                                     @NotBlank @Pattern(regexp = "^(TITLE|TOPIC|KEYWORD|DESCRIPTION|IMAGE)$") String kind,
                                     @NotBlank @Size(max = 64) String name) {
    }

    @GetMapping("/text-resources")
    public List<TextResourceService.ResourceResponse> list(@RequestParam String projectId,
                                                           @RequestParam(required = false) String kind,
                                                           @RequestParam(required = false) String category,
                                                           @RequestParam(required = false) String groupId,
                                                           @RequestParam(required = false) String source,
                                                           @RequestParam(required = false) String status,
                                                           HttpServletRequest request) {
        return service.list(operators.require(request), projectId, kind, category, groupId, source, status);
    }

    /** 已有分类：页面筛选与归类下拉的数据来源。 */
    @GetMapping("/text-resources/categories")
    public List<String> categories(@RequestParam String projectId,
                                   @RequestParam(required = false) String kind,
                                   HttpServletRequest request) {
        return service.listCategories(operators.require(request), projectId, kind);
    }

    @PostMapping("/text-resources")
    public ResponseEntity<TextResourceService.ResourceResponse> create(@Valid @RequestBody CreateTextRequest body,
                                                                       HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.createManual(operators.require(request), body.projectId(),
                body.kind(), body.content(), body.groupId(), body.category()));
    }

    /** 归档：沿用无请求体的 PATCH，保持既有调用方兼容。 */
    @PatchMapping("/text-resources/{id}")
    public TextResourceService.ResourceResponse archive(@PathVariable String id, HttpServletRequest request) {
        return service.archive(operators.require(request), id);
    }

    /** 归类：分类留空即清除分类。 */
    @PatchMapping("/text-resources/{id}/category")
    public TextResourceService.ResourceResponse categorize(@PathVariable String id,
                                                           @RequestBody CategoryRequest body,
                                                           HttpServletRequest request) {
        return service.updateCategory(operators.require(request), id, body.category());
    }

    @GetMapping("/resource-groups")
    public List<TextResourceService.GroupResponse> groups(@RequestParam String projectId,
                                                          @RequestParam(required = false) String kind,
                                                          HttpServletRequest request) {
        return service.listGroups(operators.require(request), projectId, kind);
    }

    @PostMapping("/resource-groups")
    public ResponseEntity<TextResourceService.GroupResponse> createGroup(@Valid @RequestBody CreateGroupRequest body,
                                                                         HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.createGroup(operators.require(request), body.projectId(),
                body.kind(), body.name()));
    }
}
