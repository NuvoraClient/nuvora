import { useEffect, useRef, useState } from "react";
import type { Entry } from "../../core/media.ts";
import { api, message } from "../api/client.ts";
import { progressQueue } from "../sync/progress.ts";
import { reservation } from "./reservation.ts";

export function Player({ entry }: { entry: Entry }) {
  const ref = useRef<HTMLVideoElement>(null);
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const [attempt, retry] = useState(0);
  // biome-ignore lint/correctness/useExhaustiveDependencies: reopen must reload even if the media ID is unchanged.
  useEffect(() => {
    const video = ref.current;
    if (!video) return;
    let active = true;
    let destroy = () => {};
    let last = 0;
    let ready = false;
    let save: ReturnType<typeof progressQueue> | undefined;
    const slot = reservation(entry.id, (e) => fail(message(e)));
    let resuming = false;
    function fail(reason: string) {
      if (!active || !video) return;
      finish();
      setLoading(false);
      setError(reason);
    }
    const failed = () => fail("Playback failed. Check stream access and browser codec support.");
    setError("");
    setLoading(true);
    function play(v: HTMLVideoElement) {
      void v.play().catch(() => {
        // Autoplay may require a gesture. Release until the user presses Play.
        if (active && v.paused) slot.stop();
      });
    }
    async function load(v: HTMLVideoElement) {
      const state = await slot.start();
      if (!active || !state) return;

      if (entry.kind === "vod" || entry.kind === "episode") {
        save = progressQueue(
          state,
          (next) => api(`media/${entry.id}/progress`, "PUT", next),
          (e) => {
            if (active) setError(message(e));
          },
        );
      }
      v.onerror = failed;
      v.onloadedmetadata = () => {
        if (!active) return;
        if (save && state.seconds > 0 && state.seconds < v.duration) v.currentTime = state.seconds;
        ready = true;
        last = v.currentTime;
        setLoading(false);
        play(v);
      };
      v.ontimeupdate = () => {
        if (ready && Math.abs(v.currentTime - last) >= 5) {
          last = v.currentTime;
          void save?.(last);
        }
      };
      v.onpause = () => {
        if (!slot.held() || !v.paused) return;
        if (ready && !v.ended) void save?.(v.currentTime);
        slot.stop();
      };
      v.onended = () => {
        ready = false;
        slot.stop();
        void save?.(0);
      };
      v.onplay = () => {
        if (slot.held()) {
          ready = true;
          return;
        }
        // Native controls may request replay of an already buffered source.
        v.pause();
        if (resuming) return;
        resuming = true;
        setLoading(true);
        slot
          .start()
          .then((next) => {
            if (!active || !next) return;
            resuming = false;
            setLoading(false);
            play(v);
          })
          .catch((e) => fail(message(e)));
      };
      if (/\.m3u8($|[?#])/i.test(state.url) && !v.canPlayType("application/vnd.apple.mpegurl")) {
        const { default: Hls } = await import("hls.js");
        if (!active) return;
        if (!Hls.isSupported()) {
          failed();
          return;
        }
        const hls = new Hls();
        destroy = () => hls.destroy();
        hls.on(Hls.Events.ERROR, (_, data) => {
          if (data.fatal) failed();
        });
        hls.loadSource(state.url);
        hls.attachMedia(v);
      } else v.src = state.url;
    }
    void load(video).catch((e) => fail(message(e)));
    const flush = () => {
      if (ready && !video.ended && slot.held()) void save?.(video.currentTime);
      slot.stop();
    };
    const hide = () => {
      video.pause();
      flush();
    };
    window.addEventListener("pagehide", hide);
    function finish() {
      if (!active || !video) return;
      active = false;
      flush();
      window.removeEventListener("pagehide", hide);

      video.onloadedmetadata =
        video.onpause =
        video.ontimeupdate =
        video.onerror =
        video.onended =
        video.onplay =
          null;
      destroy();
      video.removeAttribute("src");
      video.load();
    }
    return finish;
  }, [entry.id, entry.kind, attempt]);
  return (
    <section className="screen">
      {/* biome-ignore lint/a11y/useMediaCaption: Remote media supplies its own caption tracks. */}
      <video controls playsInline aria-label={entry.title} ref={ref} />
      {loading && <p role="status">Opening stream…</p>}
      {error && (
        <p role="alert">
          {error}{" "}
          <button type="button" onClick={() => retry(attempt + 1)}>
            Reopen
          </button>
        </p>
      )}
      <h2>{entry.title}</h2>
      <p>{entry.group || entry.kind}</p>
    </section>
  );
}
