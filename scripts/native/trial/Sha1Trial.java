import java.security.MessageDigest;

/** How fast SHA-1 runs in this executable: the piece check of a download hashes every byte once. */
public class Sha1Trial {
  public static void main(String[] args) throws Exception {
    byte[] data = new byte[1 << 20];
    for (int i = 0; i < data.length; i++) {
      data[i] = (byte) (i * 31);
    }
    MessageDigest digest = MessageDigest.getInstance("SHA-1");
    for (int i = 0; i < 300; i++) { // warm up
      digest.update(data);
    }
    digest.digest();
    long best = Long.MAX_VALUE;
    for (int run = 0; run < 5; run++) {
      long start = System.nanoTime();
      for (int i = 0; i < 1000; i++) {
        digest.update(data);
      }
      digest.digest();
      best = Math.min(best, System.nanoTime() - start);
    }
    System.out.printf("SHA-1: %.0f MB/s%n", 1000.0 * data.length / 1e6 / (best / 1e9));
  }
}
