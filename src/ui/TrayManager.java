package ui;

import java.awt.AWTException;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;

public final class TrayManager implements AutoCloseable {
    private TrayIcon icon;
    private MenuItem openItem;
    private MenuItem monitoring;

    public boolean install(Runnable open, Runnable toggle, Runnable settings, Runnable quit) {
        try {
            if (!SystemTray.isSupported()) {
                return false;
            }
            PopupMenu menu = new PopupMenu();
            openItem = item("Open ClipRetrace", open);
            menu.add(openItem);
            monitoring = item("Pause Monitoring", toggle);
            menu.add(monitoring);
            menu.add(item("Settings…", settings));
            menu.addSeparator();
            menu.add(item("Quit ClipRetrace", quit));

            var image = new BaseMultiResolutionImage(drawIcon(1), drawIcon(2));
            icon = new TrayIcon(image, "ClipRetrace", menu);
            icon.setImageAutoSize(true);
            icon.addActionListener(e -> open.run());
            SystemTray.getSystemTray().add(icon);
            return true;
        } catch (AWTException | RuntimeException failure) {
            icon = null;
            return false;
        }
    }

    public void setShortcut(String shortcut) {
        if (icon != null) {
            openItem.setLabel(shortcut == null ? "Open ClipRetrace" : "Open ClipRetrace     " + shortcut);
        }
    }

    public void setMonitoring(boolean active) {
        if (icon != null) {
            monitoring.setLabel(active ? "Pause Monitoring" : "Resume Monitoring");
            icon.setToolTip(active ? "ClipRetrace" : "ClipRetrace · Paused");
        }
    }

    private static MenuItem item(String text, Runnable action) {
        MenuItem item = new MenuItem(text);
        item.addActionListener(e -> action.run());
        return item;
    }

    // Monochrome template image. macOS supplies the appropriate menu bar tint.
    private static BufferedImage drawIcon(int scale) {
        BufferedImage image = new BufferedImage(18 * scale, 18 * scale, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setBackground(new Color(0, 0, 0, 0));
        g.scale(scale, scale);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(1.55f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawRoundRect(3, 3, 12, 13, 3, 3);
        g.clearRect(6, 1, 6, 3);
        g.drawRoundRect(6, 1, 6, 4, 3, 3);
        g.drawLine(6, 9, 12, 9);
        g.drawLine(6, 12, 10, 12);
        g.dispose();
        return image;
    }

    @Override
    public void close() {
        if (icon != null) {
            SystemTray.getSystemTray().remove(icon);
            icon = null;
        }
    }
}
