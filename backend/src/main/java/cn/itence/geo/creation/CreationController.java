package cn.itence.geo.creation;

import java.util.List;
import java.util.Map;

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
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** AI 一键创作：估算、提交、进度查询与失败补跑。 */
@RestController
@RequestMapping("/api/v1")
public class CreationController {

    private final CreationService service;
    private final OperatorResolver operators;

    public CreationController(CreationService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CountsRequest(@Min(0) int titles, @Min(0) int topics,
                                @Min(0) int descriptions, @Min(0) int images) {
        CreationService.Counts toCounts() {
            return new CreationService.Counts(titles, topics, descriptions, images);
        }
    }

    public record QuoteRequest(@NotBlank String projectId, @Valid CountsRequest counts) {
    }

    public record CreateRequest(@NotBlank String projectId, @NotBlank String knowledgeBaseId,
                                @NotBlank @Size(max = 255) String businessWords,
                                @Pattern(regexp = "^(NATIONAL|LOCAL)$") String regionMode,
                                @Size(max = 64) String city,
                                @NotBlank @Size(max = 128) String brandName,
                                @Valid CountsRequest counts,
                                @Min(0) Integer descriptionLength,
                                @Size(max = 64) String imageSpec,
                                @Size(max = 5) Map<String, CreationRequest.PromptRef> promptVersions) {
    }

    @PostMapping("/creation-requests/quote")
    public CreationService.QuoteResponse quote(@Valid @RequestBody QuoteRequest body, HttpServletRequest request) {
        return service.quote(operators.require(request), body.projectId(), body.counts().toCounts());
    }

    @PostMapping("/creation-requests")
    public ResponseEntity<CreationService.RequestResponse> create(@Valid @RequestBody CreateRequest body,
                                                                  HttpServletRequest request) {
        CreationService.RequestResponse created = service.create(operators.require(request),
                new CreationService.CreateCommand(body.projectId(), body.knowledgeBaseId(), body.businessWords(),
                        body.regionMode(), body.city(), body.brandName(), body.counts().toCounts(),
                        body.descriptionLength() == null ? 400 : body.descriptionLength(), body.imageSpec(),
                        body.promptVersions()));
        return ResponseEntity.status(201).body(created);
    }

    @GetMapping("/creation-requests")
    public List<CreationService.RequestResponse> list(@RequestParam String projectId,
                                                      @RequestParam(required = false) String status,
                                                      HttpServletRequest request) {
        return service.list(operators.require(request), projectId, status);
    }

    @GetMapping("/creation-requests/{id}")
    public CreationService.RequestResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PostMapping("/creation-jobs/{id}/retry")
    public CreationService.JobResponse retry(@PathVariable String id, HttpServletRequest request) {
        return service.retry(operators.require(request), id);
    }
}
