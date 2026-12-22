package com.gathin.tvhome;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.RSAKeyGenParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;
import javax.crypto.Cipher;

/**
 * A minimal client for this TV's own adbd on 127.0.0.1:5555, for the two things an app is not allowed to do on
 * current firmware: stop another app's background processes ({@code am kill}) and keep Android's cached-process
 * limit ({@code device_config}), and for the fork's "Set up this TV" (SetupActivity), the steps of
 * build-and-install.sh and tools/disable.sh. Only the fixed commands below can be sent, with every name checked
 * first: there is no general shell method.
 *
 * Needs network debugging left on. The first connection shows the TV's "Allow USB debugging?" prompt for this
 * app's own key, kept in the app's private files. Based on SferaDev/android-tv's SelfAdb (MIT).
 */
final class SelfAdb implements Closeable {
    private static final int PORT = 5555;
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            CLSE = 0x45534c43, WRTE = 0x45545257;
    private static final int VERSION = 0x01000000;
    private static final int MAX_DATA = 4096;
    private static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;
    private static final int KEY_BITS = 2048;
    private static final int IO_TIMEOUT_MS = 5000;
    private static final int SHELL_TIMEOUT_MS = 30000;
    /** A package name and nothing else, so no name can add shell syntax to a command. */
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");

    /** Thrown when this app's key is not allowed yet and asking was not wanted. */
    static final class NotAllowed extends IOException {
        NotAllowed() {
            super("adb key not allowed yet");
        }
    }

    /** PKCS#1 v1.5 type 1 padding and the SHA-1 DigestInfo prefix: adbd verifies the token as a SHA-1 digest. */
    private static final byte[] SIGNATURE_PREFIX;
    static {
        byte[] digestInfo = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};
        SIGNATURE_PREFIX = new byte[KEY_BITS / 8 - 20];
        Arrays.fill(SIGNATURE_PREFIX, (byte) 0xff);
        SIGNATURE_PREFIX[0] = 0x00;
        SIGNATURE_PREFIX[1] = 0x01;
        SIGNATURE_PREFIX[SIGNATURE_PREFIX.length - digestInfo.length - 1] = 0x00;
        System.arraycopy(digestInfo, 0, SIGNATURE_PREFIX, SIGNATURE_PREFIX.length - digestInfo.length, digestInfo.length);
    }

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private int nextLocalId = 1;

    private SelfAdb(Socket socket) throws IOException {
        this.socket = socket;
        in = new DataInputStream(socket.getInputStream());
        out = socket.getOutputStream();
    }

    /**
     * Connects with the app's key. With {@code onPrompt} null an untrusted key fails with {@link NotAllowed} instead
     * of putting the "Allow USB debugging?" prompt on screen; otherwise onPrompt runs and the answer is awaited
     * for up to promptTimeoutMs.
     */
    static SelfAdb connect(Context ctx, int promptTimeoutMs, Runnable onPrompt)
            throws IOException, GeneralSecurityException {
        KeyPair keys = loadOrCreateKey(new File(ctx.getApplicationContext().getFilesDir(), "adbkey"));
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress("127.0.0.1", PORT), IO_TIMEOUT_MS);
        socket.setSoTimeout(IO_TIMEOUT_MS);
        SelfAdb adb = new SelfAdb(socket);
        try {
            adb.handshake(keys, promptTimeoutMs, onPrompt);
            return adb;
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            adb.close();
            throw e;
        }
    }

    /** Every process as "UID NAME" lines, no header. */
    String processes() throws IOException {
        return shell("ps -A -o UID=,NAME=");
    }

    /** The resumed-activity lines of the activity manager, the app on screen first. */
    String resumedActivities() throws IOException {
        return shell("dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' | head -3");
    }

    /**
     * {@code am force-stop} for each listed package, in one shell command. A package whose name is not a plain
     * package name is skipped, never put in the command. Returns how many were stopped.
     */
    int forceStop(List<String> packages) throws IOException {
        StringBuilder cmd = new StringBuilder();
        int count = 0;
        for (String p : packages) {
            if (!PACKAGE.matcher(p).matches()) continue;
            cmd.append("am force-stop ").append(p).append("; ");
            count++;
        }
        if (count == 0) return 0;
        if (!shell(cmd + "echo FORCE-STOP-DONE").contains("FORCE-STOP-DONE")) {
            throw new IOException("force-stop did not finish");
        }
        return count;
    }

    /** Android's limit of cached background processes; Play services' config sync can drop it, so it is reapplied. */
    void ensureCacheLimit(int limit) throws IOException {
        if (limit <= 0) return;
        String now = shell("device_config get activity_manager max_cached_processes").trim();
        if (!now.equals(String.valueOf(limit))) {
            shell("device_config put activity_manager max_cached_processes " + limit);
        }
    }

    /**
     * Android 13+ suppresses a background app's toasts unless it may post notifications, which apps targeting 33+
     * only get by a runtime grant; adb can give it, so the "Free up memory" toast shows over the app on screen.
     */
    void grantNotifications(String pkg) throws IOException {
        if (PACKAGE.matcher(pkg).matches()) shell("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS");
    }

    // ---- Set up this TV (SetupActivity): each command is fixed text plus names checked against PACKAGE/COMPONENT.

    /** A package/class component, as Android prints it, or the shorthand package/.Class. */
    private static final Pattern COMPONENT = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+/"
            + "\\.?[A-Za-z][A-Za-z0-9_$]*(\\.[A-Za-z0-9_$]+)*");
    private static final String HOME_INTENT = "-a android.intent.action.MAIN -c android.intent.category.HOME";
    /** The only permissions the setup grants. */
    private static final List<String> GRANTABLE = Arrays.asList("android.permission.POST_NOTIFICATIONS",
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.ACCESS_FINE_LOCATION");
    /** Where the undo record is copied, so it outlives an uninstall of the launcher. */
    static final String SHARED_RECORD = "/sdcard/Download/cleanyourtv-undo.txt";

    static boolean isPackage(String s) {
        return s != null && PACKAGE.matcher(s).matches();
    }

    /** `pm list packages` for user 0: enabled ones with enabled, else the disabled ones. */
    String packages(boolean enabled) throws IOException {
        return shell("pm list packages --user 0 " + (enabled ? "-e" : "-d"));
    }

    /** The component Home resolves to now ("android/..." for the chooser), last line of the brief answer. */
    String homeActivity() throws IOException {
        return shell("cmd package resolve-activity --brief " + HOME_INTENT + " | tail -n 1").trim();
    }

    /** One package's own Home activity, or an empty answer. */
    String homeActivityOf(String pkg) throws IOException {
        if (!isPackage(pkg)) return "";
        return shell("cmd package resolve-activity --brief " + HOME_INTENT + " " + pkg + " | tail -n 1").trim();
    }

    /** Every package/activity that answers Home, as `query-activities --brief` prints them. */
    String homeClaimants() throws IOException {
        return shell("cmd package query-activities --brief " + HOME_INTENT);
    }

    /** Sets the Home preference; true when the package manager answered Success. */
    boolean setHome(String component) throws IOException {
        if (component == null || !COMPONENT.matcher(component).matches()) return false;
        return shell("cmd package set-home-activity --user 0 " + component).contains("Success");
    }

    /** `pm disable-user` for user 0; true when pm reports the new state. Never uninstalls. */
    boolean disable(String pkg) throws IOException {
        if (!isPackage(pkg)) return false;
        return shell("pm disable-user --user 0 " + pkg).contains("disabled-user");
    }

    boolean enable(String pkg) throws IOException {
        if (!isPackage(pkg)) return false;
        return shell("pm enable --user 0 " + pkg).contains("enabled");
    }

    void grant(String pkg, String permission) throws IOException {
        if (isPackage(pkg) && GRANTABLE.contains(permission)) shell("pm grant " + pkg + " " + permission);
    }

    /**
     * Adds one of this app's accessibility services to the enabled list, keeping the others, as
     * build-and-install.sh's enable_service does (with TCL's AUTO_START app-op). Already listed: left as it is.
     */
    boolean enableAccessibility(String pkg, String service) throws IOException {
        if (!isPackage(pkg) || service == null || !COMPONENT.matcher(service).matches()) return false;
        String out = shell("cmd appops set " + pkg + " AUTO_START allow 2>/dev/null; cmd appops set " + pkg
                + " APP_AUTO_START allow 2>/dev/null; appops write-settings 2>/dev/null;"
                + " s=$(settings get secure enabled_accessibility_services); case \"$s\" in *" + service + "*) ;;"
                + " null|'') settings put secure enabled_accessibility_services " + service + " ;;"
                + " *) settings put secure enabled_accessibility_services \"$s:" + service + "\" ;; esac;"
                + " settings put secure accessibility_enabled 1; echo SERVICE-ON");
        return out.contains("SERVICE-ON");
    }

    /** The cname= owners of the saved Wi-Fi networks (setupwraith deletes its own when disabled). */
    String wifiOwners() throws IOException {
        return shell("dumpsys wifi | grep -o 'cname=[^ ]*' | sort -u; echo WIFI-READ");
    }

    /** Number of Android users: launcherx's guard for com.smartdevice.global.service (#2973). */
    int users() throws IOException {
        String out = shell("pm list users");
        int n = 0;
        for (int i = out.indexOf("UserInfo{"); i >= 0; i = out.indexOf("UserInfo{", i + 1)) n++;
        return n;
    }

    /**
     * Per package one line: "hw pkg" when its dump names TV_INPUT_HARDWARE (the layer under the HDMI inputs, #321),
     * "ok pkg" when the dump was read and does not, "unchecked pkg" otherwise. One line each keeps data flowing, so a
     * long list does not run into the read timeout.
     */
    String inputDrivers(List<String> packages) throws IOException {
        StringBuilder names = new StringBuilder();
        for (String p : packages) if (isPackage(p)) names.append(p).append(' ');
        if (names.length() == 0) return "";
        return shell("for p in " + names + "; do d=$(dumpsys package $p 2>/dev/null); case \"$d\" in"
                + " *TV_INPUT_HARDWARE*) echo \"hw $p\";; *\"Package [$p]\"*) echo \"ok $p\";;"
                + " *) echo \"unchecked $p\";; esac; done; echo INPUTS-READ");
    }

    /** The apps that open a TV input (channel VIEW) and Settings, split by a "==" line. */
    String handlers() throws IOException {
        return shell("cmd package query-activities --brief -a android.intent.action.VIEW"
                + " -t vnd.android.cursor.item/channel 2>/dev/null; echo ==;"
                + " cmd package query-activities --brief -a android.settings.SETTINGS 2>/dev/null; true");
    }

    /**
     * Writes the undo record (Setup.record lines) to SHARED_RECORD as a list tools/restore.sh takes: one package per
     * line, the handed-over launcher also as a "# stock" comment. True when it was written.
     */
    boolean writeSharedRecord(List<String> lines) throws IOException {
        StringBuilder cmd = new StringBuilder("mkdir -p /sdcard/Download && printf '%s\\n'"
                + " '# cleanyourtv-freemem: switched off by Set up this TV. Undo: tools/restore.sh <this file>'");
        for (String line : lines) {
            String[] w = line.split(" ");
            if (w.length != 2 || !(w[0].equals("stock") || w[0].equals("pkg")) || !isPackage(w[1])) continue;
            if (w[0].equals("stock")) cmd.append(" '# stock ").append(w[1]).append('\'');
            cmd.append(" '").append(w[1]).append('\'');
        }
        return shell(cmd + " > " + SHARED_RECORD + " && echo RECORD-OK").contains("RECORD-OK");
    }

    private void handshake(KeyPair keys, int promptTimeoutMs, Runnable onPrompt)
            throws IOException, GeneralSecurityException {
        send(CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
        boolean signed = false, offeredKey = false;
        while (true) {
            Message m = read();
            if (m.command == CNXN) {
                socket.setSoTimeout(SHELL_TIMEOUT_MS);
                return;
            }
            if (m.command != AUTH || m.arg0 != AUTH_TOKEN) throw new IOException("unexpected adb message " + m.command);
            if (!signed) {
                send(AUTH, AUTH_SIGNATURE, 0, sign(keys.getPrivate(), m.data));
                signed = true;
            } else if (!offeredKey) {
                if (onPrompt == null) throw new NotAllowed();
                // The key is not trusted yet: offer it, and adbd asks on screen.
                send(AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyLine((RSAPublicKey) keys.getPublic()));
                offeredKey = true;
                onPrompt.run();
                socket.setSoTimeout(promptTimeoutMs);
            } else {
                throw new NotAllowed();
            }
        }
    }

    /** One shell command, built only by the methods above. */
    private String shell(String command) throws IOException {
        int localId = nextLocalId++;
        send(OPEN, localId, 0, ("shell:" + command + "\0").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        int remoteId = 0;
        while (true) {
            Message m = read();
            if (m.arg1 != localId) continue;
            if (m.command == OKAY) {
                remoteId = m.arg0;
            } else if (m.command == WRTE) {
                output.write(m.data);
                send(OKAY, localId, m.arg0, new byte[0]);
            } else if (m.command == CLSE) {
                if (remoteId != 0) send(CLSE, localId, remoteId, new byte[0]);
                return output.toString("UTF-8");
            }
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static final class Message {
        final int command, arg0, arg1;
        final byte[] data;

        Message(int command, int arg0, int arg1, byte[] data) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.data = data;
        }
    }

    private void send(int command, int arg0, int arg1, byte[] data) throws IOException {
        int checksum = 0;
        for (byte b : data) checksum += b & 0xff;
        ByteBuffer buf = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(checksum).putInt(~command);
        buf.put(data);
        out.write(buf.array());
        out.flush();
    }

    private Message read() throws IOException {
        byte[] header = new byte[24];
        in.readFully(header);
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = buf.getInt(), arg0 = buf.getInt(), arg1 = buf.getInt(), length = buf.getInt();
        buf.getInt();   // checksum, not checked from protocol version 0x01000001 on
        if (buf.getInt() != ~command) throw new IOException("bad adb message header");
        if (length < 0 || length > 1024 * 1024) throw new IOException("bad adb message length");
        byte[] data = new byte[length];
        in.readFully(data);
        return new Message(command, arg0, arg1, data);
    }

    /** The token signed the way adbd checks it: RSA over the padded SHA-1 DigestInfo with the token as the digest. */
    private static byte[] sign(PrivateKey key, byte[] token) throws GeneralSecurityException {
        Cipher rsa = Cipher.getInstance("RSA/ECB/NoPadding");
        rsa.init(Cipher.ENCRYPT_MODE, key);
        byte[] padded = Arrays.copyOf(SIGNATURE_PREFIX, SIGNATURE_PREFIX.length + token.length);
        System.arraycopy(token, 0, padded, SIGNATURE_PREFIX.length, token.length);
        return rsa.doFinal(padded);
    }

    /** The public key in adbd's format (Android's mincrypt RSAPublicKey, base64) plus a name, NUL-terminated. */
    private static byte[] publicKeyLine(RSAPublicKey key) {
        BigInteger n = key.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger rr = BigInteger.ONE.shiftLeft(KEY_BITS).modPow(BigInteger.valueOf(2), n);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate();
        int words = KEY_BITS / 32;
        ByteBuffer buf = ByteBuffer.allocate(4 * (3 + 2 * words)).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(words).putInt(n0inv.intValue());
        for (int i = 0; i < words; i++) buf.putInt(n.shiftRight(32 * i).intValue());
        for (int i = 0; i < words; i++) buf.putInt(rr.shiftRight(32 * i).intValue());
        buf.putInt(key.getPublicExponent().intValue());
        String line = Base64.getEncoder().encodeToString(buf.array()) + " tvhome@launcher\0";
        return line.getBytes(StandardCharsets.UTF_8);
    }

    private static KeyPair loadOrCreateKey(File file) throws IOException, GeneralSecurityException {
        KeyFactory factory = KeyFactory.getInstance("RSA");
        if (file.exists()) {
            // Android's provider may hand back a key without its CRT parts, so the public exponent can't always be
            // read back: use it when present, otherwise F4 (65537), the exponent KeyPairGenerator uses by default.
            PrivateKey priv = factory.generatePrivate(new PKCS8EncodedKeySpec(Files.readAllBytes(file.toPath())));
            BigInteger modulus = ((RSAPrivateKey) priv).getModulus();
            BigInteger exponent = priv instanceof RSAPrivateCrtKey
                    ? ((RSAPrivateCrtKey) priv).getPublicExponent() : RSAKeyGenParameterSpec.F4;
            return new KeyPair(factory.generatePublic(new RSAPublicKeySpec(modulus, exponent)), priv);
        }
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(new RSAKeyGenParameterSpec(KEY_BITS, RSAKeyGenParameterSpec.F4));
        KeyPair keys = gen.generateKeyPair();
        Files.write(file.toPath(), keys.getPrivate().getEncoded());
        return keys;
    }
}
