package com.example.engineering;

import static com.example.engineering.WorkflowGraph.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class WorkflowStore {
    record Workflow(UUID id, Scenario scenario, Mode mode, String owner, String requirement,
                    String clarification, boolean injectFailure, Status status) {}
    record Job(UUID id, Step step, int version, int attempt) {}
    record Artifact(Step step, int version, String hash, String content) {}

    private final JdbcClient db;

    WorkflowStore(JdbcClient db) { this.db = db; }

    @Transactional
    UUID create(Scenario scenario, Mode mode, String requirement, String owner, boolean inject) {
        UUID id = UUID.randomUUID();
        db.sql("INSERT INTO workflow (id, scenario, mode, owner, requirement, inject_failure) VALUES (?,?,?,?,?,?)")
                .params(id, scenario.name(), mode.name(), owner, requirement, inject).update();
        int index = 0;
        var graph = WorkflowGraph.create(scenario);
        for (Step step : graph.keySet()) {
            db.sql("INSERT INTO task (workflow_id, kind, ordinal) VALUES (?,?,?)")
                    .params(id, step.name(), index++).update();
        }
        graph.forEach((step, dependencies) -> dependencies.forEach(upstream ->
                db.sql("INSERT INTO dependency VALUES (?,?,?)").params(id, step.name(), upstream.name()).update()));
        audit(id, null, null, owner, "WORKFLOW_CREATED", scenario + " / " + mode);
        return id;
    }

    Workflow workflow(UUID id) {
        return db.sql("SELECT * FROM workflow WHERE id=?").param(id).query(this::mapWorkflow).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found"));
    }

    private Workflow mapWorkflow(ResultSet rs, int row) throws SQLException {
        return new Workflow(rs.getObject("id", UUID.class), Scenario.valueOf(rs.getString("scenario")),
                Mode.valueOf(rs.getString("mode")), rs.getString("owner"), rs.getString("requirement"),
                rs.getString("clarification"), rs.getBoolean("inject_failure"), Status.valueOf(rs.getString("status")));
    }

    private Workflow lock(UUID id) {
        return db.sql("SELECT * FROM workflow WHERE id=? FOR UPDATE").param(id).query(this::mapWorkflow).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found"));
    }

    @Transactional
    Job claim() {
        var candidates = db.sql("""
                SELECT t.workflow_id, t.kind, t.version, t.attempts
                FROM workflow w JOIN task t ON t.workflow_id=w.id
                WHERE t.state='PENDING' AND t.ready_at <= now()
                  AND ((w.status='ACTIVE' AND t.kind <> 'RESTORE') OR (w.status='STOPPING' AND t.kind='RESTORE'))
                  AND NOT EXISTS (SELECT 1 FROM dependency d JOIN task upstream
                    ON upstream.workflow_id=d.workflow_id AND upstream.kind=d.upstream_kind
                    WHERE d.workflow_id=t.workflow_id AND d.task_kind=t.kind AND upstream.state <> 'DONE')
                  AND (t.kind <> 'RESTORE' OR NOT EXISTS (SELECT 1 FROM task running
                    WHERE running.workflow_id=w.id AND running.state='RUNNING'))
                ORDER BY w.created_at,t.ordinal LIMIT 1 FOR UPDATE OF w,t SKIP LOCKED
                """).query((rs, row) -> new Job(rs.getObject(1, UUID.class), Step.valueOf(rs.getString(2)),
                        rs.getInt(3), rs.getInt(4) + 1)).list();
        if (candidates.isEmpty()) return null;
        Job job = candidates.getFirst();
        db.sql("""
                UPDATE task SET state='RUNNING',attempts=?,started_at=now(),ended_at=NULL
                WHERE workflow_id=? AND kind=?
                """).params(job.attempt(), job.id(), job.step().name()).update();
        audit(job.id(), job.step(), job.version(), "engine", "TASK_STARTED", "Attempt " + job.attempt());
        return job;
    }

    boolean current(Job job) {
        return db.sql("""
                SELECT count(*) FROM task t JOIN workflow w ON w.id=t.workflow_id
                WHERE w.id=? AND t.kind=? AND t.version=? AND t.attempts=? AND t.state='RUNNING'
                  AND (w.status='ACTIVE' OR (w.status='STOPPING' AND t.kind='RESTORE'))
                """).params(job.id(), job.step().name(), job.version(), job.attempt()).query(Integer.class).single() == 1;
    }

    Artifact artifact(UUID id, Step step) {
        return db.sql("""
                SELECT a.kind,a.version,a.sha256,a.content FROM artifact a JOIN task t
                ON a.workflow_id=t.workflow_id AND a.kind=t.kind AND a.version=t.version
                WHERE a.workflow_id=? AND a.kind=?
                """).params(id, step.name()).query((rs, row) ->
                new Artifact(Step.valueOf(rs.getString(1)), rs.getInt(2), rs.getString(3), rs.getString(4)))
                .optional().orElseThrow(() -> new IllegalStateException("Missing current " + step + " artifact"));
    }

    @Transactional
    void finish(Job job, String output, boolean wait) {
        lock(job.id());
        if (!current(job)) {
            clearInterrupted(job);
            return;
        }
        save(job.id(), job.step(), job.version(), output);
        db.sql("UPDATE task SET state=?,ended_at=now(),failure=NULL WHERE workflow_id=? AND kind=?")
                .params(wait ? State.WAITING.name() : State.DONE.name(), job.id(), job.step().name()).update();
        audit(job.id(), job.step(), job.version(), "engine", wait ? "HUMAN_INPUT_REQUIRED" : "TASK_COMPLETED",
                "Artifact " + Workspace.hash(output));
        if (job.step() == Step.SUMMARY) status(job.id(), Status.COMPLETED);
        if (job.step() == Step.RESTORE) {
            String previous = db.sql("""
                        SELECT detail FROM audit_event WHERE workflow_id=? AND event='RESTORE_REQUESTED'
                        ORDER BY id DESC LIMIT 1
                        """).param(job.id()).query(String.class).single();
            status(job.id(), Status.valueOf(previous));
            audit(job.id(), job.step(), job.version(), "engine", "ROLLBACK_VERIFIED", output);
        }
    }

    @Transactional
    void failure(Job job, String detail, boolean transientFailure, int retryLimit) {
        lock(job.id());
        if (!current(job)) {
            clearInterrupted(job);
            return;
        }
        if (transientFailure && job.attempt() <= retryLimit) {
            db.sql("""
                    UPDATE task SET state='PENDING',failure=?,ready_at=now()+?*interval '1 second',ended_at=now()
                    WHERE workflow_id=? AND kind=?
                    """).params(detail, job.attempt() * 2, job.id(), job.step().name()).update();
            audit(job.id(), job.step(), job.version(), "engine", "RETRY_SCHEDULED", detail);
            return;
        }
        db.sql("UPDATE task SET state='FAILED',failure=?,ended_at=now() WHERE workflow_id=? AND kind=?")
                .params(detail, job.id(), job.step().name()).update();
        audit(job.id(), job.step(), job.version(), "engine", "TASK_FAILED", detail);
        if (job.step() == Step.RESTORE) status(job.id(), Status.INTERVENTION);
        else stopLocked(job.id(), Status.FAILED);
    }

    private void clearInterrupted(Job job) {
        db.sql("""
                UPDATE task SET state='CANCELLED',ended_at=now()
                WHERE workflow_id=? AND kind=? AND version=? AND attempts=? AND state='RUNNING'
                """).params(job.id(), job.step().name(), job.version(), job.attempt()).update();
        audit(job.id(), job.step(), job.version(), "engine", "STALE_RESULT_DISCARDED", "Superseded or stopped");
    }

    @Transactional
    void clarify(UUID id, String text, String actor) {
        Workflow workflow = lock(id);
        if (workflow.status() != Status.ACTIVE) throw conflict("Workflow is not accepting clarification");
        requireOwner(workflow, actor);
        int version = waiting(id, Step.CLARIFY);
        db.sql("UPDATE workflow SET clarification=? WHERE id=?").params(text, id).update();
        // Preserve the original question at the preceding version.
        db.sql("UPDATE task SET version=version+1,state='DONE',ended_at=now() WHERE workflow_id=? AND kind='CLARIFY'")
                .param(id).update();
        save(id, Step.CLARIFY, version + 1, text);
        audit(id, Step.CLARIFY, version + 1, actor, "CLARIFICATION_RECEIVED", text);
    }

    @Transactional
    void decide(UUID id, Step gate, int version, String hash, String baseline, boolean approved,
                String reason, String reviewer) {
        Workflow workflow = lock(id);
        if (workflow.owner().equals(reviewer)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Author and reviewer must be different subjects");
        if (workflow.status() != Status.ACTIVE) throw conflict("Workflow is no longer active");
        if (gate != Step.CHANGE_REVIEW && gate != Step.RELEASE_REVIEW) throw conflict("Unknown approval gate");
        int currentVersion = waiting(id, gate);
        Artifact reviewed = artifact(id, gate);
        if (currentVersion != version || !reviewed.hash().equals(hash) ||
                !reviewed.content().startsWith("Baseline: " + baseline + "\n")) {
            throw conflict("Reviewed artifact or baseline changed");
        }
        db.sql("""
                INSERT INTO decision (workflow_id,kind,version,sha256,baseline,reviewer,approved,reason)
                VALUES (?,?,?,?,?,?,?,?)
                """).params(id, gate.name(), version, hash, baseline, reviewer, approved, reason).update();
        db.sql("UPDATE task SET state=?,ended_at=now() WHERE workflow_id=? AND kind=?")
                .params(approved ? State.DONE.name() : State.FAILED.name(), id, gate.name()).update();
        audit(id, gate, version, reviewer, approved ? "APPROVED" : "REJECTED", reason);
        if (!approved) stopLocked(id, Status.REJECTED);
    }

    private int waiting(UUID id, Step gate) {
        return db.sql("SELECT version FROM task WHERE workflow_id=? AND kind=? AND state='WAITING'")
                .params(id, gate.name()).query(Integer.class).optional().orElseThrow(() -> conflict("Gate is not waiting"));
    }

    @Transactional
    void revise(UUID id, Step changed, String text, String reason, String actor) {
        Workflow workflow = lock(id);
        if (workflow.status() != Status.ACTIVE) throw conflict("Workflow is not active");
        requireOwner(workflow, actor);
        if (changed != Step.ANALYZE && changed != Step.ARCHITECTURE && changed != Step.IMPACT) {
            throw conflict("Only requirement, architecture or impact may be revised");
        }
        if (changed != Step.ANALYZE && db.sql("""
                SELECT count(*) FROM task WHERE workflow_id=? AND kind=? AND state='DONE'
                """).params(id, changed.name()).query(Integer.class).single() != 1) {
            throw conflict("The artifact must have completed before revision");
        }
        if (changed == Step.ANALYZE) db.sql("UPDATE workflow SET requirement=?,clarification=NULL WHERE id=?")
                .params(text, id).update();
        for (Step step : descendants(WorkflowGraph.create(workflow.scenario()), changed)) {
            db.sql("""
                    UPDATE task SET version=version+1,attempts=0,state='PENDING',started_at=NULL,
                    ended_at=NULL,failure=NULL,ready_at=now() WHERE workflow_id=? AND kind=?
                    """).params(id, step.name()).update();
        }
        if (changed != Step.ANALYZE) {
            int version = db.sql("SELECT version FROM task WHERE workflow_id=? AND kind=?")
                    .params(id, changed.name()).query(Integer.class).single();
            save(id, changed, version, text);
            db.sql("UPDATE task SET state='DONE',ended_at=now() WHERE workflow_id=? AND kind=?")
                    .params(id, changed.name()).update();
        }
        audit(id, changed, null, actor, "REPLANNED", reason);
    }

    private void requireOwner(Workflow workflow, String actor) {
        if (!workflow.owner().equals(actor)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Only the submitter can clarify or revise requirements");
    }

    @Transactional
    void cancel(UUID id, String actor) {
        if (lock(id).status() != Status.ACTIVE) throw conflict("Workflow is not active");
        audit(id, null, null, actor, "CANCELLATION_REQUESTED", "Stop scheduling and restore baseline");
        stopLocked(id, Status.CANCELLED);
    }

    private void stopLocked(UUID id, Status terminal) {
        status(id, Status.STOPPING);
        db.sql("UPDATE task SET state='CANCELLED',ended_at=now() WHERE workflow_id=? AND state IN ('PENDING','WAITING')")
                .param(id).update();
        db.sql("INSERT INTO task (workflow_id,kind,ordinal) VALUES (?,'RESTORE',100)").param(id).update();
        audit(id, Step.RESTORE, 1, "engine", "RESTORE_REQUESTED", terminal.name());
    }

    @Transactional
    void recover() {
        for (UUID id : db.sql("SELECT id FROM workflow WHERE status IN ('ACTIVE','STOPPING')")
                .query(UUID.class).list()) {
            Workflow workflow = lock(id);
            int interrupted = db.sql("""
                    UPDATE task SET state=CASE WHEN kind='RESTORE' OR ?='ACTIVE' THEN 'PENDING' ELSE 'CANCELLED' END,
                    ready_at=now(),failure='Interrupted by process restart'
                    WHERE workflow_id=? AND state='RUNNING'
                    """).params(workflow.status().name(), id).update();
            if (interrupted > 0) audit(id, null, null, "engine", "RECOVERED",
                    interrupted + " interrupted tasks reconciled against immutable workspaces");
        }
    }

    private void status(UUID id, Status status) {
        db.sql("UPDATE workflow SET status=?,finished_at=CASE WHEN ?='STOPPING' THEN NULL ELSE now() END WHERE id=?")
                .params(status.name(), status.name(), id).update();
    }

    void audit(UUID id, Step step, Integer version, String actor, String event, String detail) {
        // JdbcClient positional lists cannot hold null.
        db.sql("""
                INSERT INTO audit_event(workflow_id,kind,version,actor,event,detail)
                VALUES (:id,:kind,:version,:actor,:event,:detail)
                """).param("id", id).param("kind", step == null ? null : step.name()).param("version", version)
                .param("actor", actor).param("event", event).param("detail", detail).update();
    }

    private void save(UUID id, Step step, int version, String content) {
        db.sql("INSERT INTO artifact(workflow_id,kind,version,sha256,content) VALUES (?,?,?,?,?)")
                .params(id, step.name(), version, Workspace.hash(content), content).update();
    }

    Map<String, Object> detail(UUID id) {
        return Map.of("workflow", workflow(id), "tasks", db.sql("""
                    SELECT t.*,a.sha256 FROM task t LEFT JOIN artifact a USING (workflow_id,kind,version)
                    WHERE t.workflow_id=? ORDER BY t.ordinal
                    """).param(id).query().listOfRows(),
                "dependencies", db.sql("SELECT task_kind,upstream_kind FROM dependency WHERE workflow_id=?")
                        .param(id).query().listOfRows(),
                "decisions", db.sql("SELECT * FROM decision WHERE workflow_id=? ORDER BY decided_at")
                        .param(id).query().listOfRows());
    }

    List<Map<String, Object>> audit(UUID id) {
        workflow(id);
        return db.sql("SELECT * FROM audit_event WHERE workflow_id=? ORDER BY id").param(id).query().listOfRows();
    }

    List<Map<String, Object>> list() {
        return db.sql("""
                SELECT id,scenario,mode,owner,requirement,status,created_at,finished_at FROM workflow
                ORDER BY created_at DESC LIMIT 100
                """).query().listOfRows();
    }

    List<Map<String, Object>> versions(UUID id, Step step) {
        workflow(id);
        return db.sql("SELECT version,sha256,content,created_at FROM artifact WHERE workflow_id=? AND kind=? ORDER BY version")
                .params(id, step.name()).query().listOfRows();
    }

    Map<String, Object> metrics() {
        return db.sql("""
                SELECT count(*) AS total,count(*) FILTER(WHERE status='COMPLETED') AS completed,
                    count(*) FILTER(WHERE status='FAILED') AS failed,
                    count(*) FILTER(WHERE status='ACTIVE') AS active,
                    count(*) FILTER(WHERE status='REJECTED') AS rejected,
                    count(*) FILTER(WHERE status='CANCELLED') AS cancelled,
                    round(100.0 * count(*) FILTER(WHERE status='COMPLETED') /
                      nullif(count(*) FILTER(WHERE status IN ('COMPLETED','FAILED','REJECTED','CANCELLED','INTERVENTION')),0),2)
                      AS success_percent,
                    avg(extract(epoch FROM finished_at-created_at)) AS mean_terminal_seconds,
                    (SELECT count(*) FROM audit_event WHERE event='RETRY_SCHEDULED') AS retries,
                    (SELECT count(*) FROM audit_event WHERE event='ROLLBACK_VERIFIED') AS rollbacks,
                    (SELECT count(*) FROM task WHERE state='WAITING' AND kind IN ('CHANGE_REVIEW','RELEASE_REVIEW')) AS approvals_waiting,
                    (SELECT avg(extract(epoch FROM restored.occurred_at-request.occurred_at))
                        FROM audit_event restored JOIN audit_event request USING(workflow_id)
                        WHERE restored.event='ROLLBACK_VERIFIED' AND request.event='RESTORE_REQUESTED') AS mean_recovery_seconds
                FROM workflow
                """).query().singleRow();
    }

    static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
