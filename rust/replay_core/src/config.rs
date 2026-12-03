/// Minimum supported replay duration in seconds.
pub const MIN_DURATION_SEC: i32 = 1;
/// Maximum supported replay duration in seconds (1 hour).
pub const MAX_DURATION_SEC: i32 = 3600;
/// Default hard memory ceiling for buffered video and audio frames (768 MiB).
/// Covers the highest UI preset (300s at 16 Mbps) while bounding runaway memory.
pub const DEFAULT_MAX_BUFFER_BYTES: usize = 768 * 1024 * 1024;

/// Replay recording configuration.
#[derive(Debug, Clone)]
pub struct Config {
    /// Maximum replay duration in microseconds.
    pub max_duration_us: i64,
    /// Keyframe interval hint in seconds (for informational purposes).
    pub keyframe_interval_sec: i32,
    /// Hard memory cap for buffered video and audio bytes.
    pub max_buffer_bytes: usize,
}

impl Config {
    /// Validate a replay duration in seconds.
    pub fn validate_duration_sec(duration_sec: i32) -> Result<i32, &'static str> {
        if duration_sec < MIN_DURATION_SEC {
            Err("duration_sec must be at least 1 second")
        } else if duration_sec > MAX_DURATION_SEC {
            Err("duration_sec exceeds maximum allowed duration (3600s)")
        } else {
            Ok(duration_sec)
        }
    }

    /// Create a validated configuration, returning an error if duration is out of range.
    pub fn try_new(max_duration_sec: i32) -> Result<Self, &'static str> {
        let valid_sec = Self::validate_duration_sec(max_duration_sec)?;
        Ok(Self {
            max_duration_us: valid_sec as i64 * 1_000_000,
            keyframe_interval_sec: 2,
            max_buffer_bytes: DEFAULT_MAX_BUFFER_BYTES,
        })
    }

    /// Create a validated configuration with an explicit byte budget.
    pub fn with_max_bytes(
        max_duration_sec: i32,
        max_buffer_bytes: usize,
    ) -> Result<Self, &'static str> {
        if max_buffer_bytes == 0 {
            return Err("max_buffer_bytes must be greater than zero");
        }
        let mut cfg = Self::try_new(max_duration_sec)?;
        cfg.max_buffer_bytes = max_buffer_bytes;
        Ok(cfg)
    }

    /// Create a configuration, clamping duration to the supported range.
    pub fn new(max_duration_sec: i32) -> Self {
        let clamped = max_duration_sec.clamp(MIN_DURATION_SEC, MAX_DURATION_SEC);
        Self {
            max_duration_us: clamped as i64 * 1_000_000,
            keyframe_interval_sec: 2,
            max_buffer_bytes: DEFAULT_MAX_BUFFER_BYTES,
        }
    }

    pub fn max_duration_ms(&self) -> i64 {
        self.max_duration_us / 1_000
    }

    /// Update the max duration after validation, leaving the config unchanged on error.
    pub fn try_update_duration(&mut self, max_duration_sec: i32) -> Result<(), &'static str> {
        let valid_sec = Self::validate_duration_sec(max_duration_sec)?;
        self.max_duration_us = valid_sec as i64 * 1_000_000;
        Ok(())
    }

    /// Update the max duration, clamping to the supported range.
    pub fn update_duration(&mut self, max_duration_sec: i32) {
        let clamped = max_duration_sec.clamp(MIN_DURATION_SEC, MAX_DURATION_SEC);
        self.max_duration_us = clamped as i64 * 1_000_000;
    }
}

impl Default for Config {
    fn default() -> Self {
        Self::new(60)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_default_config() {
        let cfg = Config::default();
        assert_eq!(cfg.max_duration_us, 60_000_000);
        assert_eq!(cfg.max_duration_ms(), 60_000);
        assert_eq!(cfg.max_buffer_bytes, DEFAULT_MAX_BUFFER_BYTES);
    }

    #[test]
    fn test_update_duration() {
        let mut cfg = Config::new(30);
        assert_eq!(cfg.max_duration_us, 30_000_000);
        cfg.update_duration(90);
        assert_eq!(cfg.max_duration_us, 90_000_000);
    }

    #[test]
    fn test_duration_validation_boundaries() {
        assert!(Config::try_new(0).is_err());
        assert!(Config::try_new(-10).is_err());
        assert!(Config::try_new(MAX_DURATION_SEC + 1).is_err());
        assert!(Config::try_new(MIN_DURATION_SEC).is_ok());
        assert!(Config::try_new(MAX_DURATION_SEC).is_ok());

        let mut cfg = Config::try_new(30).unwrap();
        assert!(cfg.try_update_duration(0).is_err());
        assert!(cfg.try_update_duration(-1).is_err());
        assert!(cfg.try_update_duration(MAX_DURATION_SEC + 1).is_err());
        assert_eq!(cfg.max_duration_us, 30_000_000);

        assert!(cfg.try_update_duration(MIN_DURATION_SEC).is_ok());
        assert_eq!(cfg.max_duration_us, 1_000_000);
        assert!(cfg.try_update_duration(MAX_DURATION_SEC).is_ok());
        assert_eq!(cfg.max_duration_us, MAX_DURATION_SEC as i64 * 1_000_000);
    }

    #[test]
    fn test_with_max_bytes_validation() {
        assert!(Config::with_max_bytes(60, 0).is_err());
        let cfg = Config::with_max_bytes(60, 1024).unwrap();
        assert_eq!(cfg.max_buffer_bytes, 1024);
    }
}
