package cn.itence.geo.mix;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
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
import jakarta.validation.constraints.Size;

/** 快速成片：标题 + 多镜头直拼 + 可选字幕。 */
@RestController
@RequestMapping("/api/v1")
public class VideoMixTaskController {

    private final VideoMixTaskService service;
    private final OperatorResolver operators;

    public VideoMixTaskController(VideoMixTaskService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateRequest(@NotBlank String projectId,
                                @NotBlank @Size(max = 120) String title,
                                @Size(max = 2000) String script,
                                Boolean subtitleEnabled,
                                @Min(3) @Max(60) Integer durationSeconds,
                                @NotBlank @Size(max = 32) String spec,
                                @Size(max = 10) List<@NotBlank String> clipAssetIds,
                                String groupId) {
    }

    @PostMapping("/video-mix-tasks")
    public ResponseEntity<VideoMixTaskService.TaskResponse> create(@Valid @RequestBody CreateRequest body,
                                                                   HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.create(operators.require(request),
                new VideoMixTaskService.CreateCommand(body.projectId(), body.title(), body.script(),
                        body.subtitleEnabled(), body.durationSeconds(), body.spec(), body.clipAssetIds(),
                        body.groupId())));
    }

    @GetMapping("/video-mix-tasks")
    public List<VideoMixTaskService.TaskResponse> list(@RequestParam String projectId,
                                                       @RequestParam(required = false) Integer limit,
                                                       HttpServletRequest request) {
        return service.list(operators.require(request), projectId, limit);
    }

    @GetMapping("/video-mix-tasks/{id}")
    public VideoMixTaskService.TaskResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PostMapping("/video-mix-tasks/{id}/retry")
    public VideoMixTaskService.TaskResponse retry(@PathVariable String id, HttpServletRequest request) {
        return service.retry(operators.require(request), id);
    }
}
