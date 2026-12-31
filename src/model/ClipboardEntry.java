package model;

import java.time.LocalDateTime;

/** A protected row never holds plaintext, an icon or a thumbnail. */
public final class ClipboardEntry {
    public record Protected(byte[] wrappedKey, byte[] encrypted, boolean persistent, int imageBytes) {
        public boolean legacy() { return persistent && wrappedKey.length == 384; }
    }
    public record Locked(byte[] wrappedKey, byte[] payload, int imageBytes, int textBytes) {}

    private final long id;
    private final ClipboardContent content;
    private final LocalDateTime timestamp;
    private final SourceApp source;
    private volatile Protected sealed;
    private final Locked locked;

    public ClipboardEntry(long id, LocalDateTime timestamp, ClipboardContent content, SourceApp source) {
        this(id, timestamp, content, source, null, null);
    }

    public ClipboardEntry(long id, LocalDateTime timestamp, Protected sealed) {
        this(id, timestamp, null, null, sealed, null);
    }

    public ClipboardEntry(long id, LocalDateTime timestamp, Locked locked) {
        this(id, timestamp, null, null, null, locked);
    }

    private ClipboardEntry(long id, LocalDateTime timestamp, ClipboardContent content, SourceApp source,
                           Protected sealed, Locked locked) {
        this.id = id;
        this.timestamp = timestamp;
        this.content = content;
        this.source = source;
        this.sealed = sealed;
        this.locked = locked;
    }

    public long getId() { return id; }
    public LocalDateTime getTimestamp() { return timestamp; }
    public SourceApp source() { return source; }
    public boolean sensitive() { return sealed != null; }
    public Protected sealed() { return sealed; }
    /** Keep the selection and ciphertext intact when upgrading a legacy key envelope. */
    public void upgradeKey(byte[] replacement) {
        Protected original = sealed;
        if (original == null || !original.legacy()) throw new IllegalStateException("Expected legacy entry");
        sealed = new Protected(replacement, original.encrypted(), true, original.imageBytes());
    }
    public Locked locked() { return locked; }
    public int imageBytes() {
        if (locked != null) return locked.imageBytes();
        return sensitive() ? sealed.imageBytes() : content.imageBytes();
    }
    public int textBytes() {
        if (locked != null) return locked.textBytes();
        if (imageBytes() != 0) return 0;
        return sensitive() ? sealed.encrypted().length : content.textBytes();
    }

    public ClipboardContent getContent() {
        if (sensitive() || locked != null) throw new IllegalStateException("Protected entry");
        return content;
    }
}
