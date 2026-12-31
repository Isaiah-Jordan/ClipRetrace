package service;

import model.ClipboardContent;
import security.CapturePolicy;
import security.NativePrivacy;

import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.List;
import java.util.regex.Pattern;

/** Only accessed on the clipboard worker. Null means no supported clipboard data. */
public final class ClipboardService {
    private static final Pattern IMAGE_FILE = Pattern.compile("(?i)\\.(png|jpe?g|gif|bmp|tiff?)$");


    private Clipboard clipboard() {
        return Toolkit.getDefaultToolkit().getSystemClipboard();
    }

    public long changeCount() {
        long count = NativePrivacy.changeCount();
        if (count < 0) throw new SecurityException("Pasteboard unavailable");
        return count;
    }

    public ClipboardContent read(CapturePolicy source, long change) throws IOException, UnsupportedFlavorException {
        Clipboard clipboard = clipboard();
        // Finder supplies file objects. Never interpret ordinary copied paths or URLs as files.
        boolean hasFiles = clipboard.isDataFlavorAvailable(DataFlavor.javaFileListFlavor);
        if (hasFiles) {
            // An image representation for a file list may be synthesized by the system.
            if (!source.finder() || !source.stillAllowed() || change != changeCount()) return null;
            Object data = clipboard.getData(DataFlavor.javaFileListFlavor);
            if (data instanceof List<?> files && files.size() == 1 && files.getFirst() instanceof File file
                    && file.isAbsolute() && IMAGE_FILE.matcher(file.getName()).find()
                    && source.stillAllowed() && change == changeCount()
                    && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                if (Files.size(file.toPath()) > ClipboardContent.IMAGE_BUDGET) {
                    throw new ClipboardContent.TooLargeException();
                }
                if (!source.stillAllowed() || change != changeCount()) return null;
                return ClipboardContent.fromFile(file);
            }
            return null;
        }
        if (clipboard.isDataFlavorAvailable(DataFlavor.imageFlavor)) {
            Object data = clipboard.getData(DataFlavor.imageFlavor);
            if (data instanceof Image image) {
                return ClipboardContent.image(image);
            }
        }
        if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
            String text = NativePrivacy.readText(ClipboardContent.TEXT_LIMIT);
            return text == null ? null : new ClipboardContent(text);
        }
        return null;
    }

    public boolean write(ClipboardContent content, boolean sensitive, java.util.function.BooleanSupplier valid)
            throws IOException {
        if (!valid.getAsBoolean()) return false;
        // Publish eagerly. AWT's Clipboard otherwise retains its last Transferable while locked.
        if (!NativePrivacy.publish(content.isImage() ? null : content.label(), content.png(), sensitive)) {
            throw new IOException("Copy unavailable");
        }
        return true;
    }
}
