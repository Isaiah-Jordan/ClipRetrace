package util;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Small, optional macOS bindings using the JDK foreign function API. Only metadata
 * crosses this boundary. Clipboard text itself uses the standard AWT clipboard.
 */
public final class MacServices {
    public enum LoginStatus { OFF, ON, NEEDS_APPROVAL, DEVELOPMENT, UNAVAILABLE }

    private static final SymbolLookup OBJC = SymbolLookup.libraryLookup(
            "/usr/lib/libobjc.A.dylib", Arena.global());
    private static boolean loginFrameworkLoaded;
    private static final MethodHandle GET_CLASS = bind("objc_getClass", ADDRESS, ADDRESS);
    private static final MethodHandle SELECTOR = bind("sel_registerName", ADDRESS, ADDRESS);

    // Each objc_msgSend signature must match the native method's actual return and argument types.
    private static final MethodHandle OBJECT = bind("objc_msgSend", ADDRESS, ADDRESS, ADDRESS);
    private static final MethodHandle OBJECT_ARG = bind("objc_msgSend", ADDRESS, ADDRESS, ADDRESS, ADDRESS);
    private static final MethodHandle INTEGER = bind("objc_msgSend", JAVA_LONG, ADDRESS, ADDRESS);
    private static final MethodHandle BOOL_ARG = bind("objc_msgSend", JAVA_BYTE, ADDRESS, ADDRESS, ADDRESS);
    private static final MethodHandle VOID = Linker.nativeLinker().downcallHandle(
            OBJC.find("objc_msgSend").orElseThrow(), FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));

    private MacServices() {}

    public static boolean isDark() {
        try (Pool pool = new Pool()) {
            MemorySegment defaults = pool.get(pool.type("NSUserDefaults"), "standardUserDefaults");
            MemorySegment style = (MemorySegment) call(OBJECT_ARG, defaults,
                    pool.selector("stringForKey:"), pool.string("AppleInterfaceStyle"));
            return !style.equals(MemorySegment.NULL) && (byte) call(BOOL_ARG, style,
                    pool.selector("isEqualToString:"), pool.string("Dark")) != 0;
        }
    }

    private static synchronized void loadLoginFramework() {
        if (!loginFrameworkLoaded) {
            SymbolLookup.libraryLookup("/System/Library/Frameworks/ServiceManagement.framework/ServiceManagement",
                    Arena.global());
            loginFrameworkLoaded = true;
        }
    }

    public static void openLoginItems() {
        loadLoginFramework();
        try (Pool pool = new Pool()) {
            call(VOID, pool.type("SMAppService"), pool.selector("openSystemSettingsLoginItems"));
        }
    }

    /** macOS owns the login preference, including changes made in System Settings. */
    public static LoginStatus loginStatus(Boolean enable) {
        // Never register the development JDK as a login item.
        if (System.getProperty("jpackage.app-path") == null) {
            return LoginStatus.DEVELOPMENT;
        }
        loadLoginFramework();
        try (Pool pool = new Pool()) {
            MemorySegment service = pool.get(pool.type("SMAppService"), "mainAppService");
            if (enable != null) {
                String action = enable ? "registerAndReturnError:" : "unregisterAndReturnError:";
                call(BOOL_ARG, service, pool.selector(action), MemorySegment.NULL);
            }
            long status = (long) call(INTEGER, service, pool.selector("status"));
            return switch ((int) status) {
                case 0 -> LoginStatus.OFF;
                case 1 -> LoginStatus.ON;
                case 2 -> LoginStatus.NEEDS_APPROVAL;
                default -> LoginStatus.UNAVAILABLE;
            };
        }
    }

    private static MethodHandle bind(String symbol, ValueLayout result, ValueLayout... arguments) {
        return Linker.nativeLinker().downcallHandle(OBJC.find(symbol).orElseThrow(),
                FunctionDescriptor.of(result, arguments));
    }

    private static Object call(MethodHandle function, Object... arguments) {
        try {
            return function.invokeWithArguments(arguments);
        } catch (Throwable failure) {
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("macOS service unavailable", failure);
        }
    }

    /** Background Java threads need a Cocoa autorelease pool for temporary objects. */
    private static final class Pool implements AutoCloseable {
        private final Arena arena = Arena.ofConfined();
        private final MemorySegment pool = get(type("NSAutoreleasePool"), "new");

        private MemorySegment selector(String name) {
            return (MemorySegment) call(SELECTOR, arena.allocateFrom(name));
        }

        private MemorySegment type(String name) {
            return requireObject(call(GET_CLASS, arena.allocateFrom(name)));
        }

        private MemorySegment get(MemorySegment receiver, String name) {
            return requireObject(call(OBJECT, receiver, selector(name)));
        }

        private MemorySegment string(String value) {
            return requireObject(call(OBJECT_ARG, type("NSString"),
                    selector("stringWithUTF8String:"), arena.allocateFrom(value)));
        }

        private MemorySegment requireObject(Object value) {
            if (MemorySegment.NULL.equals(value)) {
                throw new IllegalStateException("macOS service unavailable");
            }
            return (MemorySegment) value;
        }

        @Override
        public void close() {
            try (arena) {
                call(VOID, pool, selector("drain"));
            }
        }
    }
}
