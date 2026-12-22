// Positions use integer microseconds and fit exactly in the web adapter's Number.
const MAX_TIME: i64 = (1_i64 << 53) - 1;
pub const REJECTED: i64 = -1;
pub const NO_SEEK_TO_SEND: i64 = -2;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(i64)]
pub enum Transport {
    #[default]
    Idle = 0,
    Opening = 1,
    Ready = 2,
    Playing = 3,
    Paused = 4,
    Buffering = 5,
    Seeking = 6,
    Ended = 7,
    Failed = 8,
    Closed = 9,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Seek {
    InFlight { next: Option<i64> },
    // Some native decoders notify completion without a request identifier.
    // Wait for that notification before letting a new seek use the same decoder.
    Expired,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Command {
    Open,
    Close,
    Ready,
    Playing,
    Paused,
    Buffering,
    Clock,
    Ended,
    Failed,
    Seek,
    Seeked,
    SeekRejected,
    SeekTimedOut,
    State,
    Position,
}

impl Command {
    fn from_wire(code: u32) -> Option<Self> {
        Some(match code {
            1 => Self::Open,
            2 => Self::Close,
            3 => Self::Ready,
            4 => Self::Playing,
            5 => Self::Paused,
            6 => Self::Buffering,
            7 => Self::Clock,
            8 => Self::Ended,
            9 => Self::Failed,
            10 => Self::Seek,
            11 => Self::Seeked,
            12 => Self::SeekRejected,
            13 => Self::SeekTimedOut,
            14 => Self::State,
            15 => Self::Position,
            _ => return None,
        })
    }
}

#[derive(Default)]
pub struct Session {
    generation: u32,
    transport: Transport,
    duration: Option<i64>,
    position: i64,
    seek: Option<Seek>,
}

impl Session {
    pub fn open(&mut self) -> Option<u32> {
        let generation = self.generation.checked_add(1)?;
        *self = Self {
            generation,
            transport: Transport::Opening,
            ..Self::default()
        };
        Some(generation)
    }

    pub fn state(&self) -> Transport {
        if matches!(self.seek, Some(Seek::InFlight { .. })) {
            Transport::Seeking
        } else {
            self.transport
        }
    }

    pub fn position(&self) -> i64 {
        self.position
    }

    fn active(&self, generation: u32) -> bool {
        generation == self.generation
            && !matches!(self.transport, Transport::Idle | Transport::Closed)
    }

    fn loaded(&self) -> bool {
        matches!(
            self.transport,
            Transport::Ready
                | Transport::Playing
                | Transport::Paused
                | Transport::Buffering
                | Transport::Ended
        )
    }

    fn bounded(&self, value: i64) -> i64 {
        value.clamp(0, self.duration.unwrap_or(MAX_TIME))
    }

    /// ABI v1 operations. Acknowledgements are 0, state/position queries and
    /// seek dispatches return their value, and negative values are sentinels.
    pub fn command(&mut self, operation: u32, generation: u32, value: i64) -> i64 {
        let Some(operation) = Command::from_wire(operation) else {
            return REJECTED;
        };
        if operation == Command::Open {
            return self.open().map_or(REJECTED, i64::from);
        }
        if !self.active(generation) {
            return REJECTED;
        }
        match operation {
            Command::Close => {
                self.transport = Transport::Closed;
                self.seek = None;
                self.duration = None;
                self.position = 0;
            }
            Command::Ready
                if self.transport == Transport::Opening && (-1..=MAX_TIME).contains(&value) =>
            {
                self.duration = (value >= 0).then_some(value);
                self.transport = Transport::Ready;
            }
            Command::Playing if self.loaded() => self.transport = Transport::Playing,
            Command::Paused if self.loaded() && self.transport != Transport::Ended => {
                self.transport = Transport::Paused
            }
            Command::Buffering if self.loaded() && self.transport != Transport::Ended => {
                self.transport = Transport::Buffering
            }
            Command::Clock
                if self.loaded()
                    && !matches!(self.seek, Some(Seek::InFlight { .. }))
                    && value >= 0 =>
            {
                self.position = self.bounded(value);
            }
            Command::Ended if self.loaded() => {
                self.position = self.duration.unwrap_or(self.position);
                self.seek = self.seek.map(|_| Seek::Expired);
                self.transport = Transport::Ended;
            }
            Command::Failed => {
                self.seek = None;
                self.transport = Transport::Failed;
            }
            Command::Seek
                if self.loaded() && self.duration.is_some_and(|duration| duration > 0) =>
            {
                return self.request_seek(value);
            }
            Command::Seeked if self.loaded() => return self.complete_seek(value),
            Command::SeekRejected | Command::SeekTimedOut
                if matches!(self.seek, Some(Seek::InFlight { .. })) =>
            {
                self.seek = (operation == Command::SeekTimedOut).then_some(Seek::Expired);
                if value >= 0 {
                    self.position = self.bounded(value);
                }
            }
            Command::State => return self.state() as i64,
            Command::Position => return self.position(),
            _ => return REJECTED,
        }
        0
    }

    fn request_seek(&mut self, value: i64) -> i64 {
        let target = self.bounded(value);
        match self.seek {
            Some(Seek::Expired) => REJECTED,
            Some(Seek::InFlight { .. }) => {
                self.seek = Some(Seek::InFlight { next: Some(target) });
                NO_SEEK_TO_SEND
            }
            None => {
                if self.transport == Transport::Ended {
                    self.transport = Transport::Paused;
                }
                self.seek = Some(Seek::InFlight { next: None });
                target
            }
        }
    }

    fn complete_seek(&mut self, actual: i64) -> i64 {
        let Some(seek) = self.seek.take() else {
            return REJECTED;
        };
        if actual >= 0 && self.transport != Transport::Ended {
            self.position = self.bounded(actual);
        }
        if let Seek::InFlight { next: Some(target) } = seek {
            self.seek = Some(Seek::InFlight { next: None });
            target
        } else {
            NO_SEEK_TO_SEND
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn coalesces_latest_seek_and_keeps_pause() {
        let mut session = Session::default();
        let generation = session.open().unwrap();
        let mut command = |op, value| session.command(op, generation, value);
        assert_eq!(command(10, 0), REJECTED);
        assert_eq!(command(3, 5_000_000), 0);
        assert_eq!(command(4, 0), 0);
        assert_eq!(command(10, 950_000), 950_000);
        assert_eq!(command(10, 1_500_000), NO_SEEK_TO_SEND);
        assert_eq!(command(10, i64::MAX), NO_SEEK_TO_SEND);
        assert_eq!(command(5, 0), 0);
        assert_eq!(command(14, 0), Transport::Seeking as i64);
        assert_eq!(command(7, 1_000_000), REJECTED);
        assert_eq!(command(11, 900_000), 5_000_000);
        assert_eq!(command(11, 5_001_000), NO_SEEK_TO_SEND);
        assert_eq!(command(15, 0), 5_000_000);
        assert_eq!(command(14, 0), Transport::Paused as i64);
    }

    #[test]
    fn rejects_events_after_replacement_close_and_failure() {
        let mut session = Session::default();
        let first = session.open().unwrap();
        assert_eq!(session.command(3, first, 100), 0);
        assert_eq!(session.command(10, first, 40), 40);
        let second = session.open().unwrap();
        assert_eq!(session.command(11, first, 40), REJECTED);
        assert_eq!(session.command(3, second, -2), REJECTED);
        assert_eq!(session.command(3, second, -1), 0);
        assert_eq!(session.command(10, second, 40), REJECTED);
        assert_eq!(session.command(9, second, 0), 0);
        assert_eq!(session.command(4, second, 0), REJECTED);
        assert_eq!(session.command(2, second, 0), 0);
        assert_eq!(session.command(8, second, 1), REJECTED);
        assert_eq!(session.state(), Transport::Closed);
    }

    #[test]
    fn timed_out_seek_cannot_consume_the_next_request() {
        let mut session = Session::default();
        let generation = session.open().unwrap();
        let mut command = |op, value| session.command(op, generation, value);
        assert_eq!(command(3, 100), 0);
        assert_eq!(command(10, 25), 25);
        assert_eq!(command(10, 90), NO_SEEK_TO_SEND);
        assert_eq!(command(13, 4), 0);
        assert_eq!(command(14, 0), Transport::Ready as i64);
        assert_eq!(command(10, 50), REJECTED);
        assert_eq!(command(11, 24), NO_SEEK_TO_SEND);
        assert_eq!(command(15, 0), 24);
        assert_eq!(command(10, 50), 50);
    }

    #[test]
    fn event_sequences_keep_timestamps_bounded() {
        let mut seed = 0xa03c3871u32;
        let mut session = Session::default();
        let mut generation = session.open().unwrap();
        for _ in 0..16_384 {
            seed = seed.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            let op = (seed >> 16) % 18;
            if op == 1 {
                generation = session.open().unwrap();
            } else {
                let event_generation = if seed & 1 == 1 {
                    generation
                } else {
                    generation - 1
                };
                let value = i64::from(seed as i32);
                let result = session.command(op, event_generation, value);
                if event_generation != generation {
                    assert_eq!(result, REJECTED);
                }
            }
            assert!((0..=session.duration.unwrap_or(MAX_TIME)).contains(&session.position()));
        }
    }
}
