use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::PathBuf;

/// One current log and one previous generation. Keep draining the sidecar even if logging fails.
pub struct EngineLog {
    path: PathBuf,
    file: Option<File>,
    size: u64,
    limit: u64,
}

impl EngineLog {
    pub fn new(path: PathBuf) -> Self {
        Self {
            path,
            file: None,
            size: 0,
            limit: 4 * 1024 * 1024,
        }
    }

    pub fn line(&mut self, bytes: &[u8]) {
        if self.append(bytes).is_err() {
            // Reopen next time, including after a partial write or when the disk becomes available again.
            self.file = None;
        }
    }

    fn append(&mut self, bytes: &[u8]) -> io::Result<()> {
        let bytes = &bytes[..bytes.len().min(self.limit as usize - 1)];
        if self.file.is_none() {
            let file = OpenOptions::new()
                .create(true)
                .append(true)
                .open(&self.path)?;
            self.size = file.metadata()?.len();
            self.file = Some(file);
        }
        let length = bytes.len() as u64 + 1;
        if self.size > self.limit - length {
            self.file.take();
            fs::rename(&self.path, self.path.with_extension("previous.log"))?;
            self.file = Some(
                OpenOptions::new()
                    .create_new(true)
                    .write(true)
                    .open(&self.path)?,
            );
            self.size = 0;
        }
        if let Some(file) = &mut self.file {
            file.write_all(bytes)?;
            file.write_all(b"\n")?;
            self.size += length;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rotates_across_restarts_and_recovers_when_directory_appears() {
        let dir = std::env::temp_dir().join(format!(
            "pn-log-{}-{}",
            std::process::id(),
            getrandom::u64().unwrap()
        ));
        let path = dir.join("engine.log");
        let previous = dir.join("engine.previous.log");
        let mut log = EngineLog::new(path.clone());
        log.limit = 8;
        log.line(b"unavailable");
        fs::create_dir(&dir).unwrap();
        log.line(b"one");
        log.line(b"two");
        drop(log);
        let mut resumed = EngineLog::new(path.clone());
        resumed.limit = 8;
        resumed.line(b"three");
        assert_eq!(fs::read(&previous).unwrap(), b"one\ntwo\n");
        assert_eq!(fs::read(&path).unwrap(), b"three\n");
        resumed.line(b"123456789");
        drop(resumed);
        assert_eq!(fs::read(&previous).unwrap(), b"three\n");
        assert_eq!(fs::read(&path).unwrap(), b"1234567\n");
        fs::remove_file(previous).unwrap();
        fs::remove_file(path).unwrap();
        fs::remove_dir(dir).unwrap();
    }
}
