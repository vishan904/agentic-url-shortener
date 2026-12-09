package com.example.engineering;

import static com.example.engineering.WorkflowGraph.*;
import static org.assertj.core.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WorkflowGraphTest {
    @Test
    void rejectsMissingDependenciesAndCycles() {
        assertThatIllegalArgumentException().isThrownBy(() -> validate(Map.of(Step.TEST, List.of(Step.APPLY))));
        assertThatIllegalArgumentException().isThrownBy(() ->
                validate(Map.of(Step.TEST, List.of(Step.APPLY), Step.APPLY, List.of(Step.TEST))));
    }

    @Test
    void designsAndInspectsInParallelAndOnlyInvalidatesDescendants() {
        var graph = create(Scenario.BROWNFIELD);
        assertThat(graph.get(Step.ARCHITECTURE)).isEqualTo(graph.get(Step.IMPACT));
        assertThat(graph.get(Step.RELEASE)).containsExactly(Step.TEST, Step.SECURITY, Step.DOCUMENT);
        assertThat(descendants(graph, Step.ARCHITECTURE))
                .contains(Step.APPLY, Step.RELEASE_REVIEW).doesNotContain(Step.IMPACT, Step.PLAN);
    }

    @Test
    void blocksTraversalAndGeneratedBuildConfiguration() {
        var workspace = new Workspace(java.nio.file.Path.of("."), java.nio.file.Path.of("."), java.nio.file.Path.of("."));
        assertThatIllegalArgumentException().isThrownBy(() -> workspace.validatePatch("diff --git a/../../x b/../../x", false));
        assertThatIllegalArgumentException().isThrownBy(() -> workspace.validatePatch("diff --git a/pom.xml b/pom.xml", false));
    }
}
