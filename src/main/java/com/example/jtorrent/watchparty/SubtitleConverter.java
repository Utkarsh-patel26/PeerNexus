package com.example.jtorrent.watchparty;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Makes WebVTT, which a browser shows over a video, from a SubRip (.srt) file or a WebVTT file. */
public final class SubtitleConverter {

  private static final Pattern TIMES = Pattern.compile(
      "^\\s*(\\d{1,2}:\\d{2}:\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}:\\d{2}:\\d{2})[,.](\\d{1,3})(.*)$");
  private static final Pattern TAG = Pattern.compile("</?(i|b|u)>", Pattern.CASE_INSENSITIVE);

  private SubtitleConverter() {
  }

  /**
   * Convert subtitles to WebVTT.
   *
   * @param bytes the file: UTF-8 (with or without a byte order mark), or else Latin-1
   * @return WebVTT text; a file without a single cue gives a header only
   */
  public static String toVtt(byte[] bytes) {
    String text = decode(bytes).replace("\r\n", "\n").replace('\r', '\n');
    if (text.startsWith("WEBVTT")) {
      return text;
    }
    StringBuilder out = new StringBuilder("WEBVTT\n\n");
    boolean inCue = false;
    for (String line : text.split("\n", -1)) {
      Matcher times = TIMES.matcher(line);
      if (times.matches()) {
        out.append(times.group(1)).append('.').append(pad(times.group(2))).append(" --> ").append(times.group(3))
            .append('.').append(pad(times.group(4))).append('\n');
        inCue = true;
      } else if (line.isBlank()) {
        if (inCue) {
          out.append('\n');
        }
        inCue = false;
      } else if (inCue) {
        out.append(safe(line)).append('\n');
      } // else a cue number or text outside a cue, which a browser does not need
    }
    if (inCue) {
      out.append('\n');
    }
    return out.toString();
  }

  /** Text may carry the three simple tags of SubRip; everything else that looks like markup is shown as text. */
  private static String safe(String line) {
    String escaped = line.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    Matcher tags = Pattern.compile("&lt;(/?)(i|b|u)&gt;", Pattern.CASE_INSENSITIVE).matcher(escaped);
    String restored = tags.replaceAll("<$1$2>");
    return restored.replace("-->", "--&gt;");
  }

  private static String pad(String milliseconds) {
    return (milliseconds + "00").substring(0, 3);
  }

  private static String decode(byte[] bytes) {
    try {
      String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
      return text.startsWith("﻿") ? text.substring(1) : text;
    } catch (CharacterCodingException e) {
      return new String(bytes, StandardCharsets.ISO_8859_1);
    }
  }
}
