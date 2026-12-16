// Stands in for the native daemon (`peernexus`, built by scripts/native/build.sh) so that the shell can be built and
// tried without GraalVM: it runs `java -jar $PEERNEXUS_JAR <the arguments it was given>` and passes the exit code on.
// Not shipped. A real build puts the native executable at src-tauri/binaries/peernexus-<target triple>[.exe] instead.
use std::process::Command;

fn main() {
    let jar = std::env::var("PEERNEXUS_JAR").unwrap_or_else(|_| "target-cli/peernexus.jar".to_string());
    let status = Command::new("java")
        .arg("-jar")
        .arg(jar)
        .args(std::env::args().skip(1))
        .status()
        .expect("java starts");
    std::process::exit(status.code().unwrap_or(1));
}
