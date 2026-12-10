package cn.itence.geo.graphics;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;

import cn.itence.geo.common.auth.OperatorResolver;
import cn.itence.geo.media.MediaService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 模板制图接口：模板与布局版本、按模板渲染到素材库。 */
@RestController
@RequestMapping("/api/v1")
public class ImageTemplateController {

    private final ImageTemplateService service;
    private final OperatorResolver operators;

    public ImageTemplateController(ImageTemplateService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateRequest(@NotBlank String projectId, @NotBlank @Size(max = 64) String name,
                                @Min(200) @Max(2048) Integer width, @Min(200) @Max(2048) Integer height,
                                JsonNode layout) {
    }

    public record UpdateRequest(@Size(max = 64) String name, JsonNode layout, Boolean archive) {
    }

    public record RenderRequest(@Size(max = 120) String title, @Size(max = 600) String description,
                                @Size(max = 60) String brand,
                                @Size(max = 20) List<@Size(max = 120) String> titles,
                                @Min(1) @Max(10) Integer count, @Size(max = 36) String groupId) {
    }

    @GetMapping("/image-templates")
    public List<ImageTemplateService.TemplateResponse> list(@RequestParam String projectId,
                                                            @RequestParam(required = false) String status,
                                                            HttpServletRequest request) {
        return service.list(operators.require(request), projectId, status);
    }

    @PostMapping("/image-templates")
    public ImageTemplateService.TemplateResponse create(@Valid @RequestBody CreateRequest body,
                                                        HttpServletRequest request) {
        return service.create(operators.require(request),
                new ImageTemplateService.CreateCommand(body.projectId(), body.name(), body.width(), body.height(),
                        body.layout()));
    }

    @GetMapping("/image-templates/{id}")
    public ImageTemplateService.TemplateResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PatchMapping("/image-templates/{id}")
    public ImageTemplateService.TemplateResponse update(@PathVariable String id,
                                                        @Valid @RequestBody UpdateRequest body,
                                                        HttpServletRequest request) {
        return service.update(operators.require(request), id,
                new ImageTemplateService.UpdateCommand(body.name(), body.layout(), body.archive()));
    }

    @GetMapping("/image-templates/{id}/versions")
    public List<ImageTemplateService.VersionResponse> versions(@PathVariable String id,
                                                               HttpServletRequest request) {
        return service.versions(operators.require(request), id);
    }

    /** 渲染到素材库：titles 每个标题一张（≤20），否则按 count（1～10）出同文案多张。 */
    @PostMapping("/image-templates/{id}/render")
    public List<MediaService.AssetResponse> render(@PathVariable String id, @Valid @RequestBody RenderRequest body,
                                                   HttpServletRequest request) {
        return service.render(operators.require(request), id,
                new ImageTemplateService.RenderCommand(body.title(), body.description(), body.brand(),
                        body.titles(), body.count(), body.groupId()));
    }
}
