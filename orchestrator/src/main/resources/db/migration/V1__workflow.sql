CREATE TABLE workflow (
    id uuid PRIMARY KEY,
    scenario varchar(20) NOT NULL,
    mode varchar(20) NOT NULL,
    owner text NOT NULL,
    requirement text NOT NULL,
    clarification text,
    inject_failure boolean NOT NULL,
    status varchar(24) NOT NULL DEFAULT 'ACTIVE',
    created_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz
);
CREATE TABLE task (
    workflow_id uuid REFERENCES workflow NOT NULL,
    kind varchar(24) NOT NULL,
    ordinal integer NOT NULL,
    state varchar(24) NOT NULL DEFAULT 'PENDING',
    version integer NOT NULL DEFAULT 1,
    attempts integer NOT NULL DEFAULT 0,
    ready_at timestamptz NOT NULL DEFAULT now(),
    started_at timestamptz,
    ended_at timestamptz,
    failure text,
    PRIMARY KEY (workflow_id, kind)
);
CREATE TABLE dependency (
    workflow_id uuid NOT NULL,
    task_kind varchar(24) NOT NULL,
    upstream_kind varchar(24) NOT NULL,
    PRIMARY KEY (workflow_id, task_kind, upstream_kind),
    FOREIGN KEY (workflow_id, task_kind) REFERENCES task,
    FOREIGN KEY (workflow_id, upstream_kind) REFERENCES task
);
CREATE TABLE artifact (
    workflow_id uuid NOT NULL,
    kind varchar(24) NOT NULL,
    version integer NOT NULL,
    sha256 char(64) NOT NULL,
    content text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (workflow_id, kind, version),
    FOREIGN KEY (workflow_id, kind) REFERENCES task
);
CREATE TABLE decision (
    workflow_id uuid NOT NULL,
    kind varchar(24) NOT NULL,
    version integer NOT NULL,
    sha256 char(64) NOT NULL,
    baseline text NOT NULL,
    reviewer text NOT NULL,
    approved boolean NOT NULL,
    reason text NOT NULL,
    decided_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (workflow_id, kind, version),
    FOREIGN KEY (workflow_id, kind) REFERENCES task
);
CREATE TABLE audit_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    workflow_id uuid REFERENCES workflow NOT NULL,
    kind varchar(24),
    version integer,
    actor text NOT NULL,
    event varchar(32) NOT NULL,
    detail text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX task_ready ON task (state, ready_at);
CREATE INDEX workflow_audit ON audit_event (workflow_id, id);
