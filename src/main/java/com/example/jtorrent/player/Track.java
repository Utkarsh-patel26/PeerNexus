package com.example.jtorrent.player;

/**
 * An audio or subtitle track of the file being played.
 *
 * @param id the number to select it with
 * @param title the title the file gives it, or an empty text
 * @param language the language code the file gives it, or an empty text
 * @param codec the codec, or an empty text
 * @param selected whether it is the track in use
 * @param external whether it came from a separate file (a subtitle file added from outside the video)
 */
public record Track(int id, String title, String language, String codec, boolean selected, boolean external) {

  /**
   * A text for a menu: the title or language and the codec.
   *
   * @return for example {@code "English (eac3)"}
   */
  public String label() {
    String name = !title.isEmpty() ? title : !language.isEmpty() ? language : "Track " + id;
    if (!title.isEmpty() && !language.isEmpty()) {
      name = title + " [" + language + "]";
    }
    return codec.isEmpty() ? name : name + " (" + codec + ")";
  }
}
