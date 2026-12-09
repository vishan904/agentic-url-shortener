package com.example.engineering;

import static com.example.engineering.WorkflowGraph.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/workflows")
class WorkflowController {
    record Submission(@NotNull Scenario scenario, @NotNull Mode mode,
                      @NotBlank @Size(max = 4000) String requirement, Boolean injectFailure) {}
    record Clarification(@NotBlank @Size(max = 4000) String answer) {}
    record Revision(@NotNull Step upstream, @NotBlank @Size(max = 6000) String text,
                    @NotBlank @Size(max = 600) String reason) {}
    record Approval(@Positive int version, @NotBlank @Size(max = 64) String hash,
                    @NotBlank @Size(max = 64) String baseline, @NotNull Boolean approved,
                    @NotBlank @Size(max = 600) String reason) {}

    private final WorkflowStore store;

    WorkflowController(WorkflowStore store) { this.store = store; }

    @PostMapping
    ResponseEntity<Map<String, UUID>> create(@Valid @RequestBody Submission request, Principal principal) {
        UUID id = store.create(request.scenario(), request.mode(), request.requirement(),
                principal.getName(), Boolean.TRUE.equals(request.injectFailure()));
        return ResponseEntity.created(URI.create("/api/workflows/" + id)).body(Map.of("id", id));
    }

    @GetMapping
    List<Map<String, Object>> list() { return store.list(); }

    @GetMapping("/{id}")
    Map<String, Object> details(@PathVariable UUID id) { return store.detail(id); }

    @PostMapping("/{id}/clarifications")
    ResponseEntity<Void> clarify(@PathVariable UUID id, @Valid @RequestBody Clarification input, Principal actor) {
        store.clarify(id, input.answer(), actor.getName());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/revisions")
    ResponseEntity<Void> revise(@PathVariable UUID id, @Valid @RequestBody Revision input, Principal actor) {
        store.revise(id, input.upstream(), input.text(), input.reason(), actor.getName());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/tasks/{step}/approval")
    ResponseEntity<Void> approve(@PathVariable UUID id, @PathVariable Step step,
                                  @Valid @RequestBody Approval input, Principal reviewer) {
        store.decide(id, step, input.version(), input.hash(), input.baseline(),
                input.approved(), input.reason(), reviewer.getName());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/cancel")
    ResponseEntity<Void> cancel(@PathVariable UUID id, Principal actor) {
        store.cancel(id, actor.getName());
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/{id}/audit")
    List<Map<String, Object>> audit(@PathVariable UUID id) { return store.audit(id); }

    @GetMapping("/{id}/artifacts/{step}")
    List<Map<String, Object>> versions(@PathVariable UUID id, @PathVariable Step step) {
        return store.versions(id, step);
    }

    @GetMapping("/{id}/summary")
    Object summary(@PathVariable UUID id) { return store.versions(id, Step.SUMMARY); }

    @GetMapping("/metrics")
    Map<String, Object> metrics() { return store.metrics(); }
}
