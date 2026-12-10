package com.example.jtorrent.gui.tray;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** A tray that records what is done to it and lets a test click its menu. */
public final class FakeTray implements TrayPort {

    public boolean installable = true;
    public boolean installed;
    public boolean removed;
    public String tooltip = "";
    public Icon icon;
    public final List<String> notifications = new ArrayList<>();
    private Consumer<Command> onCommand;
    private Runnable onActivate;

    @Override
    public boolean install(Consumer<Command> onCommand, Runnable onActivate) {
        if (!installable) {
            return false;
        }
        this.onCommand = onCommand;
        this.onActivate = onActivate;
        installed = true;
        return true;
    }

    @Override
    public void update(String tooltip, Icon icon) {
        this.tooltip = tooltip;
        this.icon = icon;
    }

    @Override
    public void notify(String title, String message) {
        notifications.add(title + ": " + message);
    }

    @Override
    public void remove() {
        removed = true;
    }

    public void choose(Command command) {
        onCommand.accept(command);
    }

    public void doubleClick() {
        onActivate.run();
    }
}
