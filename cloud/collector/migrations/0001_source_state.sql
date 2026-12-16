CREATE TABLE IF NOT EXISTS collector_state (
    source TEXT NOT NULL CHECK (source IN ('xiaocan','waimai')),
    area TEXT NOT NULL,
    not_before_ms INTEGER NOT NULL,
    paused INTEGER NOT NULL DEFAULT 0 CHECK (paused IN (0,1)),
    leased INTEGER NOT NULL DEFAULT 0 CHECK (leased IN (0,1)),
    PRIMARY KEY (source, area)
) STRICT;
