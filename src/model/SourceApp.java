package model;

import security.NativePrivacy;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public record SourceApp(String id, String name, BufferedImage icon) {
    private static final Map<String, BufferedImage> ICONS = new LinkedHashMap<>();

    /** Resolve from the local bundle, never from a path or URL supplied as clipboard text. */
    public static SourceApp resolve(String id, String name) {
        if (id == null || !id.matches("[A-Za-z0-9_.-]{1,255}")) return null;
        BufferedImage icon;
        synchronized (ICONS) {
            if (!ICONS.containsKey(id)) {
                if (ICONS.size() >= 64) ICONS.remove(ICONS.keySet().iterator().next());
                ICONS.put(id, load(id));
            }
            icon = ICONS.get(id);
        }
        return new SourceApp(id, name == null || name.isBlank() ? id : name, icon);
    }

    private static BufferedImage load(String id) {
        try {
            byte[] png = NativePrivacy.appIcon(id);
            if (png == null) return null;
            var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(png));
            return ImageIO.read(input);
        } catch (IOException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }
}
