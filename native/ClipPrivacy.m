// JNI is limited to services without a public Java equivalent.
#import <AppKit/AppKit.h>
#import <LocalAuthentication/LocalAuthentication.h>
#import <Security/Security.h>
#import <Vision/Vision.h>
#import <jni.h>
#import <stdatomic.h>
#import <time.h>

#define METHOD(name) Java_security_NativePrivacy_##name
#define KEY(name) ((__bridge id)name)

static void wipe(void *buffer, size_t length) {
    volatile unsigned char *bytes = buffer;
    while (length--) *bytes++ = 0;
}

static NSString *string(JNIEnv *env, jstring value) {
    if (!value) return nil;
    const jchar *chars = (*env)->GetStringChars(env, value, NULL);
    if (!chars) return nil;
    NSString *result = [NSString stringWithCharacters:chars length:(*env)->GetStringLength(env, value)];
    (*env)->ReleaseStringChars(env, value, chars);
    return result;
}

static jstring javaString(JNIEnv *env, NSString *value) {
    if (!value) return NULL;
    NSUInteger length = value.length;
    unichar *chars = calloc(length + 1, sizeof(unichar));
    if (!chars) return NULL;
    [value getCharacters:chars range:NSMakeRange(0, length)];
    jstring result = (*env)->NewString(env, chars, (jsize)length);
    wipe(chars, length * sizeof(unichar));
    free(chars);
    return result;
}

static jobjectArray pair(JNIEnv *env, NSString *first, NSString *second) {
    jobjectArray out = (*env)->NewObjectArray(env, 2, (*env)->FindClass(env, "java/lang/String"), NULL);
    if (out) {
        (*env)->SetObjectArrayElement(env, out, 0, javaString(env, first));
        (*env)->SetObjectArrayElement(env, out, 1, javaString(env, second));
    }
    return out;
}

static jbyteArray bytes(JNIEnv *env, NSData *data) {
    if (!data) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)data.length);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)data.length, data.bytes);
    return result;
}

static NSMutableData *dataFrom(JNIEnv *env, jbyteArray array) {
    jsize size = (*env)->GetArrayLength(env, array);
    NSMutableData *data = [NSMutableData dataWithLength:size];
    (*env)->GetByteArrayRegion(env, array, 0, size, data.mutableBytes);
    return data;
}

// Always called off the event threads. A new context prevents reusing an earlier decision.
static BOOL authenticate(NSString *reason) {
    if (!reason.length) return NO;
    LAContext *context = [LAContext new];
    LAPolicy policy = LAPolicyDeviceOwnerAuthentication;
    if (![context canEvaluatePolicy:policy error:nil]) return NO;
    dispatch_semaphore_t completed = dispatch_semaphore_create(0);
    __block BOOL allowed = NO;
    [context evaluatePolicy:policy localizedReason:reason reply:^(BOOL success, NSError *error) {
        allowed = success;
        dispatch_semaphore_signal(completed);
    }];
    BOOL answered = dispatch_semaphore_wait(completed, dispatch_time(DISPATCH_TIME_NOW, 60 * NSEC_PER_SEC)) == 0;
    [context invalidate];
    return answered && allowed;
}

JNIEXPORT jboolean JNICALL METHOD(verify)(JNIEnv *env, jclass cls, jstring reason) {
    @autoreleasepool { return authenticate(string(env, reason)); }
}

// Mirror PrivacySettings.authenticationFlags(). Only native authentication can relax
// this policy after initialization. Never hold this lock while waiting for macOS.
enum { AuthOpen = 1, AuthReveal = 2, AuthCopy = 4, EveryReveal = 8 };
static int requirements = -1, approvedChange = -1;
static BOOL historyLocked = YES;
static uint64_t generation, revealUntil;
static NSObject *policyLock(void) {
    static NSObject *lock;
    static dispatch_once_t once;
    dispatch_once(&once, ^{ lock = [NSObject new]; });
    return lock;
}

JNIEXPORT jboolean JNICALL METHOD(initializePolicy)(JNIEnv *env, jclass cls, jint flags) {
    @synchronized (policyLock()) {
        if (requirements != -1 || (flags & ~15)) return NO;
        requirements = flags;
        historyLocked = (flags & AuthOpen) != 0;
        return YES;
    }
}

JNIEXPORT jboolean JNICALL METHOD(approvePolicy)(JNIEnv *env, jclass cls, jint flags) {
    @autoreleasepool {
        uint64_t ticket;
        @synchronized (policyLock()) {
            approvedChange = -1;
            if (historyLocked || (flags & ~15)) return NO;
            ticket = generation;
        }
        if (!authenticate(@"Change ClipRetrace authentication settings")) return NO;
        @synchronized (policyLock()) {
            if (generation != ticket || historyLocked) return NO;
            approvedChange = flags;
            return YES;
        }
    }
}

JNIEXPORT jboolean JNICALL METHOD(commitPolicy)(JNIEnv *env, jclass cls, jint flags) {
    @synchronized (policyLock()) {
        if (historyLocked || flags < 0 || approvedChange != flags) return NO;
        requirements = flags;
        approvedChange = -1;
        revealUntil = 0;
        generation++;
        return YES;
    }
}

JNIEXPORT void JNICALL METHOD(revokeAccess)(JNIEnv *env, jclass cls, jboolean lock) {
    @synchronized (policyLock()) {
        if (lock && (requirements & AuthOpen)) historyLocked = YES;
        generation++;
        approvedChange = -1;
        revealUntil = 0;
    }
}

JNIEXPORT jboolean JNICALL METHOD(unlockHistory)(JNIEnv *env, jclass cls) {
    @autoreleasepool {
        uint64_t ticket;
        @synchronized (policyLock()) { ticket = generation; }
        if (!authenticate(@"Unlock ClipRetrace")) return NO;
        @synchronized (policyLock()) {
            if (ticket != generation || requirements < 0) return NO;
            historyLocked = NO;
            return YES;
        }
    }
}

// Local login Keychain, including for locally signed builds without a provisioning profile.
JNIEXPORT jbyteArray JNICALL METHOD(storageKey)(JNIEnv *env, jclass cls, jboolean create) {
    @autoreleasepool {
        NSMutableDictionary *item = [@{
            KEY(kSecClass): KEY(kSecClassGenericPassword),
            KEY(kSecAttrService): @"app.clipretrace.ClipRetrace",
            KEY(kSecAttrAccount): @"history-aes256-v1",
            KEY(kSecAttrSynchronizable): @NO,
            KEY(kSecReturnData): @YES
        } mutableCopy];
        CFTypeRef result = NULL;
        OSStatus status = SecItemCopyMatching((__bridge CFDictionaryRef)item, &result);
        if (status == errSecSuccess) {
            NSData *secret = CFBridgingRelease(result);
            return secret.length == 32 ? bytes(env, secret) : NULL;
        }
        if (!create || status != errSecItemNotFound) return NULL;
        NSMutableData *secret = [NSMutableData dataWithLength:32];
        if (SecRandomCopyBytes(kSecRandomDefault, 32, secret.mutableBytes) != errSecSuccess) return NULL;
        [item removeObjectForKey:KEY(kSecReturnData)];
        item[KEY(kSecValueData)] = secret;
        item[KEY(kSecAttrLabel)] = @"ClipRetrace encrypted history";
        status = SecItemAdd((__bridge CFDictionaryRef)item, NULL);
        jbyteArray output = status == errSecSuccess ? bytes(env, secret) : NULL;
        wipe(secret.mutableBytes, 32);
        return output;
    }
}

// Each sensitive payload has its own AES key. Only its wrapped form leaves the vault.
// Memory-only marks use a separate temporary private key and never create a Keychain item.
static SecKeyRef copyPrivateKey(BOOL persistent, BOOL create, BOOL lockedHistory) CF_RETURNS_RETAINED {
    static SecKeyRef session = NULL;
    static SecKeyRef memory = NULL;
    @synchronized ([LAContext class]) {
        if (persistent && lockedHistory) return NULL;
        SecKeyRef *temporary = lockedHistory ? &memory : &session;
        if (!persistent && *temporary) return (SecKeyRef)CFRetain(*temporary);
        NSData *tag = [@"app.clipretrace.ClipRetrace.protected.v1" dataUsingEncoding:NSUTF8StringEncoding];
        if (persistent) {
            NSDictionary *query = @{
                KEY(kSecClass): KEY(kSecClassKey), KEY(kSecAttrKeyType): KEY(kSecAttrKeyTypeRSA),
                KEY(kSecAttrApplicationTag): tag, KEY(kSecAttrKeyClass): KEY(kSecAttrKeyClassPrivate),
                KEY(kSecReturnRef): @YES
            };
            CFTypeRef result = NULL;
            OSStatus status = SecItemCopyMatching((__bridge CFDictionaryRef)query, &result);
            if (status == errSecSuccess) return (SecKeyRef)result;
            if (status != errSecItemNotFound) return NULL;
        }
        if (!create) return NULL;
        NSMutableDictionary *attributes = [@{KEY(kSecAttrKeyType): KEY(kSecAttrKeyTypeRSA),
                                             KEY(kSecAttrKeySizeInBits): @3072} mutableCopy];
        if (persistent) {
            attributes[KEY(kSecPrivateKeyAttrs)] = @{
                KEY(kSecAttrIsPermanent): @YES, KEY(kSecAttrApplicationTag): tag,
                KEY(kSecAttrIsExtractable): @NO, KEY(kSecAttrLabel): @"ClipRetrace protected entries"
            };
        } else {
            attributes[KEY(kSecPrivateKeyAttrs)] = @{ KEY(kSecAttrIsPermanent): @NO };
        }
        SecKeyRef key = SecKeyCreateRandomKey((__bridge CFDictionaryRef)attributes, NULL);
        if (!key) return NULL;
        if (!persistent) {
            *temporary = (SecKeyRef)CFRetain(key);
            return key;
        }
        // Require a successful lookup by tag before saving any protected history.
        CFRelease(key);
        return copyPrivateKey(YES, NO, NO);
    }
}

// The login Keychain may require separate permission for every private RSA operation.
// Use it to open one encrypted wrapping key per database session. Per-entry operations
// stay behind the native policy check and never hold passwords or an LAContext.
static SecKeyRef vaultKey;
static NSData *vaultEnvelope;
static BOOL vaultOpen;

static NSDictionary *wrappingAttributes(void) {
    return @{ KEY(kSecAttrKeyType): KEY(kSecAttrKeyTypeECSECPrimeRandom),
              KEY(kSecAttrKeySizeInBits): @256, KEY(kSecAttrIsPermanent): @NO };
}

JNIEXPORT void JNICALL METHOD(closeVault)(JNIEnv *env, jclass cls) {
    @synchronized (policyLock()) { revealUntil = 0; }
    @synchronized ([LAContext class]) {
        vaultOpen = NO;
        if (vaultKey) CFRelease(vaultKey);
        vaultKey = NULL;
        vaultEnvelope = nil;
    }
}

JNIEXPORT jboolean JNICALL METHOD(openVault)(JNIEnv *env, jclass cls, jbyteArray envelope) {
    @autoreleasepool {
        @synchronized ([LAContext class]) {
            if (vaultOpen) return NO;
            if (envelope) {
                SecKeyRef root = copyPrivateKey(YES, NO, NO);
                if (!root) return NO;
                NSData *box = dataFrom(env, envelope);
                NSData *raw = CFBridgingRelease(SecKeyCreateDecryptedData(root,
                        kSecKeyAlgorithmRSAEncryptionOAEPSHA256, (__bridge CFDataRef)box, NULL));
                CFRelease(root);
                if (!raw) return NO;
                NSMutableDictionary *attrs = [wrappingAttributes() mutableCopy];
                attrs[KEY(kSecAttrKeyClass)] = KEY(kSecAttrKeyClassPrivate);
                vaultKey = SecKeyCreateWithData((__bridge CFDataRef)raw, (__bridge CFDictionaryRef)attrs, NULL);
                if (!vaultKey) return NO;
                vaultEnvelope = box;
            }
            vaultOpen = YES;
            return YES;
        }
    }
}

static SecKeyRef copyVaultKey(BOOL create, SecKeyRef legacyRoot) CF_RETURNS_RETAINED {
    @synchronized ([LAContext class]) {
        if (!vaultOpen) return NULL;
        if (vaultKey) return (SecKeyRef)CFRetain(vaultKey);
        if (!create) return NULL;
        // Reuse the key reference from the authorized legacy read for its one-time upgrade.
        SecKeyRef root = legacyRoot ? (SecKeyRef)CFRetain(legacyRoot) : copyPrivateKey(YES, YES, NO);
        if (!root) return NULL;
        SecKeyRef publicKey = SecKeyCopyPublicKey(root);
        CFRelease(root);
        if (!publicKey) return NULL;
        SecKeyRef fresh = SecKeyCreateRandomKey((__bridge CFDictionaryRef)wrappingAttributes(), NULL);
        CFDataRef raw = fresh ? SecKeyCopyExternalRepresentation(fresh, NULL) : NULL;
        NSData *box = raw ? CFBridgingRelease(SecKeyCreateEncryptedData(publicKey,
                kSecKeyAlgorithmRSAEncryptionOAEPSHA256, raw, NULL)) : nil;
        if (raw) CFRelease(raw);
        CFRelease(publicKey);
        if (!box) {
            if (fresh) CFRelease(fresh);
            return NULL;
        }
        vaultKey = fresh;
        vaultEnvelope = box;
        return (SecKeyRef)CFRetain(vaultKey);
    }
}

JNIEXPORT jbyteArray JNICALL METHOD(vaultEnvelope)(JNIEnv *env, jclass cls) {
    @autoreleasepool {
        @synchronized ([LAContext class]) { return bytes(env, vaultEnvelope); }
    }
}

JNIEXPORT jbyteArray JNICALL METHOD(wrapKey)(JNIEnv *env, jclass cls, jbyteArray input,
                                             jboolean persistent, jboolean lockedHistory) {
    @autoreleasepool {
        if (persistent && lockedHistory) return NULL;
        SecKeyRef secret = persistent ? copyVaultKey(YES, NULL) : copyPrivateKey(NO, YES, lockedHistory);
        if (!secret) return NULL;
        SecKeyRef publicKey = SecKeyCopyPublicKey(secret);
        CFRelease(secret);
        if (!publicKey) return NULL;
        NSMutableData *key = dataFrom(env, input);
        SecKeyAlgorithm algorithm = persistent ? kSecKeyAlgorithmECIESEncryptionStandardVariableIVX963SHA256AESGCM
                                               : kSecKeyAlgorithmRSAEncryptionOAEPSHA256;
        NSData *wrapped = CFBridgingRelease(SecKeyCreateEncryptedData(publicKey, algorithm,
                (__bridge CFDataRef)key, NULL));
        CFRelease(publicKey);
        wipe(key.mutableBytes, key.length);
        return bytes(env, wrapped);
    }
}

JNIEXPORT jbyteArray JNICALL METHOD(unwrapKey)(JNIEnv *env, jclass cls, jbyteArray input,
                                               jboolean persistent, jboolean copying, jboolean lockedHistory) {
    @autoreleasepool {
        if (persistent && lockedHistory) return NULL;
        uint64_t ticket;
        BOOL prompt, remember;
        @synchronized (policyLock()) {
            if (historyLocked || requirements < 0) return NULL;
            ticket = generation;
            remember = !lockedHistory && !copying && (requirements & AuthReveal) && !(requirements & EveryReveal);
            BOOL withinMinute = remember && clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW) < revealUntil;
            prompt = !lockedHistory && (copying ? (requirements & AuthCopy) != 0 :
                                          (requirements & AuthReveal) && !withinMinute);
        }
        if (prompt && !authenticate(copying ? @"Copy a protected ClipRetrace entry" :
                                              @"Reveal a protected ClipRetrace entry")) return NULL;
        @synchronized (policyLock()) {
            if (ticket != generation || historyLocked) return NULL;
        }
        // Ordinary lock snapshots have a separate, memory-only private key. They can only be
        // opened after unlockHistory. No operation selector can use that key for sensitive data.
        // Original 3072-bit RSA envelopes are upgraded individually on authorized access.
        BOOL modern = persistent && (*env)->GetArrayLength(env, input) != 384;
        SecKeyRef secret = modern ? copyVaultKey(NO, NULL) : copyPrivateKey(persistent, NO, lockedHistory);
        NSData *key = nil;
        if (secret) {
            NSData *data = dataFrom(env, input);
            SecKeyAlgorithm algorithm = modern ? kSecKeyAlgorithmECIESEncryptionStandardVariableIVX963SHA256AESGCM
                                               : kSecKeyAlgorithmRSAEncryptionOAEPSHA256;
            key = CFBridgingRelease(SecKeyCreateDecryptedData(secret, algorithm, (__bridge CFDataRef)data, NULL));
            if (persistent && !modern && key.length == 32) {
                SecKeyRef upgrade = copyVaultKey(YES, secret);
                if (upgrade) CFRelease(upgrade);
                else key = nil;
            }
            CFRelease(secret);
        }
        if (persistent && key.length != 32) {
            jclass error = (*env)->FindClass(env, "security/Vault$KeyUnavailableException");
            if (error) (*env)->ThrowNew(env, error, "Protected Keychain item unavailable");
            return NULL;
        }
        @synchronized (policyLock()) {
            if ((!lockedHistory && ticket != generation) || historyLocked || key.length != 32) return NULL;
            // Start once, after any legacy Keychain prompt. Reusing access never extends the minute.
            if (prompt && remember) revealUntil = clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW) + 60 * NSEC_PER_SEC;
            return bytes(env, key);
        }
    }
}

JNIEXPORT jobjectArray JNICALL METHOD(activeApp)(JNIEnv *env, jclass cls) {
    @autoreleasepool {
        NSRunningApplication *app = NSWorkspace.sharedWorkspace.frontmostApplication;
        return pair(env, app.bundleIdentifier, app.localizedName);
    }
}

// Track switches even if the same process is frontmost at two consecutive polls.
// Observers retain no app names or clipboard data.
JNIEXPORT jlong JNICALL METHOD(foregroundStamp)(JNIEnv *env, jclass cls) {
    @autoreleasepool {
        static atomic_uint switches = 0;
        static dispatch_once_t once;
        NSWorkspace *workspace = NSWorkspace.sharedWorkspace;
        dispatch_once(&once, ^{
            for (NSString *name in @[NSWorkspaceDidActivateApplicationNotification,
                                      NSWorkspaceDidDeactivateApplicationNotification,
                                      NSWorkspaceSessionDidResignActiveNotification]) {
                [workspace.notificationCenter addObserverForName:name object:nil queue:nil
                        usingBlock:^(NSNotification *event) { atomic_fetch_add(&switches, 1); }];
            }
        });
        NSRunningApplication *app = workspace.frontmostApplication;
        if (!app || !app.active || !app.bundleIdentifier.length || app.processIdentifier <= 0) return 0;
        return (jlong)(((uint64_t)atomic_load(&switches) << 32) | (uint32_t)app.processIdentifier);
    }
}

JNIEXPORT jboolean JNICALL METHOD(finderActive)(JNIEnv *env, jclass cls) {
    @autoreleasepool {
        NSRunningApplication *app = NSWorkspace.sharedWorkspace.frontmostApplication;
        return app.active && [app.bundleIdentifier isEqualToString:@"com.apple.finder"] &&
            [app.bundleURL.path isEqualToString:@"/System/Library/CoreServices/Finder.app"];
    }
}

// Reject oversized UTF-8 data before constructing a Java String or doing a content scan.
JNIEXPORT jstring JNICALL METHOD(readText)(JNIEnv *env, jclass cls, jint limit) {
    @autoreleasepool {
        NSData *data = [NSPasteboard.generalPasteboard dataForType:NSPasteboardTypeString];
        if (!data || limit <= 0) return NULL;
        if (data.length > (NSUInteger)limit) {
            jclass error = (*env)->FindClass(env, "model/ClipboardContent$TextTooLargeException");
            if (error) (*env)->ThrowNew(env, error, "Text exceeds capture limit");
            return NULL;
        }
        return javaString(env, [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding]);
    }
}

JNIEXPORT jobjectArray JNICALL METHOD(pasteboardInfo)(JNIEnv *env, jclass cls, jboolean identify) {
    @autoreleasepool {
        NSPasteboard *board = NSPasteboard.generalPasteboard;
        NSArray *types = board.types;
        if (!types) return NULL;
        BOOL confidential = NO;
        for (NSString *type in types) {
            NSString *name = type.lowercaseString;
            if ([name containsString:@"concealed"] || [name containsString:@"confidential"] ||
                [name containsString:@"sensitive"] || [name containsString:@"autogeneratedtype"] ||
                [name containsString:@"transienttype"] || [name containsString:@"1password"] ||
                [name containsString:@"onepassword"] || [name containsString:@"password-manager"]) {
                confidential = YES;
            }
        }
        NSString *source = nil;
        if (identify && [types containsObject:@"org.nspasteboard.source"]) {
            NSData *data = [board dataForType:@"org.nspasteboard.source"];
            if (data.length && data.length <= 255)
                source = [[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding];
            if (!source.length) source = @"";
        }
        return pair(env, source, confidential ? @"protected" : nil);
    }
}

JNIEXPORT jstring JNICALL METHOD(bundleId)(JNIEnv *env, jclass cls, jstring path) {
    @autoreleasepool {
        NSBundle *bundle = [NSBundle bundleWithPath:string(env, path)];
        return javaString(env, bundle.bundleIdentifier);
    }
}

JNIEXPORT jbyteArray JNICALL METHOD(appIcon)(JNIEnv *env, jclass cls, jstring identifier) {
    @autoreleasepool {
        NSString *bundle = string(env, identifier);
        __block NSData *png;
        dispatch_sync(dispatch_get_main_queue(), ^{
            NSWorkspace *workspace = NSWorkspace.sharedWorkspace;
            NSURL *url = [workspace URLForApplicationWithBundleIdentifier:bundle];
            if (!url.isFileURL) return;
            NSImage *icon = [workspace iconForFile:url.path];
            NSBitmapImageRep *rep = [[NSBitmapImageRep alloc] initWithBitmapDataPlanes:NULL pixelsWide:20
                pixelsHigh:20 bitsPerSample:8 samplesPerPixel:4 hasAlpha:YES isPlanar:NO
                colorSpaceName:NSDeviceRGBColorSpace bytesPerRow:0 bitsPerPixel:0];
            [NSGraphicsContext saveGraphicsState];
            NSGraphicsContext.currentContext = [NSGraphicsContext graphicsContextWithBitmapImageRep:rep];
            [icon drawInRect:NSMakeRect(0,0,20,20)];
            [NSGraphicsContext restoreGraphicsState];
            png = [rep representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
        });
        return bytes(env, png);
    }
}

// Vision receives only a copied image, never a live screen capture.
JNIEXPORT jstring JNICALL METHOD(recognize)(JNIEnv *env, jclass cls, jbyteArray image) {
    @autoreleasepool {
        VNRecognizeTextRequest *request = [VNRecognizeTextRequest new];
        request.recognitionLevel = VNRequestTextRecognitionLevelAccurate;
        request.usesLanguageCorrection = NO;
        VNImageRequestHandler *handler = [[VNImageRequestHandler alloc] initWithData:dataFrom(env, image) options:@{}];
        if (![handler performRequests:@[request] error:nil]) return NULL;
        NSMutableArray *lines = [NSMutableArray array];
        for (VNRecognizedTextObservation *observation in request.results) {
            VNRecognizedText *text = [observation topCandidates:1].firstObject;
            if (text) [lines addObject:text.string];
        }
        return javaString(env, [lines componentsJoinedByString:@"\n"]);
    }
}

JNIEXPORT jlong JNICALL METHOD(changeCount)(JNIEnv *env, jclass cls) {
    @autoreleasepool {
        NSPasteboard *board = NSPasteboard.generalPasteboard;
#if __MAC_OS_X_VERSION_MAX_ALLOWED >= 150400
        if (@available(macOS 15.4, *)) {
            if (board.accessBehavior == NSPasteboardAccessBehaviorAlwaysDeny) return -1;
        }
#endif
        return board.changeCount;
    }
}

// Explicit protected copies remain on this Mac. Cooperating clipboard managers can skip them.
JNIEXPORT jboolean JNICALL METHOD(publish)(JNIEnv *env, jclass cls, jstring text, jbyteArray png,
                                           jboolean sensitive) {
    @autoreleasepool {
        uint64_t ticket;
        @synchronized (policyLock()) {
            if (historyLocked) return NO;
            ticket = generation;
        }
        NSPasteboardItem *item = [NSPasteboardItem new];
        if (sensitive && ![item setData:[NSData data] forType:@"org.nspasteboard.ConcealedType"]) return NO;
        if (![item setString:@"app.clipretrace.ClipRetrace" forType:@"org.nspasteboard.source"]) return NO;
        if (png) {
            if (![item setData:dataFrom(env, png) forType:NSPasteboardTypePNG]) return NO;
        } else if (!text || ![item setString:string(env, text) forType:NSPasteboardTypeString]) {
            return NO;
        }
        NSPasteboard *board = NSPasteboard.generalPasteboard;
        @synchronized (policyLock()) {
            if (ticket != generation || historyLocked) return NO;
        }
        [board prepareForNewContentsWithOptions:sensitive ? NSPasteboardContentsCurrentHostOnly : 0];
        return [board writeObjects:@[item]];
    }
}
