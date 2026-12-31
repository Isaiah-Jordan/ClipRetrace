package ui;

import util.GlobalShortcut;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;

/** One screen of instructions that can be reopened without interrupting monitoring. */
final class QuickGuide extends JDialog {
    QuickGuide(JFrame parent, boolean shortcutAvailable) {
        super(parent, "ClipRetrace Quick Guide", true);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBorder(BorderFactory.createEmptyBorder(20, 24, 16, 24));
        JLabel title = new JLabel("Copy something. Find it again.");
        title.putClientProperty("FlatLaf.styleClass", "h1");
        title.setAlignmentX(LEFT_ALIGNMENT);
        body.add(title);
        body.add(Box.createVerticalStrut(18));
        step(body, "1   Copy text or a picture", "⌘C",
                "Use Copy Image in another app. Finder file access is optional.<br>"
                + "For a screenshot, press ⌃⇧⌘4 and drag to select an area.");
        step(body, "2   Open your history", GlobalShortcut.KEYS, shortcutAvailable
                ? "Press Control + Command + V from any app while ClipRetrace<br>"
                  + "is running. Closing the window keeps monitoring active."
                : "The global shortcut is unavailable. Use the menu bar or Dock.<br>"
                  + "If another app uses Control + Command + V, quit it and reopen ClipRetrace.");
        step(body, "3   Find and preview an entry", "⌘F",
                "Search for words or type <b>image</b> to find pictures. Select a row<br>"
                + "to preview it. Drag the divider to resize the preview.");
        step(body, "4   Use it again", "⌘C   →   ⌘V",
                "Double-click an entry or press ⌘C to copy the full text or image.<br>"
                + "Switch back to your other app with ⌘Tab and paste with ⌘V.");

        JPanel bottom = new JPanel(new BorderLayout(20, 0));
        bottom.setAlignmentX(LEFT_ALIGNMENT);
        JLabel privacy = new JLabel("<html>Mark as Sensitive hides an entry. Use Reveal to view it briefly.<br>"
                + "Open Settings (⌘,) → Privacy &amp; Security for app exclusions,<br>"
                + "image checks, authentication and encrypted saving options.</html>");
        privacy.putClientProperty("FlatLaf.styleClass", "small");
        bottom.add(privacy);
        JButton done = new JButton("Got It");
        bottom.add(done, BorderLayout.EAST);
        body.add(bottom);
        body.add(Box.createVerticalStrut(14));
        JLabel credit = new JLabel("Copyright © 2026 Isaiah Jordan (@Isaiah-Jordan)  ·  Apache License, Version 2.0");
        credit.putClientProperty("FlatLaf.styleClass", "small");
        credit.setForeground(UIManager.getColor("Label.disabledForeground"));
        credit.setAlignmentX(LEFT_ALIGNMENT);
        body.add(credit);
        setContentPane(body);
        getRootPane().setDefaultButton(done);
        done.addActionListener(e -> dispose());
        getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        pack();
        setResizable(false);
        setLocationRelativeTo(parent);
    }

    private static void step(JPanel body, String heading, String keys, String description) {
        JPanel section = new JPanel(new BorderLayout(16, 5));
        section.setAlignmentX(LEFT_ALIGNMENT);
        JLabel label = new JLabel(heading);
        label.putClientProperty("FlatLaf.styleClass", "h3");
        section.add(label);
        JLabel shortcut = new JLabel(keys);
        shortcut.setFont(shortcut.getFont().deriveFont(Font.BOLD));
        section.add(shortcut, BorderLayout.EAST);
        section.add(new JLabel("<html>" + description + "</html>"), BorderLayout.SOUTH);
        body.add(section);
        body.add(Box.createVerticalStrut(17));
    }
}
