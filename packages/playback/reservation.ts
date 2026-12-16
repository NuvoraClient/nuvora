import { api } from "../api/client.ts";
import type { Position } from "../sync/progress.ts";

type Stream = Position & { playbackId: number; url: string };

// A title switch unmounts the previous player. Finish its release before the next start.
let pending = Promise.resolve();
function enqueue<T>(operation: () => Promise<T>) {
  const result = pending.then(operation);
  pending = result.then(
    () => {},
    () => {},
  );
  return result;
}

export function reservation(media: number, failed: (error: unknown) => void) {
  let id: number | undefined;
  let generation = 0;
  let timer: ReturnType<typeof setTimeout>;
  const release = async (value: number) => {
    try {
      await api(`playback/${value}`, "DELETE", undefined, AbortSignal.timeout(5000));
    } catch {
      // The server expires abandoned players even if the device has gone offline.
    }
  };

  function stop() {
    generation++;
    clearTimeout(timer);
    const previous = id;
    id = undefined;
    if (previous !== undefined) void enqueue(() => release(previous));
  }

  function renew(value: number) {
    timer = setTimeout(async () => {
      try {
        await api(`playback/${value}`, "PUT", undefined, AbortSignal.timeout(10000));
        if (id === value) renew(value);
      } catch (e) {
        if (id === value) failed(e);
      }
    }, 10000);
  }

  function start() {
    const current = ++generation;
    return enqueue(async () => {
      if (current !== generation) return;
      const stream = await api<Stream>(
        `media/${media}/playback`,
        "POST",
        undefined,
        AbortSignal.timeout(15000),
      );
      if (current !== generation) {
        await release(stream.playbackId);
        return;
      }
      id = stream.playbackId;
      renew(id);
      return stream;
    });
  }

  return { start, stop, held: () => id !== undefined };
}
