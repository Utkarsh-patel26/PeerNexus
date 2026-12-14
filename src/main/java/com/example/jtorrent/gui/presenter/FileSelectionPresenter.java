package com.example.jtorrent.gui.presenter;

import com.example.jtorrent.share.FileChoice;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

/** The list of files of a received share, with a tick for each file the user wants. */
public final class FileSelectionPresenter {

  /** One row of the list. */
  public record Row(int index, String path, String size, boolean selected) {
  }

  private final List<String> paths;
  private final List<Long> sizes;
  private final BitSet selected;

  /**
   * Show a torrent's files, all ticked.
   *
   * @param paths file paths in torrent order
   * @param sizes file sizes in bytes
   */
  public FileSelectionPresenter(List<String> paths, List<Long> sizes) {
    this.paths = List.copyOf(paths);
    this.sizes = List.copyOf(sizes);
    this.selected = new BitSet(paths.size());
    selectAll();
  }

  public List<Row> rows() {
    List<Row> rows = new ArrayList<>();
    for (int i = 0; i < paths.size(); i++) {
      rows.add(new Row(i, paths.get(i), FileChoice.size(sizes.get(i)), selected.get(i)));
    }
    return rows;
  }

  /**
   * Tick or untick one file.
   *
   * @param index index in torrent order
   * @param tick the new state
   */
  public void select(int index, boolean tick) {
    if (index >= 0 && index < paths.size()) {
      selected.set(index, tick);
    }
  }

  public void selectAll() {
    selected.set(0, paths.size());
  }

  public void selectNone() {
    selected.clear();
  }

  /**
   * One line about the choice, for example "2 of 3 files, 98.0 KB".
   *
   * @return the summary
   */
  public String summary() {
    long bytes = 0;
    for (int i = selected.nextSetBit(0); i >= 0; i = selected.nextSetBit(i + 1)) {
      bytes += sizes.get(i);
    }
    return selected.cardinality() + " of " + paths.size() + " files, " + FileChoice.size(bytes);
  }

  /**
   * Whether the choice can be confirmed (at least one file).
   *
   * @return true if something is ticked
   */
  public boolean canConfirm() {
    return !selected.isEmpty();
  }

  /**
   * The files to leave out.
   *
   * @return indexes of the files that are not ticked
   */
  public List<Integer> skipped() {
    List<Integer> skipped = new ArrayList<>();
    for (int i = 0; i < paths.size(); i++) {
      if (!selected.get(i)) {
        skipped.add(i);
      }
    }
    return skipped;
  }
}
