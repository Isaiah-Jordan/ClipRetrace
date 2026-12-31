package model;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.MultiResolutionImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;

/** A verbatim string or a lossless picture. Keep only a small thumbnail decoded between uses. */
public final class ClipboardContent {
    public static final int IMAGE_BUDGET = 128 * 1024 * 1024;
    public static final int TEXT_LIMIT = 1024 * 1024;
    public static final int TEXT_BUDGET = 16 * TEXT_LIMIT;
    public static final class TextTooLargeException extends IOException {
        public TextTooLargeException(String message) { super(message); }
    }
    private static final long MAX_PIXELS = 40_000_000L;
    private final String label;
    private final byte[] png;
    private final BufferedImage thumbnail;
    private final int textBytes;

    public ClipboardContent(String text) {
        label = Objects.requireNonNull(text);
        textBytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        png = null;
        thumbnail = null;
    }

    private ClipboardContent(byte[] png, int width, int height, BufferedImage thumbnail) {
        this.png = png;
        textBytes = 0;
        label = "Image  ·  " + width + " × " + height + " px";
        this.thumbnail = thumbnail;
    }

    public String label() { return label; }
    public boolean isImage() { return png != null; }
    public BufferedImage thumbnail() { return thumbnail; }
    public int imageBytes() { return isImage() ? png.length : 0; }
    public int textBytes() { return textBytes; }

    /** Treat as read-only. Persistent storage encrypts these bytes before binding them to SQLite. */
    public byte[] png() { return png; }

    public boolean sameAs(ClipboardContent other) {
        return other != null && label.equals(other.label) && Arrays.equals(png, other.png);
    }

    public static ClipboardContent image(Image source) throws IOException {
        if (source instanceof MultiResolutionImage multi) {
            source = multi.getResolutionVariants().stream()
                    .max(Comparator.comparingLong(i -> (long) i.getWidth(null) * i.getHeight(null)))
                    .orElse(source);
        }
        int width = source.getWidth(null);
        int height = source.getHeight(null);
        checkSize(width, height);
        BufferedImage pixels = draw(source, width, height);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        // Explicit memory streams prevent ImageIO from caching clipboard data in temporary files.
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            if (!ImageIO.write(pixels, "png", output)) {
                throw new IOException("PNG encoder unavailable");
            }
        }
        if (bytes.size() > IMAGE_BUDGET) {
            throw new TooLargeException();
        }
        return new ClipboardContent(bytes.toByteArray(), width, height, thumbnail(pixels));
    }

    public static ClipboardContent fromFile(File file) throws IOException {
        try (var stream = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS);
             var input = new MemoryCacheImageInputStream(stream)) {
            return image(read(input, 0));
        }
    }

    public static ClipboardContent fromPng(byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            ImageReader reader = reader(input);
            try {
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                checkSize(width, height);
                return new ClipboardContent(bytes, width, height, thumbnail(decode(reader, 96)));
            } finally {
                reader.dispose();
            }
        }
    }

    /** Use a subsampled image for the preview, or pass 0 for a full-resolution clipboard copy. */
    public BufferedImage decodeImage(int maxEdge) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
            return read(input, maxEdge);
        }
    }

    private static BufferedImage read(ImageInputStream input, int maxEdge) throws IOException {
        ImageReader reader = reader(input);
        try {
            checkSize(reader.getWidth(0), reader.getHeight(0));
            return decode(reader, maxEdge);
        } finally {
            reader.dispose();
        }
    }

    private static ImageReader reader(ImageInputStream input) throws IOException {
        var readers = ImageIO.getImageReaders(input);
        if (!readers.hasNext()) {
            throw new IOException("Unsupported image");
        }
        ImageReader reader = readers.next();
        reader.setInput(input, true, true);
        return reader;
    }

    private static BufferedImage decode(ImageReader reader, int maxEdge) throws IOException {
        var options = reader.getDefaultReadParam();
        if (maxEdge > 0) {
            int step = Math.max(1, Math.max(reader.getWidth(0), reader.getHeight(0)) / maxEdge);
            options.setSourceSubsampling(step, step, 0, 0);
        }
        return reader.read(0, options);
    }

    private static BufferedImage thumbnail(BufferedImage pixels) throws IOException {
        double scale = Math.min(1, Math.min(46.0 / pixels.getWidth(), 32.0 / pixels.getHeight()));
        return draw(pixels, Math.max(1, (int) Math.round(scale * pixels.getWidth())),
                Math.max(1, (int) Math.round(scale * pixels.getHeight())));
    }

    private static BufferedImage draw(Image image, int width, int height) throws IOException {
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setComposite(AlphaComposite.Src);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (!g.drawImage(image, 0, 0, width, height, null)) {
                throw new IOException("Incomplete image");
            }
        } finally {
            g.dispose();
        }
        return result;
    }

    private static void checkSize(int width, int height) throws IOException {
        if (width <= 0 || height <= 0) {
            throw new IOException("Incomplete image");
        }
        if ((long) width * height > MAX_PIXELS) {
            throw new TooLargeException();
        }
    }

    public static final class TooLargeException extends IOException {}
}
