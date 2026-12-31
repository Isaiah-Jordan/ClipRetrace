package ui;

import model.ClipboardEntry;
import model.ClipboardContent;
import model.SourceApp;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.PlainDocument;
import java.awt.*;
import java.awt.event.HierarchyEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

import static java.awt.event.InputEvent.META_DOWN_MASK;

/** Selection, filtering and the full preview share the original entry objects. */
final class HistoryPanel extends JPanel {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("MMM d, HH:mm");
    private final JTextField search = new JTextField();
    private final DefaultListModel<ClipboardEntry> model = new DefaultListModel<>();
    private final JList<ClipboardEntry> list = new JList<>(model);
    private final CardLayout cards = new CardLayout();
    private final JPanel results = new JPanel(cards);
    private final JLabel empty = new JLabel("", SwingConstants.CENTER);
    private final JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT);
    private final JPanel previewPanel = new JPanel(new BorderLayout(0, 6));
    private final CardLayout previewCards = new CardLayout();
    private final JPanel previewBody = new JPanel(previewCards);
    private final PictureView picture = new PictureView();
    private final JTextArea preview = new JTextArea();
    private final JLabel detail = new JLabel("Preview");
    private final JButton toggle = new JButton("Hide Preview");
    private final Timer debounce = new Timer(140, e -> filter());
    private final Runnable onSelection;
    private List<ClipboardEntry> entries = List.of();
    private ClipboardEntry displayed;
    private ClipboardEntry revealedEntry;
    private ClipboardContent revealedContent;
    private boolean showSource;
    private SwingWorker<List<ClipboardEntry>, Void> filtering;
    private record Preview(PlainDocument document, BufferedImage image) {}
    private SwingWorker<Preview, Void> loading;
    private double divider = 0.6;

    HistoryPanel(Runnable onSelection, Runnable copy, Runnable delete) {
        super(new BorderLayout(0, 10));
        this.onSelection = onSelection;
        search.setToolTipText("Search clipboard history (⌘F)");
        search.putClientProperty("JTextField.placeholderText", "Search text or type “image” for pictures");
        search.putClientProperty("JTextField.showClearButton", true);
        search.getAccessibleContext().setAccessibleName("Search clipboard history");
        debounce.setRepeats(false);
        search.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { searchChanged(); }
            @Override public void removeUpdate(DocumentEvent e) { searchChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { searchChanged(); }
        });
        search.addActionListener(e -> list.requestFocusInWindow());
        JPanel toolbar = new JPanel(new BorderLayout(8, 0));
        toolbar.add(search);
        toolbar.add(toggle, BorderLayout.EAST);
        toggle.addActionListener(e -> togglePreview());
        add(toolbar, BorderLayout.NORTH);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(42);
        list.setFixedCellWidth(1); // Fill the viewport without sizing every row on each insertion.
        list.setCellRenderer(new EntryRenderer());
        list.getAccessibleContext().setAccessibleName("Clipboard history");
        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) {
                updatePreview();
                onSelection.run();
            }
        });
        list.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int index = list.locationToIndex(e.getPoint());
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2 && index >= 0
                        && list.getCellBounds(index, index).contains(e.getPoint())) {
                    copy.run();
                }
            }
        });

        // A JList's default TransferHandler serializes the value via toString().
        // Use the original string or full image through the same action as the Copy button.
        list.setTransferHandler(new TransferHandler() {});
        KeyStroke commandC = KeyStroke.getKeyStroke(KeyEvent.VK_C, META_DOWN_MASK);
        list.registerKeyboardAction(e -> copy.run(), commandC, WHEN_FOCUSED);
        preview.registerKeyboardAction(e -> copy.run(), commandC, WHEN_FOCUSED);
        search.registerKeyboardAction(e -> {
            if (search.getSelectedText() != null) {
                search.copy();
            } else {
                copy.run();
            }
        }, commandC, WHEN_FOCUSED);
        list.registerKeyboardAction(e -> copy.run(), KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), WHEN_FOCUSED);
        for (int key : new int[] {KeyEvent.VK_BACK_SPACE, KeyEvent.VK_DELETE}) {
            list.registerKeyboardAction(e -> delete.run(), KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED);
        }

        results.add(new JScrollPane(list, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER), "list");
        results.add(empty, "empty");
        results.setMinimumSize(new Dimension(100, 84));
        preview.setEditable(false);
        // Text component menus, drag-and-drop and alternate copy shortcuts must not bypass authentication.
        preview.setTransferHandler(new TransferHandler() {});
        preview.setDragEnabled(false);
        preview.setTabSize(4);
        preview.setMargin(new Insets(10, 12, 10, 12));
        preview.getAccessibleContext().setAccessibleName("Full clipboard text");
        previewPanel.addHierarchyListener(e -> {
            if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                updatePreview();
            }
        });
        detail.putClientProperty("FlatLaf.styleClass", "small");
        previewPanel.setMinimumSize(new Dimension(100, 72));
        previewPanel.add(detail, BorderLayout.NORTH);
        previewBody.add(new JScrollPane(preview), "text");
        previewBody.add(picture, "image");
        JPanel concealed = new JPanel(new GridBagLayout());
        concealed.add(badge());
        previewBody.add(concealed, "concealed");
        previewPanel.add(previewBody);
        split.setTopComponent(results);
        split.setBottomComponent(previewPanel);
        split.setBorder(null);
        split.setResizeWeight(divider);
        split.setContinuousLayout(true);
        split.setDividerSize(10);
        add(split);
        SwingUtilities.invokeLater(() -> split.setDividerLocation(divider));
    }

    ClipboardEntry selected() {
        return list.getSelectedValue();
    }

    void selectEntry(long id) {
        for (int i = 0; i < model.size(); i++) {
            if (model.get(i).getId() == id) {
                list.setSelectedIndex(i);
                list.ensureIndexIsVisible(i);
                break;
            }
        }
    }

    void focusSearch() {
        search.requestFocusInWindow();
        search.selectAll();
    }

    void focusHistory() {
        if (model.isEmpty()) {
            focusSearch();
        } else {
            list.requestFocusInWindow();
        }
    }

    void setEntries(List<ClipboardEntry> entries, boolean showSource) {
        this.showSource = showSource;
        this.entries = entries;
        if (selected() != null && !entries.contains(selected()) && !search.getText().isEmpty()) {
            showEntries(List.of());
        }
        filter();
    }

    void clearDisplay() {
        conceal();
        displayed = null;
        resetPreview();
        search.setText("");
        setEntries(List.of(), false);
        list.setCellRenderer(new EntryRenderer());
    }

    boolean isRevealed() { return revealedEntry != null; }

    void reveal(ClipboardEntry entry, ClipboardContent content) {
        if (selected() != entry || !isShowing()) return;
        if (split.getBottomComponent() == null) togglePreview();
        revealedEntry = entry;
        revealedContent = content;
        displayed = null;
        updatePreview();
    }

    void conceal() {
        if (revealedEntry == null) return;
        revealedEntry = null;
        revealedContent = null;
        displayed = null;
        resetPreview();
        updatePreview();
    }

    private void searchChanged() {
        if (filtering != null) {
            filtering.cancel(true);
            filtering = null;
        }
        debounce.restart();
    }

    private void filter() {
        debounce.stop();
        if (filtering != null) {
            filtering.cancel(true);
            filtering = null;
        }
        String query = search.getText();
        if (query.isEmpty() || entries.isEmpty()) {
            showEntries(entries);
            return;
        }
        List<ClipboardEntry> snapshot = entries;
        filtering = new SwingWorker<>() {
            @Override protected List<ClipboardEntry> doInBackground() {
                Pattern text = Pattern.compile(query, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                List<ClipboardEntry> matches = new ArrayList<>();
                for (ClipboardEntry entry : snapshot) {
                    if (isCancelled()) {
                        break;
                    }
                    if (!entry.sensitive() && text.matcher(entry.getContent().label()).find()) {
                        matches.add(entry);
                    }
                }
                return matches;
            }

            @Override protected void done() {
                if (isCancelled() || filtering != this) {
                    return;
                }
                filtering = null;
                try {
                    showEntries(get());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failure) {
                    showEntries(List.of());
                    empty.setText("Search unavailable. Try a shorter query.");
                }
            }
        };
        filtering.execute();
    }

    private void showEntries(List<ClipboardEntry> visible) {
        ClipboardEntry selected = selected();
        int index = list.getSelectedIndex();
        list.setValueIsAdjusting(true);
        model.clear();
        model.addAll(visible);
        int keep = model.indexOf(selected);
        if (!visible.isEmpty()) {
            list.setSelectedIndex(keep >= 0 ? keep : Math.clamp(index, 0, visible.size() - 1));
            list.ensureIndexIsVisible(list.getSelectedIndex());
        }
        list.setValueIsAdjusting(false);
        empty.setText(entries.isEmpty() ? "Copy text or an image to start your history." : "No matching entries.");
        cards.show(results, visible.isEmpty() ? "empty" : "list");
        updatePreview();
        onSelection.run();
    }

    private void togglePreview() {
        if (split.getBottomComponent() != null) {
            divider = Math.clamp((double) split.getDividerLocation() /
                    Math.max(1, split.getHeight() - split.getDividerSize()), 0.1, 0.9);
            split.setBottomComponent(null);
            split.setDividerSize(0);
            toggle.setText("Show Preview");
        } else {
            SwingUtilities.updateComponentTreeUI(previewPanel);
            split.setBottomComponent(previewPanel);
            split.setDividerSize(10);
            split.setDividerLocation(divider);
            toggle.setText("Hide Preview");
        }
        updatePreview();
    }

    private void resetPreview() {
        if (loading != null) {
            loading.cancel(true);
            loading = null;
        }
        preview.setDocument(new PlainDocument());
        picture.setImage(null);
        previewCards.show(previewBody, "text");
        detail.setText("Preview");
    }

    private void updatePreview() {
        ClipboardEntry entry = previewPanel.isShowing() ? selected() : null;
        if (revealedEntry != null && entry != revealedEntry) {
            revealedEntry = null;
            revealedContent = null;
            onSelection.run();
        }
        if (displayed == entry) return;
        displayed = entry;
        resetPreview();
        if (entry == null) {
            return;
        }
        if (entry.sensitive() && revealedEntry != entry) {
            previewCards.show(previewBody, "concealed");
            return;
        }
        ClipboardContent content = entry.sensitive() ? revealedContent : entry.getContent();
        previewCards.show(previewBody, content.isImage() ? "image" : "text");
        detail.setText("Loading preview…");
        loading = new SwingWorker<>() {
            @Override protected Preview doInBackground() throws Exception {
                if (content.isImage()) {
                    return new Preview(null, content.decodeImage(1600));
                }
                PlainDocument document = new PlainDocument();
                document.putProperty(PlainDocument.tabSizeAttribute, 4);
                document.insertString(0, content.label(), null);
                return new Preview(document, null);
            }

            @Override protected void done() {
                if (isCancelled() || loading != this) {
                    return;
                }
                loading = null;
                try {
                    Preview result = get();
                    if (result.image() != null) {
                        picture.setImage(result.image());
                    } else {
                        preview.setDocument(result.document());
                        preview.setCaretPosition(0);
                    }
                    String title = entry.sensitive() ? "Revealed" : result.image() == null ? "Preview" : content.label();
                    detail.setText(title + "    " + entry.getTimestamp().format(
                            DateTimeFormatter.ofPattern("MMM d, yyyy  ·  HH:mm:ss")));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException failure) {
                    detail.setText("Preview unavailable");
                }
            }
        };
        loading.execute();
    }

    private static final class PictureView extends JPanel {
        private BufferedImage image;

        PictureView() {
            getAccessibleContext().setAccessibleName("Image preview");
        }

        void setImage(BufferedImage image) {
            this.image = image;
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (image == null) {
                return;
            }
            double scale = Math.min(1, Math.min(getWidth() / (double) image.getWidth(),
                    getHeight() / (double) image.getHeight()));
            int w = Math.max(1, (int) Math.round(image.getWidth() * scale));
            int h = Math.max(1, (int) Math.round(image.getHeight() * scale));
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, (getWidth() - w) / 2, (getHeight() - h) / 2, w, h, null);
            g.dispose();
        }
    }

    private static JLabel badge() {
        JLabel label = new JLabel("Sensitive entry", SwingConstants.CENTER);
        label.setOpaque(true);
        label.setBackground(new Color(0x394453));
        label.setForeground(Color.WHITE);
        Dimension size = new Dimension(152, 26);
        label.setPreferredSize(size);
        label.setMinimumSize(size);
        label.setMaximumSize(size);
        return label;
    }

    private final class EntryRenderer extends JPanel implements ListCellRenderer<ClipboardEntry> {
        private final JLabel time = new JLabel();
        private final JLabel text = new JLabel();
        private final JLabel source = new JLabel();
        private final JPanel hidden = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 8));

        EntryRenderer() {
            super(new BorderLayout(12, 0));
            setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
            time.setPreferredSize(new Dimension(100, 20));
            text.putClientProperty("html.disable", true);
            source.putClientProperty("html.disable", true);
            source.setPreferredSize(new Dimension(132, 24));
            hidden.add(badge());
            hidden.getAccessibleContext().setAccessibleName("Sensitive entry");
            add(time, BorderLayout.WEST);
            add(text);
            add(source, BorderLayout.EAST);
        }

        @Override public Component getListCellRendererComponent(JList<? extends ClipboardEntry> list,
                ClipboardEntry entry, int index, boolean selected, boolean focus) {
            setBackground(selected ? list.getSelectionBackground() : list.getBackground());
            if (entry.sensitive()) {
                hidden.setBackground(getBackground());
                return hidden;
            }
            SourceApp app = showSource ? entry.source() : null;
            source.setVisible(app != null);
            source.setText(app == null ? "" : app.name());
            source.setIcon(app == null || app.icon() == null ? null : new ImageIcon(app.icon()));
            source.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            text.setForeground(selected ? list.getSelectionForeground() : list.getForeground());
            time.setForeground(selected ? list.getSelectionForeground() : UIManager.getColor("Label.disabledForeground"));
            time.setFont(list.getFont().deriveFont(list.getFont().getSize2D() - 1));
            text.setFont(list.getFont());
            boolean today = entry.getTimestamp().toLocalDate().equals(LocalDate.now());
            time.setText(entry.getTimestamp().format(today ? TIME : DATE_TIME));
            BufferedImage thumbnail = entry.getContent().thumbnail();
            text.setIcon(thumbnail == null ? null : new ImageIcon(thumbnail));
            text.setIconTextGap(10);
            String content = entry.getContent().label();
            int end = Math.min(120, content.length());
            if (end < content.length() && Character.isHighSurrogate(content.charAt(end - 1))) {
                end--;
            }
            String snippet = content.substring(0, end).replace("\r\n", "\n")
                    .replace('\r', '\n').replace("\n", " ↵ ").replace("\t", " ⇥ ");
            text.setText(snippet + (end < content.length() ? "…" : ""));
            getAccessibleContext().setAccessibleName(time.getText() + " " + text.getText());
            return this;
        }
    }
}
