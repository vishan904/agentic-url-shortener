package com.example.engineering;

import static com.example.engineering.WorkflowGraph.*;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class WorkflowEngine {
    static class Retryable extends IOException {
        Retryable(String detail) { super(detail); }
    }

    private static final Logger LOG = LoggerFactory.getLogger(WorkflowEngine.class);
    private final WorkflowStore store;
    private final Workspace workspace;
    private final CodexAgent agent;
    private final DataSource dataSource;
    private final int retryLimit;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore slots = new Semaphore(4);
    private final Object[] mutationLocks = new Object[32];
    private volatile Connection lease;

    WorkflowEngine(WorkflowStore store, Workspace workspace, CodexAgent agent, DataSource dataSource,
                   @Value("${engineering.retry-limit}") int retryLimit) {
        this.store = store;
        this.workspace = workspace;
        this.agent = agent;
        this.dataSource = dataSource;
        this.retryLimit = Math.clamp(retryLimit, 0, 4);
        java.util.Arrays.setAll(mutationLocks, index -> new Object());
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() throws SQLException {
        Connection connection = dataSource.getConnection();
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT pg_try_advisory_lock(34029271)")) {
            if (!result.next() || !result.getBoolean(1)) throw new SQLException("An engine already owns this database");
            store.recover();
            lease = connection;
        } catch (RuntimeException | SQLException exception) {
            connection.close();
            throw exception;
        }
    }

    @Scheduled(fixedDelay = 300)
    void schedule() throws SQLException {
        Connection connection = lease;
        if (connection == null || !connection.isValid(2)) return;
        while (slots.tryAcquire()) {
            WorkflowStore.Job job;
            try {
                job = store.claim();
            } catch (RuntimeException exception) {
                slots.release();
                throw exception;
            }
            if (job == null) {
                slots.release();
                return;
            }
            executor.submit(() -> {
                try { execute(job); }
                finally { slots.release(); }
            });
        }
    }

    private void execute(WorkflowStore.Job job) {
        try {
            var workflow = store.workflow(job.id());
            String output = run(job, workflow);
            if (output.isBlank()) throw new IllegalArgumentException("Task failed exit validation: empty output");
            boolean wait = switch (job.step()) {
                case CLARIFY, CHANGE_REVIEW, RELEASE_REVIEW -> true;
                default -> false;
            };
            store.finish(job, output, wait);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            if (lease != null) store.failure(job, "Execution interrupted", true, retryLimit);
        } catch (IOException | RuntimeException exception) {
            String detail = exception.getMessage();
            if (detail == null) detail = exception.getClass().getSimpleName();
            LOG.info("workflow={} step={} failure={}", job.id(), job.step(), exception.getClass().getSimpleName());
            store.failure(job, detail.substring(0, Math.min(detail.length(), 3000)), exception instanceof Retryable, retryLimit);
        }
    }

    private String run(WorkflowStore.Job job, WorkflowStore.Workflow workflow) throws IOException, InterruptedException {
        Scenario scenario = workflow.scenario();
        String baseline = workspace.baseline(scenario);
        boolean live = workflow.mode() == Mode.LIVE;
        return switch (job.step()) {
            case ANALYZE -> write(job, live, workflow.requirement(),
                    "Interpret the requirement and identify ambiguity. Return plain text.",
                    "Requirement received: " + workflow.requirement() + "\nScenario: " + scenario);
            case CLARIFY -> write(job, live, text(job, Step.ANALYZE),
                    "Ask at most two concrete clarification questions; do not invent targets.",
                    "What concurrent load must preserve exact analytics? Which fields do you require? "
                            + "The deterministic fixture supports exact counts for 64 concurrent redirects and total count only.");
            case NORMALIZE -> write(job, live, text(job, Step.ANALYZE) + "\nHuman answer: " + workflow.clarification(),
                    "Normalize the problem and enumerate measurable acceptance criteria, assumptions and open issues.",
                    normalized(workflow));
            case PLAN -> write(job, live, text(job, Step.NORMALIZE),
                    "Decompose the change into focused edits and validation, explaining dependencies.",
                    scenario == Scenario.AMBIGUOUS
                            ? "Inspect the redirect transaction and atomic SQL update. Preserve production code. "
                              + "Extend the integration test to start with zero, issue 64 requests, assert all 302s, "
                              + "and verify exactly 64 increments. Run the PostgreSQL regression suite and review evidence."
                            : "Inspect baseline; design and inspect in parallel; propose a diff; review; apply; "
                              + "run tests, safety checks and documentation in parallel; validate and review release.");
            case ARCHITECTURE -> write(job, live, text(job, Step.NORMALIZE, Step.PLAN),
                    "Describe the minimal architecture and trade-offs, considering the existing Spring/PostgreSQL design.",
                    "Spring MVC endpoints, JPA persistence and PostgreSQL constraints. Keep the redirect counter atomic. "
                            + "Review migrations and preserve regression behavior.");
            case IMPACT -> {
                String source = workspace.source(scenario, live);
                yield write(job, live, text(job, Step.NORMALIZE, Step.PLAN) + "\n" + source,
                        "Analyze impact across source, API, schema and data flow.",
                        "Inspected preserved source inventory:\n" + source + "\n" + normalized(workflow));
            }
            case PROPOSE -> proposal(job, workflow);
            case CHANGE_REVIEW -> "Baseline: " + baseline + "\nProposal SHA-256: "
                    + store.artifact(job.id(), Step.PROPOSE).hash() + "\n\n" + text(job, Step.PROPOSE);
            case APPLY -> {
                synchronized (mutationLocks[Math.floorMod(job.id().hashCode(), mutationLocks.length)]) {
                    if (!store.current(job)) throw new InterruptedException("Apply was superseded");
                    var proposal = store.artifact(job.id(), Step.PROPOSE);
                    String expectedReview = "Baseline: " + baseline + "\nProposal SHA-256: "
                            + proposal.hash() + "\n\n" + proposal.content();
                    if (!store.artifact(job.id(), Step.CHANGE_REVIEW).content().equals(expectedReview)) {
                        throw new IllegalArgumentException("Approved patch or baseline no longer matches review");
                    }
                    String patch = proposal.content();
                    Path candidate = workspace.prepare(job, scenario, patch, patch.equals(workspace.fixture(scenario)), true);
                    yield candidate.getFileName() + "\nWorkspace SHA-256: " + Workspace.treeHash(candidate)
                            + "\nBaseline SHA-256: " + baseline;
                }
            }
            case TEST -> {
                if (workflow.injectFailure() && job.attempt() == 1) {
                    store.audit(job.id(), job.step(), job.version(), "engine", "INJECTED_FAILURE", "Transient worker failure");
                    throw new Retryable("Injected transient worker failure before build submission");
                }
                yield workspace.build(job, candidate(job), store);
            }
            case SECURITY -> {
                String patch = store.artifact(job.id(), Step.PROPOSE).content();
                workspace.validatePatch(patch, patch.equals(workspace.fixture(scenario)));
                yield "Diff path/type policy passed. Candidate SHA-256: " + Workspace.treeHash(candidate(job))
                        + "\nBuild isolation: configured offline worker. This check does not establish vulnerability absence.";
            }
            case DOCUMENT -> write(job, live, text(job, Step.NORMALIZE, Step.IMPACT, Step.APPLY),
                    "Draft concise API and migration documentation. Do not claim validation has passed.",
                    "Candidate: " + text(job, Step.APPLY) + "\nContract and validation targets:\n" + normalized(workflow));
            case RELEASE -> "Baseline: " + baseline + "\nRelease evidence digest: "
                    + Workspace.hash(text(job, Step.APPLY, Step.TEST, Step.SECURITY, Step.DOCUMENT)) + "\n\n"
                    + text(job, Step.APPLY, Step.TEST, Step.SECURITY, Step.DOCUMENT);
            case RELEASE_REVIEW -> "Baseline: " + baseline + "\nRelease SHA-256: "
                    + store.artifact(job.id(), Step.RELEASE).hash() + "\n\n" + text(job, Step.RELEASE);
            case SUMMARY -> "Requirement: " + workflow.requirement() + "\nClarification: " + workflow.clarification()
                    + "\nExecution mode: " + workflow.mode() + "\n"
                    + text(job, Step.NORMALIZE, Step.PLAN, Step.ARCHITECTURE, Step.IMPACT, Step.RELEASE)
                    + "\nRecorded decisions: " + store.detail(job.id()).get("decisions")
                    + "\nAudit history: " + store.audit(job.id());
            case RESTORE -> {
                synchronized (mutationLocks[Math.floorMod(job.id().hashCode(), mutationLocks.length)]) {
                    yield workspace.restore(job.id(), scenario);
                }
            }
        };
    }

    private Path candidate(WorkflowStore.Job job) throws IOException {
        return workspace.checkout(job.id(), store.artifact(job.id(), Step.APPLY).content().lines().findFirst().orElseThrow());
    }

    private String proposal(WorkflowStore.Job job, WorkflowStore.Workflow workflow) throws IOException, InterruptedException {
        String fixture = workspace.fixture(workflow.scenario());
        if (workflow.mode() == Mode.LIVE) {
            try {
                String candidate = agent.generate(text(job, Step.NORMALIZE, Step.ARCHITECTURE, Step.IMPACT) + "\n"
                                + workspace.source(workflow.scenario(), true),
                        "Return only a unified diff starting with diff --git. Change Java source, tests and SQL migrations only.");
                workspace.prepare(job, workflow.scenario(), candidate + "\n", false, false);
                store.audit(job.id(), job.step(), job.version(), "codex", "AGENT_RESULT", "Exit 0; validated live Git diff");
                return candidate + "\n";
            } catch (IOException | IllegalArgumentException exception) {
                if (job.attempt() <= retryLimit && exception instanceof Retryable retryable) throw retryable;
                store.audit(job.id(), job.step(), job.version(), "engine", "FALLBACK",
                        "Live proposal unavailable or rejected; trying deterministic fixture");
            }
        }
        if (workflow.scenario() == Scenario.AMBIGUOUS && !supportedClarification(workflow.clarification())) {
            throw new IllegalArgumentException("No deterministic fixture matches the supplied clarification");
        }
        workspace.prepare(job, workflow.scenario(), fixture, true, false);
        store.audit(job.id(), job.step(), job.version(), "deterministic", "FIXTURE_VALIDATED",
                "Git apply --check succeeded for fixture " + Workspace.hash(fixture));
        return fixture;
    }

    static boolean supportedClarification(String text) {
        if (text == null) return false;
        String answer = text.toLowerCase(Locale.ROOT);
        return answer.contains("64 concurrent redirect") && answer.contains("exact")
                && (answer.contains("no additional analytics fields") || answer.contains("not introduce additional analytics fields"));
    }

    private String normalized(WorkflowStore.Workflow workflow) {
        return switch (workflow.scenario()) {
            case GREENFIELD -> "Create HTTP(S) short URLs, redirect with 302, expose exact count; validate concurrent increments.";
            case BROWNFIELD -> "Add optional UTC expiration, with 410 for expired links and no increment. Existing links stay valid. "
                    + "The local fixture also adds optional aliases and tests conflicts.";
            case AMBIGUOUS -> "Clarified requirement: " + workflow.clarification();
        };
    }

    private String write(WorkflowStore.Job job, boolean live, String input, String instruction, String fallback)
            throws InterruptedException {
        if (live) {
            try {
                String response = agent.generate(input, instruction);
                if (response.length() > 12_000) throw new IllegalArgumentException("Narrative exceeds limit");
                store.audit(job.id(), job.step(), job.version(), "codex", "AGENT_RESULT", "Exit 0; live narrative");
                return response;
            } catch (IOException | IllegalArgumentException exception) {
                store.audit(job.id(), job.step(), job.version(), "engine", "FALLBACK",
                        "Live narrative unavailable; using deterministic scenario data");
            }
        }
        return fallback;
    }

    private String text(WorkflowStore.Job job, Step... steps) {
        var result = new StringBuilder();
        for (Step step : steps) result.append(step).append(":\n")
                .append(store.artifact(job.id(), step).content()).append("\n\n");
        return result.toString();
    }

    @PreDestroy
    void close() throws SQLException {
        Connection connection = lease;
        lease = null;
        executor.shutdownNow();
        if (connection != null) connection.close();
    }
}
