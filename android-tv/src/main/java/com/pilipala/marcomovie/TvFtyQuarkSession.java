package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import com.github.catvod.crawler.Spider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Restores Quark web cookie and mobile service ticket onto FTY {@code *Guard} ({@code Cloud_quark})
 * singletons when the user has explicitly shared their Quark account with the site.
 */
final class TvFtyQuarkSession {
    private static final java.util.regex.Pattern RX_DEX_ZIP_FILE = java.util.regex.Pattern.compile("(?:zip|dex) file \"([^\"]+)\"");
    private static final java.util.regex.Pattern RX_DEX_ENTRY = java.util.regex.Pattern.compile("classes(?:[2-9]|[1-9][0-9]+)?\\.dex");
    enum RestoreOutcome {
        NOT_APPLICABLE,
        RESTORED_FULL,
        WEB_ONLY_NO_TICKET
    }

    private static final String PAN = "com.github.catvod.spider.Pan";
    private static final String CLOUD = "com.github.catvod.spider.Cloud_quark";
    private static final String GUARD = "com.github.catvod.spider.BaseSpiderGuard";
    private static final String MERGE_PREFIX = "Lcom/github/catvod/spider/merge/";
    private static final String STRING = "Ljava/lang/String;";
    private static final String KEY_QUARK_ST_VAL = "quark_st_val";
    private static final String KEY_QUARK_ST_COOKIE_SHA = "quark_st_cookie_sha";
    private static final int MAX_DEX_BYTES = 24 * 1024 * 1024;
    private static final int MAX_DEX_FILES = 8;
    private static final WeakHashMap<Object, RestoredAccount> RESTORED = new WeakHashMap<>();
    private static final WeakHashMap<Class<?>, Binding> BINDINGS = new WeakHashMap<>();

    private TvFtyQuarkSession() {}

    static boolean validQuarkServiceTicket(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.length() < 8 || s.length() > 512) return false;
        if (s.indexOf('=') >= 0 || s.indexOf(';') >= 0) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c > 0x7e) return false;
        }
        return true;
    }

    static String readQuarkServiceTicket(Context context, String cookie) {
        if (context == null || cookie == null || cookie.trim().isEmpty()) return "";
        try {
            SharedPreferences sp =
                    context.getApplicationContext()
                            .getSharedPreferences(
                                    NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE);
            String boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "");
            String ticket = sp.getString(KEY_QUARK_ST_VAL, "").trim();
            if (!boundSha.isEmpty()
                    && boundSha.equals(sha256Hex(cookie.trim()))
                    && validQuarkServiceTicket(ticket)) {
                return ticket;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    static void saveQuarkServiceTicket(Context context, String cookie, String ticket) {
        if (context == null
                || cookie == null
                || cookie.trim().isEmpty()
                || !validQuarkServiceTicket(ticket)) {
            return;
        }
        try {
            context.getApplicationContext()
                    .getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_QUARK_ST_COOKIE_SHA, sha256Hex(cookie.trim()))
                    .putString(KEY_QUARK_ST_VAL, ticket.trim())
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    static void clearQuarkServiceTicket(Context context) {
        clearRestoredAccounts();
        if (context == null) return;
        try {
            context.getApplicationContext()
                    .getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .remove(KEY_QUARK_ST_COOKIE_SHA)
                    .remove(KEY_QUARK_ST_VAL)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    static RestoreOutcome restore(
            Context context, String cookie, Cms.Site site, Object spider, File jar, String sha) {
        if (context == null
                || site == null
                || site.api == null
                || !site.api.toLowerCase(Locale.ROOT).endsWith("guard")
                || spider == null
                || cookie == null
                || cookie.trim().isEmpty()) {
            return RestoreOutcome.NOT_APPLICABLE;
        }
        String cleanCookie = cookie.trim();
        try {
            Class<?> pan = findPanClass(spider);
            if (pan == null) return RestoreOutcome.NOT_APPLICABLE;
            Class<?> cloud = null;
            for (Field field : pan.getDeclaredFields()) {
                if (!CLOUD.equals(field.getType().getName())) continue;
                if (cloud != null) return RestoreOutcome.NOT_APPLICABLE;
                cloud = field.getType();
            }
            if (cloud == null) return RestoreOutcome.NOT_APPLICABLE;
            ClassLoader loader = cloud.getClassLoader();
            Binding binding;
            synchronized (BINDINGS) {
                binding = BINDINGS.get(cloud);
            }
            if (binding == null) {
                File contract =
                        loader == spider.getClass().getClassLoader()
                                ? jar
                                : delegateFile(context, loader);
                binding = contract == null ? null : find(contract);
                if (binding == null
                        && jar != null
                        && loader != spider.getClass().getClassLoader()) {
                    binding = packagedBinding(jar);
                }
                if (binding == null) {
                    return RestoreOutcome.WEB_ONLY_NO_TICKET;
                }
                synchronized (BINDINGS) {
                    BINDINGS.put(cloud, binding);
                }
            }
            Class<?> type = Class.forName(binding.owner, false, loader);
            if (type.getClassLoader() != loader) return RestoreOutcome.WEB_ONLY_NO_TICKET;
            Method factory = type.getMethod(binding.factory);
            Field web = type.getField(binding.webField);
            Field mobile = type.getField(binding.mobileField);
            if (!Modifier.isStatic(factory.getModifiers())
                    || factory.getReturnType() != type
                    || web.getDeclaringClass() != type
                    || mobile.getDeclaringClass() != type
                    || !accountField(web)
                    || !accountField(mobile)) {
                return RestoreOutcome.WEB_ONLY_NO_TICKET;
            }
            Object account = factory.invoke(null);
            if (account == null) return RestoreOutcome.WEB_ONLY_NO_TICKET;

            // If the plugin already holds a live mobile ticket paired with this exact web cookie,
            // capture it so subsequent reloads keep full native playback without QR prompts.
            Object existingWeb = web.get(account);
            Object existingMobile = mobile.get(account);
            String ticket = readQuarkServiceTicket(context, cleanCookie);
            if (ticket.isEmpty()
                    && existingWeb instanceof String
                    && cleanCookie.equals(((String) existingWeb).trim())
                    && existingMobile instanceof String
                    && validQuarkServiceTicket((String) existingMobile)) {
                ticket = ((String) existingMobile).trim();
                saveQuarkServiceTicket(context, cleanCookie, ticket);
            }

            if (!ticket.isEmpty()) {
                if (applyAccount(account, web, mobile, cleanCookie, ticket)) {
                    AppLog.i(
                            "CloudPlayback",
                            "FTY Quark account restored with web cookie and mobile ticket");
                    return RestoreOutcome.RESTORED_FULL;
                }
            }
            applyWebOnly(account, web, cleanCookie);
            return RestoreOutcome.WEB_ONLY_NO_TICKET;
        } catch (ReflectiveOperationException
                | IOException
                | RuntimeException
                | LinkageError unsupported) {
            return RestoreOutcome.WEB_ONLY_NO_TICKET;
        }
    }

    /**
     * Reads live Quark web cookie and mobile service ticket from an initialized FTY {@code *Guard}
     * spider (including {@code csp_MyDriveGuard} which may reference {@code Cloud_quark} without
     * extending {@code Pan}). Returns {@code null} if unavailable or empty; never mutates state.
     */
    static String[] readLiveAccount(
            Context context, Object spider, File jar, Iterable<ClassLoader> extraLoaders) {
        if (context == null || spider == null) return null;
        try {
            Class<?> cloud = null;
            Class<?> pan = findPanClass(spider);
            if (pan != null) {
                for (Field field : pan.getDeclaredFields()) {
                    if (!CLOUD.equals(field.getType().getName())) continue;
                    cloud = field.getType();
                    break;
                }
            }
            if (cloud == null) {
                java.util.LinkedHashSet<ClassLoader> loaders = new java.util.LinkedHashSet<>();
                if (spider.getClass().getClassLoader() != null) {
                    loaders.add(spider.getClass().getClassLoader());
                }
                if (extraLoaders != null) {
                    for (ClassLoader cl : extraLoaders) {
                        if (cl != null) loaders.add(cl);
                    }
                }
                for (ClassLoader cl : loaders) {
                    try {
                        Class<?> candidate = Class.forName(CLOUD, false, cl);
                        if (candidate.getClassLoader()
                                != TvFtyQuarkSession.class.getClassLoader()) {
                            cloud = candidate;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (cloud == null) return null;
            ClassLoader loader = cloud.getClassLoader();
            Binding binding;
            synchronized (BINDINGS) {
                binding = BINDINGS.get(cloud);
            }
            if (binding == null) {
                File contract =
                        loader == spider.getClass().getClassLoader()
                                ? jar
                                : delegateFile(context, loader);
                binding = contract == null ? null : find(contract);
                if (binding == null
                        && jar != null
                        && loader != spider.getClass().getClassLoader()) {
                    binding = packagedBinding(jar);
                }
                if (binding == null && jar != null) {
                    binding = find(jar);
                }
                if (binding == null) return null;
                synchronized (BINDINGS) {
                    BINDINGS.put(cloud, binding);
                }
            }
            Class<?> type = Class.forName(binding.owner, false, loader);
            if (type.getClassLoader() != loader) return null;
            Method factory = type.getMethod(binding.factory);
            Field web = type.getField(binding.webField);
            Field mobile = type.getField(binding.mobileField);
            if (!Modifier.isStatic(factory.getModifiers())
                    || factory.getReturnType() != type
                    || web.getDeclaringClass() != type
                    || mobile.getDeclaringClass() != type
                    || !accountField(web)
                    || !accountField(mobile)) {
                return null;
            }
            Object account = factory.invoke(null);
            if (account == null) return null;
            Object rawWeb = web.get(account);
            Object rawMobile = mobile.get(account);
            String webStr = rawWeb instanceof String ? ((String) rawWeb).trim() : "";
            String mobStr = rawMobile instanceof String ? ((String) rawMobile).trim() : "";
            if (webStr.isEmpty() && mobStr.isEmpty()) return null;
            return new String[] {webStr, validQuarkServiceTicket(mobStr) ? mobStr : ""};
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Binding packagedBinding(File jar) throws IOException {
        if (jar == null || !jar.isFile()) return null;
        try (ZipFile outer = new ZipFile(jar)) {
            ZipEntry entry = outer.getEntry("assets/ftyshinidie.guard");
            if (entry == null || entry.getSize() < 30 || entry.getSize() > MAX_DEX_BYTES) {
                return null;
            }
            byte[] payload;
            try (InputStream in = outer.getInputStream(entry)) {
                payload = readDex(in, (int) entry.getSize());
            }
            for (int i = 0; i < payload.length; i++) {
                byte b = payload[i];
                if (b == 1 || b == 2 || b == 5 || b == 6) payload[i] ^= 7;
            }
            try (java.util.zip.ZipInputStream in =
                    new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(payload))) {
                ZipEntry dex = in.getNextEntry();
                if (dex == null || !"classes.dex".equals(dex.getName())) return null;
                byte[] header = new byte[112];
                new java.io.DataInputStream(in).readFully(header);
                int size = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(32);
                if (size < header.length || size > MAX_DEX_BYTES) return null;
                byte[] bytes = java.util.Arrays.copyOf(header, size);
                new java.io.DataInputStream(in)
                        .readFully(bytes, header.length, size - header.length);
                if (in.read() != -1) return null;
                return findBinding(java.util.Collections.singletonList(new Dex(bytes)));
            }
        }
    }

    static Class<?> findPanClass(Object spider) throws IllegalAccessException {
        if (spider == null) return null;
        for (Class<?> type = spider.getClass(); type != null; type = type.getSuperclass()) {
            if (PAN.equals(type.getName())) return type;
            if (GUARD.equals(type.getName())) return wrappedPanClass(type, spider);
        }
        return null;
    }

    private static Class<?> wrappedPanClass(Class<?> guard, Object wrapper)
            throws IllegalAccessException {
        Class<?> pan = null;
        for (Field field : guard.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())
                    || !Spider.class.isAssignableFrom(field.getType())) {
                continue;
            }
            field.setAccessible(true);
            Object delegate = field.get(wrapper);
            if (delegate == null || delegate == wrapper) continue;
            Class<?> type = delegate.getClass();
            if (type.getClassLoader() == guard.getClassLoader()
                    || type.getClassLoader() == TvFtyQuarkSession.class.getClassLoader()) {
                continue;
            }
            while (type != null && !PAN.equals(type.getName())) type = type.getSuperclass();
            if (type == null) continue;
            if (pan != null) return null;
            pan = type;
        }
        return pan;
    }

    private static File delegateFile(Context context, ClassLoader loader) throws IOException {
        if (!(loader instanceof dalvik.system.DexClassLoader)) return null;
        File filesDir = context.getFilesDir();
        File dataDir = filesDir != null ? filesDir.getParentFile() : null;
        if (dataDir == null) return null;
        String dataPath = dataDir.getCanonicalPath() + File.separator;
        File matched = null;
        for (String path : dexLoaderPaths(loader.toString())) {
            File candidate = new File(path).getCanonicalFile();
            if (!candidate.getPath().startsWith(dataPath)
                    || !candidate.isFile()
                    || candidate.length() < 112
                    || candidate.length() > MAX_DEX_BYTES) {
                continue;
            }
            if (matched != null && !matched.equals(candidate)) return null;
            matched = candidate;
        }
        return matched;
    }

    static List<String> dexLoaderPaths(String description) {
        List<String> paths = new ArrayList<>();
        if (description == null) return paths;
        java.util.regex.Matcher matches = RX_DEX_ZIP_FILE.matcher(description);
        while (matches.find()) paths.add(matches.group(1));
        return paths;
    }

    private static boolean accountField(Field field) {
        int flags = field.getModifiers();
        return field.getType() == String.class
                && !Modifier.isStatic(flags)
                && !Modifier.isFinal(flags);
    }

    private static synchronized boolean applyAccount(
            Object account, Field web, Field mobile, String cookie, String ticket)
            throws IllegalAccessException {
        if (account == null) return false;
        RestoredAccount restored =
                new RestoredAccount(
                        web.getName(), mobile.getName(), sha256Hex(cookie), sha256Hex(ticket));
        RESTORED.put(account, restored);
        web.set(account, cookie);
        try {
            mobile.set(account, ticket);
        } catch (IllegalAccessException | RuntimeException failed) {
            restored.clearMatching(account);
            RESTORED.remove(account);
            throw failed;
        }
        return true;
    }

    private static synchronized void applyWebOnly(Object account, Field web, String cookie)
            throws IllegalAccessException {
        if (account == null) return;
        RESTORED.put(account, new RestoredAccount(web.getName(), "", sha256Hex(cookie), ""));
        web.set(account, cookie);
    }

    static synchronized void clearRestoredAccounts() {
        for (java.util.Map.Entry<Object, RestoredAccount> entry : RESTORED.entrySet()) {
            Object account = entry.getKey();
            if (account != null) entry.getValue().clearMatching(account);
        }
        RESTORED.clear();
    }

    private static final class RestoredAccount {
        private final String webName, mobileName, webDigest, mobileDigest;

        RestoredAccount(String webName, String mobileName, String webDigest, String mobileDigest) {
            this.webName = webName;
            this.mobileName = mobileName;
            this.webDigest = webDigest;
            this.mobileDigest = mobileDigest;
        }

        void clearMatching(Object account) {
            clearField(account, webName, webDigest);
            if (!mobileName.isEmpty() && !mobileDigest.isEmpty()) {
                clearField(account, mobileName, mobileDigest);
            }
        }

        private void clearField(Object account, String name, String digest) {
            try {
                Field field = account.getClass().getField(name);
                Object current = field.get(account);
                if (current instanceof String && digest.equals(sha256Hex((String) current))) {
                    field.set(account, "");
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
        }
    }

    static final class Binding {
        final String owner, factory, webField, mobileField;

        Binding(String owner, String factory, String webField, String mobileField) {
            this.owner = owner;
            this.factory = factory;
            this.webField = webField;
            this.mobileField = mobileField;
        }
    }

    static Binding find(File jar) throws IOException {
        if (jar == null || !jar.isFile()) return null;
        List<Dex> dexFiles = new ArrayList<>();
        try (InputStream header = new FileInputStream(jar)) {
            if (header.read() == 'd' && header.read() == 'e' && header.read() == 'x') {
                long size = jar.length();
                if (size < 112 || size > MAX_DEX_BYTES) return null;
                try (InputStream dex = new FileInputStream(jar)) {
                    dexFiles.add(new Dex(readDex(dex, (int) size)));
                }
                return findBinding(dexFiles);
            }
        }
        int total = 0;
        try (ZipFile archive = new ZipFile(jar)) {
            Enumeration<? extends ZipEntry> entries = archive.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!RX_DEX_ENTRY.matcher(entry.getName()).matches()) continue;
                if (dexFiles.size() == MAX_DEX_FILES
                        || entry.getSize() < 112
                        || entry.getSize() > MAX_DEX_BYTES - total) {
                    return null;
                }
                byte[] bytes;
                try (InputStream input = archive.getInputStream(entry)) {
                    bytes = readDex(input, (int) entry.getSize());
                }
                total += bytes.length;
                dexFiles.add(new Dex(bytes));
            }
        }
        return findBinding(dexFiles);
    }

    private static byte[] readDex(InputStream input, int size) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(size);
        byte[] buffer = new byte[8192];
        int left = size;
        while (left > 0) {
            int length = input.read(buffer, 0, Math.min(left, buffer.length));
            if (length <= 0) throw new IOException("Incomplete plugin DEX");
            output.write(buffer, 0, length);
            left -= length;
        }
        if (input.read() != -1) throw new IOException("Plugin DEX size changed");
        return output.toByteArray();
    }

    private static Binding findBinding(List<Dex> dexFiles) {
        Set<String> singletons = new HashSet<>();
        for (Dex dex : dexFiles) {
            dex.visitClass(
                    "L" + CLOUD.replace('.', '/') + ";",
                    (index, access, code) ->
                            dex.visitInstructions(
                                    code,
                                    (opcode, operand) -> {
                                        if (opcode != 0x71 && opcode != 0x77) return;
                                        String owner = dex.methodOwner(operand);
                                        if (owner.startsWith(MERGE_PREFIX)
                                                && dex.methodSignature(operand)
                                                        .equals("()" + owner)) {
                                            singletons.add(owner + dex.methodName(operand));
                                        }
                                    }));
        }
        if (singletons.size() != 1) return null;
        String singleton = singletons.iterator().next();
        int end = singleton.indexOf(';') + 1;
        String owner = singleton.substring(0, end);
        Set<String> webFields = new HashSet<>();
        Set<String> mobileFields = new HashSet<>();
        for (Dex dex : dexFiles) {
            dex.visitClass(
                    owner,
                    (index, access, code) -> {
                        String signature = dex.methodSignature(index);
                        boolean isStatic = (access & Modifier.STATIC) != 0;
                        Set<String> target = null;
                        if (!isStatic
                                && ("(Lokhttp3/Response;" + STRING + ")Z").equals(signature)) {
                            target = webFields;
                        } else if (isStatic
                                && signature.startsWith("(" + owner + STRING)
                                && signature.endsWith(")V")) {
                            target = mobileFields;
                        }
                        if (target == null) return;
                        final Set<String> fields = target;
                        dex.visitInstructions(
                                code,
                                (opcode, operand) -> {
                                    if (opcode == 0x5b
                                            && owner.equals(dex.fieldOwner(operand))
                                            && STRING.equals(dex.fieldType(operand))) {
                                        fields.add(dex.fieldName(operand));
                                    }
                                });
                    });
        }
        if (webFields.size() != 1 || mobileFields.size() != 1 || webFields.equals(mobileFields)) {
            return null;
        }
        return new Binding(
                owner.substring(1, end - 1).replace('/', '.'),
                singleton.substring(end),
                webFields.iterator().next(),
                mobileFields.iterator().next());
    }

    static String sha256Hex(String value) {
        if (value == null) return "";
        try {
            byte[] bytes =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
            return s.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private interface MethodVisitor {
        void visit(int index, int access, int code);
    }

    private interface InstructionVisitor {
        void visit(int opcode, int operand);
    }

    private static final class Dex {
        private final ByteBuffer bytes;

        Dex(byte[] input) throws IOException {
            bytes = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN);
            if (bytes.getInt(0) != 0x0a786564
                    || bytes.getInt(32) != input.length
                    || bytes.getInt(36) != 112
                    || bytes.getInt(40) != 0x12345678) {
                throw new IOException("Unsupported plugin DEX");
            }
        }

        private int item(int header, int index, int width) {
            int count = bytes.getInt(header);
            int offset = bytes.getInt(header + 4);
            long position = (long) offset + (long) index * width;
            if (index < 0 || index >= count || offset < 112 || position + width > bytes.limit()) {
                throw new IllegalArgumentException("Invalid DEX table");
            }
            return (int) position;
        }

        private int u16(int offset) {
            return bytes.getShort(offset) & 0xffff;
        }

        private String string(int index) {
            int[] cursor = {bytes.getInt(item(56, index, 4))};
            uleb(cursor);
            int start = cursor[0], end = start;
            while (bytes.get(end) != 0) end++;
            return new String(bytes.array(), start, end - start, StandardCharsets.UTF_8);
        }

        private String type(int index) {
            return string(bytes.getInt(item(64, index, 4)));
        }

        String methodOwner(int index) {
            return type(u16(item(88, index, 8)));
        }

        String methodName(int index) {
            return string(bytes.getInt(item(88, index, 8) + 4));
        }

        String fieldOwner(int index) {
            return type(u16(item(80, index, 8)));
        }

        String fieldType(int index) {
            return type(u16(item(80, index, 8) + 2));
        }

        String fieldName(int index) {
            return string(bytes.getInt(item(80, index, 8) + 4));
        }

        String methodSignature(int index) {
            int proto = item(72, u16(item(88, index, 8) + 2), 12);
            int parameters = bytes.getInt(proto + 8);
            StringBuilder result = new StringBuilder("(");
            if (parameters != 0) {
                int count = bytes.getInt(parameters);
                if (count < 0 || count > 255) {
                    throw new IllegalArgumentException("Invalid DEX prototype");
                }
                for (int i = 0; i < count; i++) {
                    result.append(type(u16(parameters + 4 + i * 2)));
                }
            }
            return result.append(')').append(type(bytes.getInt(proto + 4))).toString();
        }

        private int uleb(int[] cursor) {
            int value = 0;
            for (int shift = 0; shift <= 28; shift += 7) {
                int unit = bytes.get(cursor[0]++) & 0xff;
                value |= (unit & 0x7f) << shift;
                if ((unit & 0x80) == 0 && value >= 0) return value;
            }
            throw new IllegalArgumentException("Invalid DEX index");
        }

        void visitClass(String descriptor, MethodVisitor visitor) {
            int classes = bytes.getInt(96);
            for (int i = 0; i < classes; i++) {
                int row = item(96, i, 32);
                if (!descriptor.equals(type(bytes.getInt(row)))) continue;
                int position = bytes.getInt(row + 24);
                if (position == 0) return;
                int[] cursor = {position};
                int staticFields = uleb(cursor), instanceFields = uleb(cursor);
                int directMethods = uleb(cursor), virtualMethods = uleb(cursor);
                for (int n = 0; n < staticFields + instanceFields; n++) {
                    uleb(cursor);
                    uleb(cursor);
                }
                visitMethods(cursor, directMethods, visitor);
                visitMethods(cursor, virtualMethods, visitor);
                return;
            }
        }

        private void visitMethods(int[] cursor, int count, MethodVisitor visitor) {
            int index = 0;
            for (int i = 0; i < count; i++) {
                int delta = uleb(cursor);
                if (delta > Integer.MAX_VALUE - index) {
                    throw new IllegalArgumentException("Invalid DEX method");
                }
                index += delta;
                int access = uleb(cursor), code = uleb(cursor);
                if (code != 0) visitor.visit(index, access, code);
            }
        }

        void visitInstructions(int code, InstructionVisitor visitor) {
            int count = bytes.getInt(code + 12);
            int start = code + 16;
            if (count < 0 || start < 112 || (long) start + 2L * count > bytes.limit()) {
                throw new IllegalArgumentException("Invalid DEX code item");
            }
            for (int pc = 0; pc < count; ) {
                int offset = start + pc * 2, unit = u16(offset), opcode = unit & 0xff;
                int width = instructionWidth(opcode, unit, offset);
                if (width <= 0 || width > count - pc) {
                    throw new IllegalArgumentException("Invalid DEX opcode");
                }
                if (opcode == 0x71 || opcode == 0x77 || opcode == 0x5b) {
                    visitor.visit(opcode, u16(offset + 2));
                }
                pc += width;
            }
        }

        private int instructionWidth(int opcode, int unit, int offset) {
            if (opcode == 0 && unit != 0) {
                switch (unit) {
                    case 0x100:
                        return 4 + 2 * u16(offset + 2);
                    case 0x200:
                        return 2 + 4 * u16(offset + 2);
                    case 0x300:
                        long elements = bytes.getInt(offset + 4) & 0xffffffffL;
                        long length = 4 + (u16(offset + 2) * elements + 1) / 2;
                        return length > Integer.MAX_VALUE ? 0 : (int) length;
                    default:
                        return 0;
                }
            }
            if (opcode == 0x18) return 5;
            if (opcode == 0xfa || opcode == 0xfb) return 4;
            if (opcode == 0x03
                    || opcode == 0x06
                    || opcode == 0x09
                    || opcode == 0x14
                    || opcode == 0x17
                    || opcode == 0x1b
                    || (opcode >= 0x24 && opcode <= 0x26)
                    || (opcode >= 0x2a && opcode <= 0x2c)
                    || (opcode >= 0x6e && opcode <= 0x72)
                    || (opcode >= 0x74 && opcode <= 0x78)
                    || opcode == 0xfc
                    || opcode == 0xfd) {
                return 3;
            }
            if (opcode == 0x02
                    || opcode == 0x05
                    || opcode == 0x08
                    || opcode == 0x13
                    || opcode == 0x15
                    || opcode == 0x16
                    || opcode == 0x19
                    || opcode == 0x1a
                    || opcode == 0x1c
                    || opcode == 0x1f
                    || opcode == 0x20
                    || opcode == 0x22
                    || opcode == 0x23
                    || opcode == 0x29
                    || (opcode >= 0x2d && opcode <= 0x3d)
                    || (opcode >= 0x44 && opcode <= 0x6d)
                    || (opcode >= 0x90 && opcode <= 0xaf)
                    || (opcode >= 0xd0 && opcode <= 0xe2)
                    || opcode >= 0xfe) {
                return 2;
            }
            if (opcode <= 0x28
                    || (opcode >= 0x7b && opcode <= 0x8f)
                    || (opcode >= 0xb0 && opcode <= 0xcf)) {
                return 1;
            }
            return 0;
        }
    }
}
