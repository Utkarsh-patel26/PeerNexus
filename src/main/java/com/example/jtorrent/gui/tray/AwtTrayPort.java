package com.example.jtorrent.gui.tray;

import com.example.jtorrent.logging.Logger;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/** The real tray of the desktop, through {@link java.awt.SystemTray}. */
public final class AwtTrayPort implements TrayPort {

  private static final Logger logger = Logger.getLogger(AwtTrayPort.class);

  private TrayIcon trayIcon;

  /**
   * Whether this desktop has a tray at all.
   *
   * @return true if a tray icon can be shown
   */
  public static boolean isAvailable() {
    return SystemTray.isSupported();
  }

  @Override
  public synchronized boolean install(Consumer<Command> onCommand, Runnable onActivate) {
    if (!SystemTray.isSupported()) {
      return false;
    }
    try {
      PopupMenu menu = new PopupMenu();
      for (Command command : Command.values()) {
        if (command == Command.ADD_TORRENT || command == Command.EXIT) {
          menu.addSeparator();
        }
        MenuItem item = new MenuItem(command.label());
        item.addActionListener(e -> onCommand.accept(command));
        menu.add(item);
      }
      trayIcon = new TrayIcon(image(Icon.IDLE), "PeerNexus", menu);
      trayIcon.setImageAutoSize(true);
      trayIcon.addActionListener(e -> onActivate.run());
      SystemTray.getSystemTray().add(trayIcon);
      return true;
    } catch (Exception e) {
      logger.error("Could not add the tray icon: %s", e.getMessage());
      trayIcon = null;
      return false;
    }
  }

  @Override
  public synchronized void update(String tooltip, Icon icon) {
    if (trayIcon != null) {
      trayIcon.setToolTip(tooltip);
      trayIcon.setImage(image(icon));
    }
  }

  @Override
  public synchronized void notify(String title, String message) {
    if (trayIcon != null) {
      trayIcon.displayMessage(title, message, TrayIcon.MessageType.INFO);
    }
  }

  @Override
  public synchronized void remove() {
    if (trayIcon != null) {
      SystemTray.getSystemTray().remove(trayIcon);
      trayIcon = null;
    }
  }

  private static Image image(Icon icon) {
    int size = 16;
    BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = image.createGraphics();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setColor(switch (icon) {
      case DOWNLOADING -> new Color(0, 200, 83);
      case SEEDING -> new Color(33, 150, 243);
      case IDLE -> new Color(158, 158, 158);
    });
    g.fillOval(0, 0, size - 1, size - 1);
    g.setColor(new Color(0, 0, 0, 100));
    g.drawOval(0, 0, size - 1, size - 1);
    g.dispose();
    return image;
  }
}
