package com.example.jtorrent.watchparty;

import java.util.List;
import java.util.Locale;

/**
 * The H.264 encoders the watch party tries, best first, for making a stream a browser can play from a file it cannot.
 *
 * <p>The FFmpeg that is bundled is built without any GPL part, so it has no libx264: it has the hardware encoders of the
 * system (NVENC, Quick Sync, AMF, VideoToolbox) and OpenH264 as the software fallback. Which of them works depends on the
 * machine (a graphics card, a driver), and a listed encoder can still fail to open, so the caller starts them in order
 * and takes the first that produces output. {@code libx264} comes last, for an FFmpeg of the user's own that has it.
 */
public final class FfmpegEncoders {

  private FfmpegEncoders() {
  }

  /** Four megabits a second is plenty for a 1080-line picture a room watches while it is made. */
  private static final String RATE = "4M";

  /**
   * The encoders to try on a system, in order; each entry is the arguments that choose the video encoder.
   *
   * @param osName the name of the operating system ({@code os.name})
   * @return the argument lists, never empty
   */
  public static List<List<String>> forSystem(String osName) {
    String os = osName == null ? "" : osName.toLowerCase(Locale.ROOT);
    List<String> nvenc = List.of("-c:v", "h264_nvenc", "-preset", "p1", "-tune", "ll", "-b:v", RATE);
    List<String> qsv = List.of("-c:v", "h264_qsv", "-preset", "veryfast", "-b:v", RATE);
    List<String> amf = List.of("-c:v", "h264_amf", "-usage", "ultralowlatency", "-b:v", RATE);
    List<String> videoToolbox = List.of("-c:v", "h264_videotoolbox", "-realtime", "1", "-b:v", RATE);
    List<String> openH264 = List.of("-c:v", "libopenh264", "-b:v", RATE, "-allow_skip_frames", "0");
    List<String> x264 = List.of("-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency");
    if (os.contains("mac") || os.contains("darwin")) {
      return List.of(videoToolbox, openH264, x264);
    }
    if (os.contains("win")) {
      return List.of(nvenc, qsv, amf, openH264, x264);
    }
    return List.of(nvenc, qsv, openH264, x264);
  }
}
