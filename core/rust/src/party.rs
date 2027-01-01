//! One monotonic, server-owned timeline. Presence changes never invalidate a seek.
pub const MAX_DURATION: u64 = 86_400_000;
pub const START_DELAY: u64 = 1500;

#[derive(Default)]
pub struct Timeline {
    pub revision: u64,
    pub generation: u64,
    pub duration: u64,
    pub position: u64,
    pub at: u64,
    pub playing: bool,
    pub buffering: bool,
    pub ended: bool,
}

impl Timeline {
    pub fn accepts(&self, duration: u64) -> bool {
        (1..=MAX_DURATION).contains(&duration)
            && (self.duration == 0 || self.duration.abs_diff(duration) <= 5000)
    }

    pub fn current(&self, now: u64) -> u64 {
        let elapsed = if self.playing {
            now.saturating_sub(self.at)
        } else {
            0
        };
        (self.position + elapsed).min(self.duration)
    }

    pub fn set(&mut self, position: u64, playing: bool, now: u64) {
        self.position = position.min(self.duration);
        self.at = now + if playing { START_DELAY } else { 0 };
        self.playing = playing;
        self.buffering = false;
        self.ended = false;
        self.revision += 1;
    }

    pub fn stall(&mut self, now: u64, position: Option<u64>) {
        if self.playing {
            self.set(position.unwrap_or_else(|| self.current(now)), false, now);
            self.buffering = true;
        }
    }

    pub fn recover(&mut self, now: u64) {
        if self.buffering {
            self.set(self.position, true, now);
        }
    }

    pub fn next(&mut self) {
        *self = Self {
            generation: self.generation + 1,
            revision: self.revision + 1,
            ..Self::default()
        };
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn scheduled_start_stall_and_manual_pause() {
        let mut t = Timeline {
            duration: 20_000,
            ..Default::default()
        };
        assert!(t.accepts(25_000));
        assert!(!t.accepts(14_999));
        assert!(!t.accepts(0));
        t.set(3000, true, 100);
        assert_eq!(t.current(1200), 3000);
        assert_eq!(t.current(2600), 4000);
        t.stall(2800, None);
        assert_eq!(t.current(5000), 4200);
        t.recover(5000);
        assert_eq!(t.current(7000), 4700);
        t.stall(7100, Some(4600));
        t.set(4500, false, 7200);
        t.recover(7300);
        assert!(!t.playing);
        let rev = t.revision;
        t.next();
        assert_eq!(
            (t.revision, t.generation, t.duration, t.position),
            (rev + 1, 1, 0, 0)
        );
    }
}
