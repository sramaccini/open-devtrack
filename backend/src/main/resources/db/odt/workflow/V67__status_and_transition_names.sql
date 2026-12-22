-- The names of the statuses and transitions (ADR-38). The name of a status belongs to the project and the code, not to
-- the row of a workflow: the workflows of a project cannot disagree, and it outlives the status, so that the history can
-- still read it. The code of a transition belongs to one workflow, so its name is a column. Nothing is filled in: the
-- projects of today have no names, and show the built-in texts and the codes as before. The project is only an
-- identifier, as in the other tables of the module.

CREATE TABLE odt_workflow.status_name (
    project_id uuid        NOT NULL,
    code       varchar(50) NOT NULL CHECK (code ~ '^[a-z][a-z0-9_]{0,49}$'),
    name       varchar(60) NOT NULL CHECK (name <> ''),
    PRIMARY KEY (project_id, code)
);

ALTER TABLE odt_workflow.transition
    ADD COLUMN name varchar(60) CHECK (name <> '');
