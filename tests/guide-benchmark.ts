import assert from "node:assert/strict";
import { measure } from "./benchmark-postgres.ts";
import { benchmarkServer } from "./benchmark-server.ts";

const { app, db, session, upload } = await benchmarkServer();
const count = 4000;
async function* channels() {
  for (let n = 0; n < count; n += 100) {
    let text = "";
    for (let i = n; i < n + 100; i++) {
      text += `#EXTINF:-1 tvg-id="${i}" group-title="Demo" catchup="xc" catchup-days="3",Channel ${i}\nhttps://media.invalid/live/demo/fixture/${i}.ts\n`;
    }
    yield Buffer.from(text);
  }
}
try {
  const stats = await upload(channels());
  assert.equal(stats.processed, count);
  const start = Math.floor(Date.now() / 1000) - 3600;
  const artwork = "https://images.invalid/programme.png?token=fixture";
  async function* illustrated() {
    for (let n = 0; n < count; n++)
      yield Buffer.from(
        `${JSON.stringify({
          channel: String(n),
          start,
          stop: start + 1800,
          title: "Show 0",
          description: "Demo",
          artwork,
        })}\n`,
      );
    yield Buffer.from(`{"end":${count}}\n`);
  }
  const [source] = await db.query<{ id: number; revision: number }>(
    "SELECT id,revision FROM playlists WHERE quick",
  );
  assert.ok(source);
  const saved = await upload(
    illustrated(),
    `playlists/${source.id}/guide?revision=${source.revision}`,
  );
  assert.equal(saved.processed, count);
  await db.query(`INSERT INTO programmes(playlist,channel,starts,ends,title,description)
    SELECT playlist,provider,${start}+1800*n,${start}+1800*(n+1),'Show '||n,'Demo'
    FROM playlist_items CROSS JOIN generate_series(1,503) AS n`);
  await db.query("ANALYZE programmes");
  await db.query(`INSERT INTO channel_logos(media,revision,pixels)
    SELECT id,1,repeat('A',32768) FROM media WHERE id<=1024`);
  const temp = async () => {
    if (process.env.NUVORA_QUERY_STATS !== "1") return 0;
    const [row] = await db.query<{ blocks: string }>(
      "SELECT sum(temp_blks_written) AS blocks FROM pg_stat_statements WHERE dbid=(SELECT oid FROM pg_database WHERE datname=current_database())",
    );
    return Number(row?.blocks);
  };
  if (process.env.NUVORA_QUERY_STATS === "1")
    await db.query("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
  const initialTemp = await temp();
  const samples: number[] = [];
  let bytes = 0;
  for (let i = 0; i < 50; i++) {
    const after = (i * 127) % (count - 12);
    const before = performance.now();
    const result = await app.inject({
      url: `/api/guide?ordered=true&start=${start + 1800 * ((i * 73) % 499)}&after=${after}`,
      headers: { cookie: `nuvora=${session}` },
    });
    samples.push(performance.now() - before);
    assert.equal(result.statusCode, 200);
    const page = result.json();
    if (i === 0) {
      assert.equal(page.items[0].guide[0].hasArtwork, true);
      assert.equal(page.items[0].guide[0].archiveDays, 3);
      assert.doesNotMatch(result.body, /images\.invalid|fixture/);
    }
    assert.equal(page.next, after + 12);
    if (after > 0) assert.equal(page.previous, Math.max(0, after - 12));
    assert.equal(page.items.length, 12);
    for (const channel of page.items) {
      assert.equal(channel.guide.length, 6);
      assert.equal(channel.logoVersion, channel.id <= 1024 ? 1 : undefined);
      assert.equal(channel.pixels, undefined);
    }
    bytes = Math.max(bytes, result.rawPayload.length);
  }
  samples.sort((a, b) => a - b);

  const guideTemp = await temp();
  const sync = async (path: string) => {
    const result = await app.inject({
      url: "/api/sync/" + path,
      headers: { cookie: "nuvora=" + session },
    });
    assert.equal(result.statusCode, 200);
    return result.json();
  };
  const snapshot = await sync("snapshot");
  await measure("idle sync", () =>
    sync(`changes?epoch=${snapshot.epoch}&after=${snapshot.cursor}`),
  );
  if (process.env.NUVORA_QUERY_STATS === "1")
    console.log({
      guideTempBlocks: guideTemp - initialTemp,
      syncTempBlocks: (await temp()) - guideTemp,
    });

  const art: number[] = [];
  for (let i = 0; i < 50; i++) {
    const media = 1 + ((i * 127) % count);
    const before = performance.now();
    const response = await app.inject({
      url: `/api/guide/artwork?media=${media}&start=${start}`,
      headers: { cookie: `nuvora=${session}` },
    });
    art.push(performance.now() - before);
    assert.equal(response.statusCode, 200);
    assert.equal(response.json().url, artwork);
  }
  art.sort((a, b) => a - b);

  const replay: number[] = [];
  const headers = { cookie: `nuvora=${session}`, "x-nuvora": "1" };
  for (let i = 0; i < 50; i++) {
    const media = 1 + ((i * 127) % count);
    const before = performance.now();
    const response = await app.inject({
      method: "POST",
      url: `/api/media/${media}/replay`,
      headers,
      payload: { start, stop: start + 1800, title: "Show 0" },
    });
    replay.push(performance.now() - before);
    assert.equal(response.statusCode, 201);
    const release = await app.inject({
      method: "DELETE",
      url: `/api/playback/${response.json().playbackId}`,
      headers,
    });
    assert.equal(release.statusCode, 204);
  }
  replay.sort((a, b) => a - b);

  const info: number[] = [];
  for (let i = 0; i < 50; i++) {
    const media = 1 + ((i * 127) % count);
    const slot = (i * 73) % 503;
    const before = performance.now();
    const response = await app.inject({
      url: `/api/guide/channel?media=${media}&start=${start + 1800 * slot + 900}&group=Demo`,
      headers: { cookie: `nuvora=${session}` },
    });
    info.push(performance.now() - before);
    assert.equal(response.statusCode, 200);
    const { items } = response.json();
    assert.equal(items.length, 1);
    assert.equal(items[0].id, media);
    assert.deepEqual(
      items[0].guide.map((item: { title: string }) => item.title),
      [`Show ${slot}`, `Show ${slot + 1}`],
    );
  }
  info.sort((a, b) => a - b);

  const logoStart = performance.now();
  const logos = await app.inject({
    method: "POST",
    url: "/api/channel-logos",
    headers: { cookie: `nuvora=${session}`, "x-nuvora": "1" },
    payload: { ids: Array.from({ length: 50 }, (_, i) => i + 1) },
  });
  const logoMs = performance.now() - logoStart;
  assert.equal(logos.statusCode, 200);
  assert.equal(logos.json().items.length, 50);
  assert.ok(logos.rawPayload.length < 2 * 1024 * 1024);
  const saveLogo = (id: number, revision: number, pixels: string | null) =>
    app.inject({
      method: "PUT",
      url: `/api/media/${id}/logo`,
      headers: { cookie: `nuvora=${session}`, "x-nuvora": "1" },
      payload: { revision, pixels },
    });
  const image = "A".repeat(32768);
  assert.equal((await saveLogo(1025, 0, image)).statusCode, 422);
  assert.equal((await saveLogo(1, 1, image)).statusCode, 204);
  assert.equal((await saveLogo(1, 2, null)).statusCode, 204);
  assert.equal((await saveLogo(1025, 0, image)).statusCode, 204);
  const search: number[] = [];
  for (let n = 0; n < 10; n++) {
    const slot = 450 + n;
    const before = performance.now();
    const response = await app.inject({
      url: `/api/guide/search?q=Show%20${slot}&group=Demo`,
      headers: { cookie: `nuvora=${session}` },
    });
    search.push(performance.now() - before);
    assert.equal(response.statusCode, 200);
    const result = response.json();
    assert.equal(result.more, true);
    assert.equal(result.items.length, 50);
    assert.equal(result.items[49].start, start + slot * 1800);
    assert.equal(result.items[49].id, 50);
  }
  search.sort((a, b) => a - b);
  const firstStart = performance.now();
  const firstPage = await app.inject({
    url: "/api/guide/search?q=Show",
    headers: { cookie: `nuvora=${session}` },
  });
  const firstPageMs = performance.now() - firstStart;
  assert.equal(firstPage.statusCode, 200);
  assert.equal(firstPage.json().items[49].id, 50);
  assert.equal(firstPage.json().items[49].start, start);
  assert.equal(firstPage.json().more, true);
  const broadStart = performance.now();
  const broad = await app.inject({
    url: `/api/guide/search?q=Show&afterStart=${start}&afterChannel=50`,
    headers: { cookie: `nuvora=${session}` },
  });
  const broadMs = performance.now() - broadStart;
  assert.equal(broad.statusCode, 200);
  assert.equal(broad.json().items[0].id, 51);
  assert.equal(broad.json().items[49].id, 100);
  assert.equal(broad.json().more, true);
  // Exclude alternating channels before both forward and reverse paging.
  await db.query(`INSERT INTO hidden_channels(owner,media,name)
    SELECT owner,id,title FROM media WHERE id%2=1`);
  const filteredStart = performance.now();
  const filtered = await app.inject({
    url: `/api/guide?ordered=true&start=${start}&after=100`,
    headers: { cookie: `nuvora=${session}` },
  });
  const filteredMs = performance.now() - filteredStart;
  assert.equal(filtered.statusCode, 200);
  assert.equal(filtered.json().previous, 76);
  assert.equal(filtered.json().next, 124);
  assert.deepEqual(
    filtered.json().items.map((item: { id: number }) => item.id),
    Array.from({ length: 12 }, (_, i) => 102 + i * 2),
  );
  // The tied-time shortcut and its cross-time fallback must respect hidden channels.
  const boundaryMs: number[] = [];
  for (const cursor of [50, count - 2, count]) {
    const boundaryStart = performance.now();
    const next = await app.inject({
      url: `/api/guide/search?q=Show&group=Demo&afterStart=${start}&afterChannel=${cursor}`,
      headers: { cookie: `nuvora=${session}` },
    });
    boundaryMs.push(performance.now() - boundaryStart);
    assert.equal(next.statusCode, 200);
    assert.deepEqual(
      next.json().items.map((item: { id: number; start: number }) => [item.id, item.start]),
      Array.from({ length: 50 }, (_, i) => {
        const channel = cursor + 2 * (i + 1);
        return channel > count ? [channel - count, start + 1800] : [channel, start];
      }),
    );
    assert.equal(next.json().more, true);
  }
  const get = async (url: string) => {
    const response = await app.inject({ url, headers });
    assert.equal(response.statusCode, 200);
    return response.json();
  };
  const filteredPath = `/api/guide?ordered=true&start=${start}&group=Demo&after=3200`;
  await measure("filtered guide with inline counts", async () => {
    const page = await get(filteredPath + "&totals=true");
    assert.equal(page.total, 2000);
    assert.equal(page.preceding, 1600);
  });
  await measure("filtered grid", async () => {
    const page = await get(filteredPath);
    assert.equal(page.items[0].id, 3202);
    assert.equal(page.total, undefined);
  });
  await measure("filtered counts", async () => {
    assert.deepEqual(await get("/api/guide/counts?anchor=3202&position=3202&group=Demo"), {
      total: 2000,
      preceding: 1600,
    });
  });
  await measure("deep programme pages", async (i) => {
    const clock = start + 1800 * (440 + i);
    const result = await get(
      `/api/guide/search?q=Show&group=Demo&afterStart=${clock}&afterChannel=3998`,
    );
    assert.equal(result.items[0].id, 4000);
    assert.equal(result.items[1].id, 2);
    assert.equal(result.items[1].start, clock + 1800);
  });
  await measure(
    "concurrent exact counts",
    async () => {
      assert.deepEqual(await get("/api/guide/counts?anchor=3202&position=3202&group=Demo"), {
        total: 2000,
        preceding: 1600,
      });
    },
    16,
    48,
  );
  await db.query(
    `UPDATE programmes SET title='Occasional' WHERE starts>=${start}+1800*480 AND channel::int IN (1,3,5,7,9,11)`,
  );
  const clock = start + 1800 * 480;
  const nearStart = performance.now();
  const page = await get(
    `/api/guide/search?q=Occasional&group=Demo&afterStart=${clock}&afterChannel=2`,
  );
  assert.deepEqual(
    page.items.map((item: { id: number; start: number }) => [item.id, item.start]),
    Array.from({ length: 50 }, (_, i) => [
      2 + 2 * ((i + 1) % 6),
      clock + 1800 * Math.floor((i + 1) / 6),
    ]),
  );
  const sparseStart = performance.now();
  const sparse = await get(
    `/api/guide/search?q=Occasional&group=Demo&afterStart=${start}&afterChannel=2`,
  );
  assert.equal(sparse.items[0].start, clock);
  const nearMs = sparseStart - nearStart;
  const sparseMs = performance.now() - sparseStart;
  console.log({ nearMs, sparseMs });
  assert.ok(Math.max(nearMs, sparseMs) < 3000);
  const moveStart = performance.now();
  const move = await app.inject({
    method: "PUT",
    url: "/api/guide/order",
    headers: { cookie: `nuvora=${session}`, "x-nuvora": "1" },
    payload: { source: { id: count, position: count }, target: { id: 2, position: 2 } },
  });
  const moveMs = performance.now() - moveStart;
  assert.equal(move.statusCode, 204);
  const seekStart = performance.now();
  const seek = await app.inject({
    url: `/api/guide?ordered=true&anchor=${count}&start=${start}`,
    headers: { cookie: `nuvora=${session}` },
  });
  const seekMs = performance.now() - seekStart;
  assert.equal(seek.statusCode, 200);
  assert.equal(seek.json().items[0].id, count);
  assert.equal(seek.json().items[0].channelPosition, 2);
  assert.equal(seek.json().items[1].id, 2);
  assert.equal(seek.json().next, 23);
  await db.query("INSERT INTO hidden_channels(owner,name) VALUES(1,'Demo')");
  const hiddenStart = performance.now();
  const none = await app.inject({
    url: "/api/guide/search?q=Show%20450",
    headers: { cookie: `nuvora=${session}` },
  });
  const hiddenSearchMs = performance.now() - hiddenStart;
  assert.equal(none.statusCode, 200);
  assert.deepEqual(none.json().items, []);
  console.log({
    logoMs,
    logoBytes: logos.rawPayload.length,
    moveMs,
    seekMs,
    filteredMs,
    hiddenSearchMs,
    channels: count,
    programmes: count * 504,
    replayMedianMs: replay[24],
    replayP95Ms: replay[47],
    artworkMedianMs: art[24],
    artworkP95Ms: art[47],
    infoMedianMs: info[24],
    infoP95Ms: info[47],
    medianMs: samples[24],
    p95Ms: samples[47],
    maxBytes: bytes,
    searchMedianMs: search[4],
    searchMaxMs: search[9],
    firstPageMs,
    broadMs,
    boundaryMs,
  });
} finally {
  await app.close();
}
