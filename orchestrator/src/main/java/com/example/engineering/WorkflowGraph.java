package com.example.engineering;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class WorkflowGraph {
    enum Scenario { GREENFIELD, BROWNFIELD, AMBIGUOUS }
    enum Mode { LIVE, DETERMINISTIC }
    enum Status { ACTIVE, STOPPING, CANCELLED, FAILED, REJECTED, COMPLETED, INTERVENTION }
    enum State { PENDING, RUNNING, WAITING, DONE, FAILED, CANCELLED }
    enum Step {
        ANALYZE, CLARIFY, NORMALIZE, PLAN, ARCHITECTURE, IMPACT, PROPOSE, CHANGE_REVIEW,
        APPLY, TEST, SECURITY, DOCUMENT, RELEASE, RELEASE_REVIEW, SUMMARY, RESTORE
    }

    static Map<Step, List<Step>> create(Scenario scenario) {
        var graph = new LinkedHashMap<Step, List<Step>>();
        graph.put(Step.ANALYZE, List.of());
        if (scenario == Scenario.AMBIGUOUS) graph.put(Step.CLARIFY, List.of(Step.ANALYZE));
        graph.put(Step.NORMALIZE, List.of(scenario == Scenario.AMBIGUOUS ? Step.CLARIFY : Step.ANALYZE));
        graph.put(Step.PLAN, List.of(Step.NORMALIZE));
        graph.put(Step.ARCHITECTURE, List.of(Step.PLAN));
        graph.put(Step.IMPACT, List.of(Step.PLAN));
        graph.put(Step.PROPOSE, List.of(Step.ARCHITECTURE, Step.IMPACT));
        graph.put(Step.CHANGE_REVIEW, List.of(Step.PROPOSE));
        graph.put(Step.APPLY, List.of(Step.CHANGE_REVIEW));
        graph.put(Step.TEST, List.of(Step.APPLY));
        graph.put(Step.SECURITY, List.of(Step.APPLY));
        graph.put(Step.DOCUMENT, List.of(Step.APPLY));
        graph.put(Step.RELEASE, List.of(Step.TEST, Step.SECURITY, Step.DOCUMENT));
        graph.put(Step.RELEASE_REVIEW, List.of(Step.RELEASE));
        graph.put(Step.SUMMARY, List.of(Step.RELEASE_REVIEW));
        validate(graph);
        return graph;
    }

    static void validate(Map<Step, List<Step>> graph) {
        var remaining = new EnumMap<Step, Integer>(Step.class);
        var ready = new ArrayDeque<Step>();
        graph.forEach((step, dependencies) -> {
            if (!graph.keySet().containsAll(dependencies) || Set.copyOf(dependencies).size() != dependencies.size()) {
                throw new IllegalArgumentException("Invalid dependencies for " + step);
            }
            remaining.put(step, dependencies.size());
            if (dependencies.isEmpty()) ready.add(step);
        });
        int visited = 0;
        while (!ready.isEmpty()) {
            Step done = ready.remove();
            visited++;
            graph.forEach((step, dependencies) -> {
                if (dependencies.contains(done) && remaining.merge(step, -1, Integer::sum) == 0) ready.add(step);
            });
        }
        if (visited != graph.size()) throw new IllegalArgumentException("Workflow graph contains a cycle");
    }

    static Set<Step> descendants(Map<Step, List<Step>> graph, Step changed) {
        var affected = new LinkedHashSet<Step>();
        affected.add(changed);
        boolean expanded;
        do {
            expanded = false;
            for (var entry : graph.entrySet()) {
                if (entry.getValue().stream().anyMatch(affected::contains)) expanded |= affected.add(entry.getKey());
            }
        } while (expanded);
        return affected;
    }

    private WorkflowGraph() {}
}
