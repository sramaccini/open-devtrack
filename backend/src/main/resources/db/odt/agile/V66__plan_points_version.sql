-- The version of the story points: raised only when the points change, so that a reorder of the backlog or a move
-- to a sprint, which write the same row, never refuse a save of the points made on a copy read before them.

ALTER TABLE odt_agile.issue_plan
    ADD COLUMN points_version bigint NOT NULL DEFAULT 0;
