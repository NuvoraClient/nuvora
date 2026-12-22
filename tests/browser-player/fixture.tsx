// Built only in the temporary browser test directory. Keep real playback,
// progress and reservation coverage independent of the Dashboard.
import { useState } from "react";
import { createRoot } from "react-dom/client";
import type { Entry } from "../../core/media.ts";
import { api } from "../../packages/api/client.ts";
import { Player } from "../../packages/playback/player.tsx";

function Fixture() {
  const [entry, select] = useState<Entry>();
  const [favorite, saved] = useState(false);
  async function play(kind: string) {
    const { items } = await api<{ items: Entry[] }>("library?kind=" + kind);
    const [item] = items;
    if (!item || items.length !== 1) throw Error("Expected one " + kind + " fixture");
    select(item);
  }
  async function save() {
    if (!entry) return;
    await api("media/" + entry.id + "/favorite", "PUT", { favorite: true });
    const { items } = await api<{ items: Entry[] }>("library?kind=favorites");
    saved(items.some((item) => item.id === entry.id && item.favorite));
  }
  return (
    <>
      {["live", "vod", "continue"].map((kind) => (
        <button key={kind} type="button" onClick={() => void play(kind)}>
          {kind}
        </button>
      ))}
      <button type="button" onClick={() => void save()}>
        {favorite ? "Saved" : "Favorite"}
      </button>
      {entry && <Player key={entry.id} entry={entry} />}
    </>
  );
}

await api("me");
const root = document.getElementById("root");
if (root) createRoot(root).render(<Fixture />);
