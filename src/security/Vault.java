package security;

import model.ClipboardContent;
import model.ClipboardEntry;
import model.SourceApp;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

/** Format v1. Both the record ID and purpose are authenticated. No plaintext file streams. */
public final class Vault implements AutoCloseable {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int NONCE = 12;
    private static final int HISTORY = 0x43520101;
    private static final int PROTECTED = 0x43520102;
    private static final int POLICY = 0x43520103;
    private static final int WRAPPING_KEY = 0x43520104;
    private final byte[] key;
    private boolean ownsSession;
    private boolean hasEnvelope;

    public Vault(boolean create) throws IOException {
        key = NativePrivacy.storageKey(create);
        if (key == null || key.length != 32) throw new IOException("History key unavailable");
    }

    private Vault(byte[] sessionKey) throws IOException {
        if (sessionKey == null || sessionKey.length != 32) throw new IOException("Session key unavailable");
        key = sessionKey;
    }

    public void openProtectedSession(byte[] payload) throws IOException {
        byte[] envelope = payload == null ? null : crypt(key, WRAPPING_KEY, -1, payload, false);
        if (!NativePrivacy.openVault(envelope)) throw new KeyUnavailableException("Cannot open protected storage");
        ownsSession = true;
        hasEnvelope = envelope != null;
    }

    public byte[] sealEnvelope() throws IOException {
        byte[] envelope = NativePrivacy.vaultEnvelope();
        if (envelope == null || envelope.length != 384) throw new IOException("Wrapping key unavailable");
        byte[] payload = crypt(key, WRAPPING_KEY, -1, envelope, true);
        hasEnvelope = true;
        return payload;
    }

    /** One ephemeral key per batch. Only ciphertext and a wrapped key survive the operation. */
    public static void conceal(List<ClipboardEntry> entries) throws IOException {
        if (entries.stream().noneMatch(e -> e.locked() == null && !e.sensitive())) return;
        try (Vault batch = new Vault(new byte[32])) {
            RANDOM.nextBytes(batch.key);
            byte[] wrapped = NativePrivacy.wrapKey(batch.key, false, true);
            if (wrapped == null) throw new IOException("Session protection unavailable");
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.get(i);
                if (entry.locked() != null || entry.sensitive()) continue;
                var data = new ClipboardEntry.Locked(wrapped, batch.encode(entry), entry.imageBytes(), entry.textBytes());
                entries.set(i, new ClipboardEntry(entry.getId(), entry.getTimestamp(), data));
            }
        }
    }

    public static void restore(List<ClipboardEntry> entries) throws IOException {
        var restored = new ArrayList<>(entries);
        Vault batch = null;
        byte[] previous = null;
        try {
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.get(i);
                var data = entry.locked();
                if (data == null) continue;
                if (previous != data.wrappedKey()) {
                    if (batch != null) batch.close();
                    previous = data.wrappedKey();
                    batch = new Vault(NativePrivacy.unwrapKey(previous, false, false, true));
                }
                restored.set(i, batch.decode(entry.getId(), data.payload()));
            }
            entries.clear();
            entries.addAll(restored);
        } finally {
            if (batch != null) batch.close();
        }
    }

    public byte[] sealPolicy(int flags) throws IOException {
        return crypt(key, POLICY, 0, new byte[]{(byte) flags}, true);
    }

    public int readPolicy(byte[] payload) throws IOException {
        byte[] clear = crypt(key, POLICY, 0, payload, false);
        if (clear.length != 1 || (clear[0] & ~15) != 0) throw new IOException("Invalid authentication policy");
        return clear[0];
    }

    private static byte[] crypt(byte[] key, int purpose, long id, byte[] input, boolean encrypt) throws IOException {
        try {
            if (!encrypt && input.length < NONCE + 16) throw new IOException("Incomplete ciphertext");
            byte[] iv = new byte[NONCE];
            if (encrypt) RANDOM.nextBytes(iv);
            else System.arraycopy(input, 0, iv, 0, NONCE);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                    new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(ByteBuffer.allocate(12).putInt(purpose).putLong(id).array());
            if (!encrypt) return cipher.doFinal(input, NONCE, input.length - NONCE);
            byte[] result = new byte[NONCE + cipher.getOutputSize(input.length)];
            System.arraycopy(iv, 0, result, 0, NONCE);
            cipher.doFinal(input, 0, input.length, result, NONCE);
            return result;
        } catch (GeneralSecurityException failure) {
            throw new IOException("History encryption or verification failed", failure);
        }
    }

    public static ClipboardEntry protect(ClipboardEntry entry, boolean persist) throws IOException {
        byte[] dataKey = new byte[32];
        RANDOM.nextBytes(dataKey);
        try {
            byte[] wrapped = NativePrivacy.wrapKey(dataKey, persist, false);
            if (wrapped == null || (persist && !modernEnvelope(wrapped.length)))
                throw new IOException("Protection key unavailable");
            var content = entry.getContent();
            byte[] plain = content.isImage() ? content.png() : content.label().getBytes(StandardCharsets.UTF_8);
            try {
                byte[] encrypted = crypt(dataKey, PROTECTED, entry.getId(), plain, true);
                return new ClipboardEntry(entry.getId(), entry.getTimestamp(),
                        new ClipboardEntry.Protected(wrapped, encrypted, persist, content.imageBytes()));
            } finally {
                if (!content.isImage()) Arrays.fill(plain, (byte) 0);
            }
        } finally {
            Arrays.fill(dataKey, (byte) 0);
        }
    }

    public enum Access { REVEAL, COPY }
    public static final class KeyUnavailableException extends IOException {
        public KeyUnavailableException(String message) { super(message); }
    }

    private static boolean modernEnvelope(int length) {
        // The P-256 ECIES envelope is distinct from the original 384-byte RSA ciphertext.
        return length >= 64 && length <= 256;
    }

    /** Native code alone checks the fixed Reveal deadline and the independent Copy policy. */
    public static ClipboardContent access(ClipboardEntry entry, Access action) throws IOException {
        var sealed = entry.sealed();
        byte[] key = NativePrivacy.unwrapKey(sealed.wrappedKey(), sealed.persistent(), action == Access.COPY, false);
        if (key == null || key.length != 32) throw new IOException("Protected access denied");
        try {
            byte[] plain = crypt(key, PROTECTED, entry.getId(), sealed.encrypted(), false);
            try {
                ClipboardContent result = sealed.imageBytes() > 0 ? ClipboardContent.fromPng(plain)
                        : new ClipboardContent(new String(plain, StandardCharsets.UTF_8));
                if (sealed.legacy()) {
                    byte[] upgraded = NativePrivacy.wrapKey(key, true, false);
                    if (upgraded == null || !modernEnvelope(upgraded.length))
                        throw new KeyUnavailableException("Could not protect the entry key");
                    entry.upgradeKey(upgraded);
                }
                return result;
            } finally {
                if (sealed.imageBytes() == 0) Arrays.fill(plain, (byte) 0);
            }
        } finally {
            Arrays.fill(key, (byte) 0);
        }
    }

    public byte[] encode(ClipboardEntry entry) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream() {
            @Override public void close() { Arrays.fill(buf, (byte) 0); }
        };
        byte[] plain;
        try (DataOutputStream out = new DataOutputStream(buffer)) {
            out.writeUTF(entry.getTimestamp().toString());
            if (entry.sensitive()) {
                var data = entry.sealed();
                if (!data.persistent()) throw new IOException("Session entry cannot be stored");
                out.writeByte(data.legacy() ? 2 : 3);
                out.writeInt(data.imageBytes());
                out.writeInt(data.wrappedKey().length);
                out.write(data.wrappedKey());
                out.write(data.encrypted());
            } else {
                ClipboardContent content = entry.getContent();
                out.writeByte(content.isImage() ? 1 : 0);
                out.writeUTF(entry.source() == null ? "" : entry.source().id());
                out.writeUTF(entry.source() == null ? "" : entry.source().name());
                if (content.isImage()) out.write(content.png());
                else {
                    byte[] text = content.label().getBytes(StandardCharsets.UTF_8);
                    try {
                        out.write(text);
                    } finally {
                        Arrays.fill(text, (byte) 0);
                    }
                }
            }
            plain = buffer.toByteArray();
        }
        try {
            return crypt(key, HISTORY, entry.getId(), plain, true);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    public ClipboardEntry decode(long id, byte[] encrypted) throws IOException {
        byte[] plain = crypt(key, HISTORY, id, encrypted, false);
        try (var in = new DataInputStream(new ByteArrayInputStream(plain))) {
            LocalDateTime timestamp = LocalDateTime.parse(in.readUTF());
            int type = in.readUnsignedByte();
            if (type == 2 || type == 3) {
                int size = in.readInt();
                int length = in.readInt();
                boolean valid = type == 2 ? length == 384 : hasEnvelope && modernEnvelope(length);
                if (!valid || size < 0 || size > ClipboardContent.IMAGE_BUDGET || in.available() < length + 28) {
                    throw new IOException("Invalid protected record");
                }
                return new ClipboardEntry(id, timestamp,
                        new ClipboardEntry.Protected(in.readNBytes(length), in.readAllBytes(), true, size));
            }
            if (type > 1) throw new IOException("Unknown record type");
            SourceApp source = SourceApp.resolve(in.readUTF(), in.readUTF());
            ClipboardContent content = type == 1 ? ClipboardContent.fromPng(in.readAllBytes())
                    : new ClipboardContent(new String(plain, plain.length - in.available(), in.available(), StandardCharsets.UTF_8));
            return new ClipboardEntry(id, timestamp, content, source);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
    }

    @Override public void close() {
        Arrays.fill(key, (byte) 0);
        if (ownsSession) {
            ownsSession = false;
            NativePrivacy.closeVault();
        }
    }
}
