-- A snapshot and all its transitions commit in the same SQLite statement.
CREATE TABLE streams (
 area TEXT NOT NULL, source TEXT NOT NULL, floor INTEGER NOT NULL DEFAULT 0,
 PRIMARY KEY(area,source)
) STRICT;
CREATE TABLE last_state (
 area TEXT NOT NULL, source TEXT NOT NULL, item TEXT NOT NULL,
 active INTEGER, name TEXT NOT NULL, seen INTEGER NOT NULL,
 PRIMARY KEY(area,source,item)
) STRICT;
CREATE TABLE events (
 seq INTEGER PRIMARY KEY AUTOINCREMENT,
 area TEXT NOT NULL, source TEXT NOT NULL, item TEXT NOT NULL,
 kind TEXT NOT NULL, observed INTEGER NOT NULL, expires INTEGER NOT NULL,
 committed INTEGER NOT NULL DEFAULT (unixepoch()*1000)
) STRICT;
CREATE INDEX event_page ON events(area,source,seq);
CREATE INDEX event_item ON events(area,source,item,seq);
CREATE VIEW current_cards AS
 SELECT s.area,s.source,s.observed_at AS observed,s.expires_at AS expires,
  j.value->>'id' AS item,j.value->>'name' AS name,j.value->>'active' AS active,
  j.value->>'platform' AS platform
 FROM snapshots s,json_each(s.cards_json) j;
CREATE VIEW evidence AS
 WITH per_shop AS (
  SELECT area,source,name,observed,expires,
   CASE WHEN max(active)=1 THEN 1 WHEN count(active)=count(*) THEN 0 END AS available
  FROM current_cards WHERE platform='meituan' AND name NOT IN ('未知店铺','null')
   AND name NOT LIKE '%…' AND name NOT LIKE '%...'
  GROUP BY area,source,name
 )
 SELECT area,source,item,name,active,observed,expires FROM current_cards
 UNION ALL
 SELECT x.area,'pair',x.name,x.name,
  CASE WHEN x.available=1 AND w.available=1 THEN 1
       WHEN x.available=0 OR w.available=0 THEN 0 END,
  max(x.observed,w.observed),min(x.expires,w.expires)
 FROM per_shop x JOIN per_shop w ON x.area=w.area AND x.name=w.name
 WHERE x.source='xiaocan' AND w.source='waimai'
 AND min(x.expires,w.expires)>max(x.observed,w.observed,unixepoch()*1000);
CREATE TABLE accepted(area TEXT,source TEXT,observed INTEGER);
CREATE TRIGGER process_observation AFTER INSERT ON accepted BEGIN
 INSERT INTO events(area,source,item,kind,observed,expires)
 SELECT e.area,e.source,e.item,CASE WHEN l.active=0 THEN 'restock' ELSE 'new' END,
        e.observed,e.expires
 FROM evidence e JOIN streams s USING(area,source)
 LEFT JOIN last_state l USING(area,source,item)
 WHERE e.area=NEW.area AND e.source IN (NEW.source,'pair') AND e.active=1
 AND (l.active=0 OR l.item IS NULL)
 AND NOT (e.source='pair' AND l.item IS NULL AND EXISTS (
   SELECT 1 FROM current_cards c JOIN last_state old
   ON c.area=old.area AND c.source=old.source AND c.item=old.item
   WHERE c.area=e.area AND c.name=e.name AND old.name<>c.name
 ));
 INSERT INTO last_state(area,source,item,name,active,seen)
 SELECT area,source,item,name,active,observed FROM evidence
 WHERE area=NEW.area AND source IN (NEW.source,'pair')
 ON CONFLICT(area,source,item) DO UPDATE SET
   active=coalesce(excluded.active,last_state.active),name=excluded.name,seen=excluded.seen;
 INSERT INTO streams(area,source) VALUES(NEW.area,NEW.source) ON CONFLICT DO NOTHING;
 INSERT INTO streams(area,source) SELECT NEW.area,'pair'
 WHERE (SELECT count(*) FROM snapshots WHERE area=NEW.area
 AND expires_at>max(NEW.observed,unixepoch()*1000))=2 ON CONFLICT DO NOTHING;
 DELETE FROM accepted WHERE rowid=NEW.rowid;
END;
CREATE TRIGGER snapshot_created AFTER INSERT ON snapshots BEGIN
 INSERT INTO accepted VALUES(NEW.area,NEW.source,NEW.observed_at);
END;
CREATE TRIGGER snapshot_changed AFTER UPDATE ON snapshots BEGIN
 INSERT INTO accepted VALUES(NEW.area,NEW.source,NEW.observed_at);
END;
-- Existing private snapshots form a silent baseline.
INSERT INTO last_state SELECT area,source,item,active,name,observed FROM evidence;
INSERT INTO streams(area,source) SELECT area,source FROM snapshots;
INSERT INTO streams(area,source) SELECT area,'pair' FROM snapshots
 WHERE expires_at>unixepoch()*1000 GROUP BY area HAVING count(*)=2;
