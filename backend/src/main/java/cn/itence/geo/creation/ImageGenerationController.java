package cn.itence.geo.creation;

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
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** AI 图片创作：提交、列表、详情与失败补跑。 */
@RestController
@RequestMapping("/api/v1")
public class ImageGenerationController {

    private final ImageGenerationService service;
    private final OperatorResolver operators;

    public ImageGenerationController(ImageGenerationService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateRequest(@NotBlank String projectId,
                                @NotBlank @Size(max = 1000) String prompt,
                                @Size(max = 500) String negativePrompt,
                                @NotBlank @Size(max = 32) String spec,
                                @NotBlank @Pattern(regexp = "^(TEXT2IMG|IMG2IMG)$") String mode,
                                @Min(1) @Max(10) Integer count,
                                @Size(max = 3) List<@NotBlank String> referenceAssetIds,
                                String groupId) {
    }

    @PostMapping("/image-generations")
    public ResponseEntity<ImageGenerationService.GenerationResponse> create(
            @Valid @RequestBody CreateRequest body, HttpServletRequest request) {
        ImageGenerationService.GenerationResponse created = service.create(operators.require(request),
                new ImageGenerationService.CreateCommand(body.projectId(), body.prompt(), body.negativePrompt(),
                        body.spec(), body.mode(), body.count(), body.referenceAssetIds(), body.groupId()));
        return ResponseEntity.status(201).body(created);
    }

    @GetMapping("/image-generations")
    public List<ImageGenerationService.GenerationResponse> list(@RequestParam String projectId,
                                                                @RequestParam(required = false) Integer limit,
                                                                HttpServletRequest request) {
        return service.list(operators.require(request), projectId, limit);
    }

    @GetMapping("/image-generations/{id}")
    public ImageGenerationService.GenerationResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PostMapping("/image-generations/{id}/retry")
    public ImageGenerationService.GenerationResponse retry(@PathVariable String id, HttpServletRequest request) {
        return service.retry(operators.require(request), id);
    }
}
