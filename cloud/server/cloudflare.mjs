import { prune } from "./events.mjs";
import { WorkerEntrypoint } from "cloudflare:workers";
import { privateIngestFetch, publicFetch } from "./worker.mjs";

export class IngestEntrypoint extends WorkerEntrypoint {
  async fetch(request) {
    return privateIngestFetch(request, this.env, this.ctx);
  }
}

export default {
  fetch: publicFetch,
  async scheduled(_,env) {
    const hours = Number(env.RETENTION_HOURS);
    if (!Number.isInteger(hours) || hours < 1 || hours > 720) throw Error("RETENTION_REQUIRED");
    await prune(env.DB,Date.now()-hours*3600000);
  }
};
