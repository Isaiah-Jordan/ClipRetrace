package util;

import javax.swing.SwingUtilities;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;

import static java.lang.foreign.MemorySegment.NULL;
import static java.lang.foreign.ValueLayout.*;

/** Register one macOS hot key. No keyboard event monitor or accessibility permission is needed. */
public final class GlobalShortcut implements AutoCloseable {
    public static final String KEYS = "⌃⌘V";
    private static final int KEY_V = 0x09;
    private static final int CONTROL_COMMAND = (1 << 12) | (1 << 8);
    private static final int SIGNATURE = 0x436C5274; // 'ClRt'
    private static final int NOT_HANDLED = -9874;
    private final Runnable open;
    private volatile boolean closed;
    private volatile boolean registered;
    private MemorySegment key = NULL;
    private MemorySegment handler = NULL;

    public GlobalShortcut(Runnable open) {
        this.open = open;
    }

    /** Called on a worker. Carbon must register and remove handlers on the AppKit main queue. */
    public synchronized boolean register() {
        if (!closed && !registered) {
            dispatch("install");
        }
        return registered;
    }

    @Override public synchronized void close() {
        closed = true;
        if (registered) {
            dispatch("remove");
        }
    }

    private void dispatch(String method) {
        try (Arena work = Arena.ofShared()) {
            MemorySegment callback = callback(method, FunctionDescriptor.ofVoid(ADDRESS), work);
            Native.SYNC.invokeExact(Native.MAIN_QUEUE, NULL, callback);
        } catch (Throwable unavailable) {
            // The menu bar and Dock still work if the system APIs aren't available.
            registered = false;
        }
    }

    private MemorySegment callback(String name, FunctionDescriptor signature, Arena lifetime)
            throws ReflectiveOperationException {
        var method = MethodHandles.lookup().findVirtual(GlobalShortcut.class, name, signature.toMethodType());
        return Linker.nativeLinker().upcallStub(method.bindTo(this), signature, lifetime);
    }

    // No exception may leave an upcall into native code.
    private void install(MemorySegment context) {
        try (Arena work = Arena.ofConfined()) {
            MemorySegment target = (MemorySegment) Native.TARGET.invokeExact();
            MemorySegment type = work.allocateFrom(JAVA_INT, 0x6b657962, 5); // 'keyb', kEventHotKeyPressed
            MemorySegment id = work.allocateFrom(JAVA_INT, SIGNATURE, 1);
            MemorySegment out = work.allocate(ADDRESS);
            // Keep the callback valid for the process lifetime, even if removal fails at shutdown.
            MemorySegment listener = callback("pressed",
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), Arena.global());
            int error = (int) Native.INSTALL.invokeExact(target, listener, 1L, type, NULL, out);
            if (error != 0) {
                return;
            }
            handler = out.get(ADDRESS, 0);
            // Exclusive registration fails if another application already owns this shortcut.
            error = (int) Native.REGISTER.invokeExact(KEY_V, CONTROL_COMMAND, id, target, 1, out);
            if (error == 0) {
                key = out.get(ADDRESS, 0);
                registered = true;
            }
        } catch (Throwable unavailable) {
            registered = false;
        } finally {
            if (!registered) {
                remove(NULL);
            }
        }
    }

    private int pressed(MemorySegment next, MemorySegment event, MemorySegment context) {
        try (Arena work = Arena.ofConfined()) {
            MemorySegment id = work.allocate(Native.HOT_KEY_ID);
            // Read the EventHotKeyID direct object ('----', 'hkid') for this registration only.
            int error = (int) Native.PARAMETER.invokeExact(event, 0x2d2d2d2d, 0x686b6964, NULL,
                    id.byteSize(), NULL, id);
            if (!closed && error == 0 && id.get(JAVA_INT, 0) == SIGNATURE && id.get(JAVA_INT, 4) == 1) {
                SwingUtilities.invokeLater(open);
                return 0;
            }
        } catch (Throwable ignored) {
            return NOT_HANDLED;
        }
        return NOT_HANDLED;
    }

    private void remove(MemorySegment context) {
        try {
            if (!key.equals(NULL)) {
                Native.UNREGISTER.invoke(key);
            }
            if (!handler.equals(NULL)) {
                Native.REMOVE.invoke(handler);
            }
        } catch (Throwable ignored) {
            // macOS also removes registrations on process exit.
        }
        registered = false;
    }

    private static final class Native {
        private static final Linker LINKER = Linker.nativeLinker();
        private static final SymbolLookup DISPATCH = SymbolLookup.libraryLookup(
                "/usr/lib/system/libdispatch.dylib", Arena.global());
        private static final MemorySegment MAIN_QUEUE = DISPATCH.find("_dispatch_main_q").orElseThrow();
        private static final MethodHandle SYNC = LINKER.downcallHandle(DISPATCH.find("dispatch_sync_f").orElseThrow(),
                FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS));
        private static final SymbolLookup CARBON = SymbolLookup.libraryLookup(
                "/System/Library/Frameworks/Carbon.framework/Frameworks/HIToolbox.framework/HIToolbox", Arena.global());
        private static final MemoryLayout HOT_KEY_ID = MemoryLayout.structLayout(JAVA_INT, JAVA_INT);
        private static final MethodHandle TARGET = bind("GetApplicationEventTarget", ADDRESS);
        private static final MethodHandle INSTALL = bind("InstallEventHandler", JAVA_INT,
                ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS);
        private static final MethodHandle REGISTER = bind("RegisterEventHotKey", JAVA_INT,
                JAVA_INT, JAVA_INT, HOT_KEY_ID, ADDRESS, JAVA_INT, ADDRESS);
        private static final MethodHandle PARAMETER = bind("GetEventParameter", JAVA_INT,
                ADDRESS, JAVA_INT, JAVA_INT, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS);
        private static final MethodHandle UNREGISTER = bind("UnregisterEventHotKey", JAVA_INT, ADDRESS);
        private static final MethodHandle REMOVE = bind("RemoveEventHandler", JAVA_INT, ADDRESS);

        private static MethodHandle bind(String name, MemoryLayout result, MemoryLayout... args) {
            return LINKER.downcallHandle(CARBON.find(name).orElseThrow(), FunctionDescriptor.of(result, args));
        }
    }
}
