CREATE TABLE snapshots (
  area TEXT NOT NULL CHECK (
    length(area) BETWEEN 1 AND 64
    AND area GLOB '[a-z0-9]*'
    AND area NOT GLOB '*[^a-z0-9_-]*'
  ),
  source TEXT NOT NULL CHECK (source IN ('xiaocan', 'waimai')),
  observed_at INTEGER NOT NULL CHECK (observed_at > 0),
  expires_at INTEGER NOT NULL CHECK (
    expires_at > observed_at AND expires_at - observed_at <= 86400000
  ),
  version TEXT NOT NULL CHECK (length(version) = 64 AND version NOT GLOB '*[^a-f0-9]*'),
  cards_json TEXT NOT NULL CHECK (
    length(CAST(cards_json AS BLOB)) <= 131072
    AND json_valid(cards_json)
    AND json_type(cards_json) = 'array'
    AND json_array_length(cards_json) <= 500
  ),
  PRIMARY KEY (area, source)
) STRICT, WITHOUT ROWID;
