import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/**
 * Read one JFR per loopback.py trial. Use zero thresholds on FileRead, FileWrite, SocketRead
 * and SocketWrite for byte counts. File events cover payload.bin only. Print no hostnames or paths.
 * Example: java scripts/bench/TransferProfile.java trial.jfr
 */
public class TransferProfile {
    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("Expected one flight recording");
        }
        Map<String, Long> totals = new TreeMap<>();
        try (var recording = new RecordingFile(Path.of(args[0]))) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                String name = event.getEventType().getName();
                switch (name) {
                    case "jdk.FileRead", "jdk.FileWrite" -> {
                        String file = event.getString("path");
                        if (file == null || !Path.of(file).getFileName().toString().equals("payload.bin")) {
                            continue;
                        }
                        transfer(totals, event, name);
                    }
                    case "jdk.SocketRead", "jdk.SocketWrite" -> transfer(totals, event, name);
                    case "jdk.ObjectAllocationSample" -> {
                        totals.merge("weightedAllocationBytes", event.getLong("weight"), Long::sum);
                        String type = event.getClass("objectClass").getName();
                        if (type.equals("java.lang.Long") || type.equals("java.lang.Integer")) {
                            totals.merge("weightedBoxedKeyBytes", event.getLong("weight"), Long::sum);
                        }
                    }
                    case "jdk.GarbageCollection", "jdk.DataLoss" -> totals.merge(name, 1L, Long::sum);
                    default -> { }
                }
            }
        }
        totals.forEach((key, value) -> System.out.println(key + "," + value));
    }

    private static void transfer(Map<String, Long> totals, RecordedEvent event, String name) {
        long bytes = event.getLong(name.endsWith("Read") ? "bytesRead" : "bytesWritten");
        totals.merge(name + ".events", 1L, Long::sum);
        totals.merge(name + ".bytes", bytes, Long::sum);
    }
}
