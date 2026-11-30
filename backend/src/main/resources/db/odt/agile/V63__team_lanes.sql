-- The lanes of a board may follow the team of the issues (ADR-31).
ALTER TABLE odt_agile.board DROP CONSTRAINT board_lane_check;
ALTER TABLE odt_agile.board ADD CONSTRAINT board_lane_check
    CHECK (lane IN ('none', 'assignee', 'priority', 'type', 'team'));
