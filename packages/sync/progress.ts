export interface Position {
  seconds: number;
  revision: number;
}

// Collapse frequent time updates while a previous write is still being acknowledged.
export function progressQueue(
  initial: Position,
  write: (next: Position) => Promise<Position>,
  fail: (e: unknown) => void,
) {
  let saved = initial;
  let busy = false;
  let pending: number | undefined;
  let stopped = false;
  return async (seconds: number) => {
    if (stopped || !Number.isFinite(seconds) || seconds < 0) return;
    pending = seconds;
    if (busy) return;
    busy = true;
    try {
      while (pending !== undefined) {
        const next: number = pending;
        pending = undefined;
        if (next !== saved.seconds)
          saved = await write({ seconds: next, revision: saved.revision });
      }
    } catch (e) {
      stopped = true;
      fail(e);
    } finally {
      busy = false;
    }
  };
}
