// Single-owner instance. Every read is authenticated by worker.mjs.
export async function page(url, db, fail, respond) {
  const q = url.searchParams;
  const area = q.get("area"), source = q.get("source"), after = q.get("after");
  if (!area || !/^[a-z0-9][a-z0-9_-]{0,63}$/.test(area) ||
      !["xiaocan","waimai","pair"].includes(source) ||
      [...q.keys()].length !== (after === null ? 2 : 3) ||
      (after !== null && (!/^(0|[1-9][0-9]{0,15})$/.test(after) || !Number.isSafeInteger(+after))))
    fail(400, "INVALID_SCOPE");
  const batch = [db.prepare(`SELECT floor, max(floor,coalesce((SELECT max(seq) FROM events
    WHERE area=?1 AND source=?2),0)) AS head FROM streams WHERE area=?1 AND source=?2`).bind(area,source)];
  batch.push(db.prepare(`SELECT source,observed_at AS observedAt,expires_at AS expiresAt,version
    FROM snapshots WHERE area=?1 AND (source=?2 OR ?2='pair') ORDER BY source`).bind(area,source));
  if (after === null) {
    batch.push(db.prepare(`SELECT item,name,active FROM evidence
      WHERE area=?1 AND source=?2 ORDER BY item`).bind(area,source));
  } else {
    batch.push(db.prepare(`SELECT e.seq,e.kind,e.item,e.observed,e.committed,e.expires,
      c.name, CASE WHEN c.active=1 AND c.expires>?4 AND e.expires>?4
      AND NOT EXISTS(SELECT 1 FROM events n WHERE n.area=e.area AND n.source=e.source
        AND n.item=e.item AND n.seq>e.seq) THEN 1 ELSE 0 END AS live
      FROM events e LEFT JOIN evidence c USING(area,source,item)
      WHERE e.area=?1 AND e.source=?2 AND e.seq>?3 ORDER BY e.seq LIMIT 51`)
      .bind(area,source,+after,Date.now()));
  }
  const [state,snapshots,items] = await db.batch(batch);
  if (![state,snapshots,items].every(x=>x.success)) fail(503,"STORE_UNAVAILABLE");
  const stream = state.results[0];
  if (!stream) fail(404,"BASELINE_MISSING");
  const {head,floor} = stream;
  const common = {area,source,head,snapshots:snapshots.results};
  if (after !== null && (+after < floor || +after > head)) fail(410,"CURSOR_GONE");
  if (snapshots.results.length !== (source==="pair" ? 2 : 1)) fail(410,"SNAPSHOT_EXPIRED");
  if (after === null) {
    if (snapshots.results.some(x=>x.expiresAt<=Date.now())) fail(410,"SNAPSHOT_EXPIRED");
    return respond(200,{...common,cursor:head,baseline:items.results,events:[],more:false});
  }
  const events = items.results.slice(0,50);
  return respond(200,{...common,events,cursor:events.at(-1)?.seq ?? +after,more:items.results.length>50});
}

// Advance each scope's own floor before pruning, including idle scopes.
export async function prune(db, cutoff) {
  await db.batch([
    db.prepare(`UPDATE streams SET floor=max(floor,coalesce((SELECT max(seq) FROM events
      WHERE area=streams.area AND source=streams.source AND committed<=?1),0))`).bind(cutoff),
    db.prepare("DELETE FROM events WHERE committed<=?1").bind(cutoff),
    db.prepare("DELETE FROM snapshots WHERE expires_at<=?1").bind(cutoff),
    db.prepare("DELETE FROM last_state WHERE seen<=?1 AND NOT EXISTS (SELECT 1 FROM current_cards c WHERE c.area=last_state.area AND (c.source=last_state.source OR last_state.source='pair') AND (c.item=last_state.item OR c.name=last_state.item))").bind(cutoff)
  ]);
}
