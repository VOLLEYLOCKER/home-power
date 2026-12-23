package ua.home.gridguard;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Локальний (LAN, порт 6668) протокол Tuya 3.3 / 3.4 / 3.5 для розеток. Без хмари. */
public final class TuyaLan implements Closeable {
    public static final int PORT = 6668;
    public static int port = PORT; // змінюється лише в тестах
    private static final SecureRandom RND = new SecureRandom();

    private final Socket sock = new Socket();
    private InputStream in;
    private OutputStream out;
    private final String devId;
    private final byte[] realKey;
    private byte[] key;
    public final int version; // 33, 34, 35
    private int seq = 1;

    public TuyaLan(String ip, String devId, String localKey, int version, int connectMs) throws Exception {
        this.devId = devId;
        this.realKey = localKey.getBytes(StandardCharsets.UTF_8);
        this.key = realKey;
        this.version = version;
        TuyaLocal.bind(sock); // у розетки іти тільки через Wi-Fi, а не через мобільний інтернет
        sock.connect(new InetSocketAddress(ip, port), connectMs);
        sock.setSoTimeout(3000);
        sock.setTcpNoDelay(true);
        in = sock.getInputStream();
        out = sock.getOutputStream();
        if (version >= 34) negotiate();
    }

    @Override public void close() { try { sock.close(); } catch (Exception ignored) {} }

    // ---------------- публічне API ----------------

    /** Усі DPS пристрою: {"1":"true","19":"123",...} (значення як текст). */
    public Map<String, String> query() throws Exception {
        int cmd = version >= 34 ? 0x10 : 0x0a;
        String json = version >= 34 ? "{}" : "{\"gwId\":\"" + devId + "\",\"devId\":\"" + devId + "\",\"uid\":\"" + devId + "\",\"t\":\"" + (System.currentTimeMillis() / 1000) + "\"}";
        send(cmd, json.getBytes(StandardCharsets.UTF_8));
        long end = System.currentTimeMillis() + 3500;
        while (System.currentTimeMillis() < end) {
            Frame f = recv();
            String p = f.text;
            if (p != null && p.contains("\"dps\"")) return parseDps(p);
        }
        throw new IOException("немає відповіді на запит");
    }

    /** true — розетка прийняла команду. */
    public boolean setSwitch(String dp, boolean on) throws Exception {
        long t = System.currentTimeMillis() / 1000;
        String json;
        int cmd;
        if (version >= 34) {
            cmd = 0x0d;
            json = "{\"protocol\":5,\"t\":" + t + ",\"data\":{\"dps\":{\"" + dp + "\":" + on + "}}}";
        } else {
            cmd = 0x07;
            json = "{\"devId\":\"" + devId + "\",\"uid\":\"" + devId + "\",\"t\":\"" + t + "\",\"dps\":{\"" + dp + "\":" + on + "}}";
        }
        send(cmd, json.getBytes(StandardCharsets.UTF_8));
        long end = System.currentTimeMillis() + 3500;
        while (System.currentTimeMillis() < end) {
            Frame f = recv();
            if (f.cmd == 0x07 || f.cmd == 0x0d) { if (f.retcode == 0) return true; else throw new IOException("retcode " + f.retcode); }
            if (f.cmd == 0x08 && f.text != null && f.text.contains("\"" + dp + "\":" + on)) return true;
        }
        return false;
    }

    /** Ставить числовий параметр (наприклад, 9 — таймер у секундах). */
    public boolean setInt(String dp, int val) throws Exception {
        long t = System.currentTimeMillis() / 1000;
        String json; int cmd;
        if (version >= 34) { cmd = 0x0d; json = "{\"protocol\":5,\"t\":" + t + ",\"data\":{\"dps\":{\"" + dp + "\":" + val + "}}}"; }
        else { cmd = 0x07; json = "{\"devId\":\"" + devId + "\",\"uid\":\"" + devId + "\",\"t\":\"" + t + "\",\"dps\":{\"" + dp + "\":" + val + "}}"; }
        send(cmd, json.getBytes(StandardCharsets.UTF_8));
        long end = System.currentTimeMillis() + 3500;
        while (System.currentTimeMillis() < end) {
            Frame f = recv();
            if (f.cmd == 0x07 || f.cmd == 0x0d) { if (f.retcode == 0) return true; else throw new IOException("retcode " + f.retcode); }
            if (f.cmd == 0x08 && f.text != null && f.text.contains("\"" + dp + "\":" + val)) return true;
        }
        return false;
    }

    /** Довільний параметр, значення — готовий JSON. */
    public boolean setRaw(String dp, String raw) throws Exception {
        long t = System.currentTimeMillis() / 1000;
        String json; int cmd;
        if (version >= 34) { cmd = 0x0d; json = "{\"protocol\":5,\"t\":" + t + ",\"data\":{\"dps\":{\"" + dp + "\":" + raw + "}}}"; }
        else { cmd = 0x07; json = "{\"devId\":\"" + devId + "\",\"uid\":\"" + devId + "\",\"t\":\"" + t + "\",\"dps\":{\"" + dp + "\":" + raw + "}}"; }
        send(cmd, json.getBytes(StandardCharsets.UTF_8));
        long end = System.currentTimeMillis() + 3500;
        while (System.currentTimeMillis() < end) {
            Frame f = recv();
            if (f.cmd == 0x07 || f.cmd == 0x0d) { if (f.retcode == 0) return true; else throw new IOException("retcode " + f.retcode); }
            if (f.cmd == 0x08 && f.text != null && f.text.contains("\"" + dp + "\":" + raw)) return true;
        }
        return false;
    }

    static Map<String, String> parseDps(String json) {
        Map<String, String> m = new HashMap<>();
        int i = json.indexOf("\"dps\"");
        if (i < 0) return m;
        int b = json.indexOf('{', i);
        int e = json.indexOf('}', b);
        if (b < 0 || e < 0) return m;
        Matcher x = Pattern.compile("\"(\\d+)\"\\s*:\\s*(\"[^\"]*\"|-?[0-9.]+|true|false)").matcher(json.substring(b, e + 1));
        while (x.find()) m.put(x.group(1), x.group(2).replace("\"", ""));
        return m;
    }

    // ---------------- кадри ----------------

    static final class Frame { int cmd; int retcode; String text; byte[] raw; }

    private byte[] header() { byte[] h = new byte[15]; h[0] = '3'; h[1] = '.'; h[2] = (byte) ('0' + version % 10); return h; }

    private static boolean noHeaderCmd(int c) { return c == 0x0a || c == 0x10 || c == 0x12 || c == 0x09 || c == 3 || c == 4 || c == 5 || c == 0x40; }

    private void send(int cmd, byte[] payload) throws Exception {
        // на відкритому з'єднанні розетка могла раніше прислати свої повідомлення — відкидаємо їх, щоб не сплутати відповідь
        try { int n; byte[] junk = new byte[1024]; while ((n = in.available()) > 0) { if (in.read(junk, 0, Math.min(n, junk.length)) < 0) break; } } catch (IOException ignored) {}
        out.write(encode(cmd, payload));
        out.flush();
    }

    byte[] encode(int cmd, byte[] payload) throws Exception {
        return encode(cmd, payload, seq++, null);
    }

    /** iv != null лише для тестів. */
    byte[] encode(int cmd, byte[] payload, int sq, byte[] fixedIv) throws Exception {
        if (version >= 34 && !noHeaderCmd(cmd)) payload = cat(header(), payload);
        if (version >= 35) return pack6699(sq, cmd, payload, key, fixedIv);
        if (version >= 34) return pack55(sq, cmd, ecb(true, key, payload), key);
        byte[] enc = ecb(true, key, payload);
        if (!noHeaderCmd(cmd)) enc = cat(header(), enc);
        return pack55(sq, cmd, enc, null);
    }

    static byte[] pack55(int sq, int cmd, byte[] payload, byte[] hmacKey) throws Exception {
        int endLen = hmacKey != null ? 36 : 8;
        ByteBuffer b = ByteBuffer.allocate(16 + payload.length + endLen);
        b.putInt(0x000055AA).putInt(sq).putInt(cmd).putInt(payload.length + endLen).put(payload);
        byte[] head = new byte[16 + payload.length];
        System.arraycopy(b.array(), 0, head, 0, head.length);
        if (hmacKey != null) b.put(hmac(hmacKey, head));
        else { CRC32 c = new CRC32(); c.update(head); b.putInt((int) c.getValue()); }
        b.putInt(0x0000AA55);
        return b.array();
    }

    static byte[] pack6699(int sq, int cmd, byte[] payload, byte[] key, byte[] fixedIv) throws Exception {
        byte[] iv = fixedIv != null ? fixedIv : new byte[12];
        if (fixedIv == null) RND.nextBytes(iv);
        int len = payload.length + 16 + 12;
        ByteBuffer h = ByteBuffer.allocate(18);
        h.putInt(0x00006699).putShort((short) 0).putInt(sq).putInt(cmd).putInt(len);
        byte[] aad = new byte[14];
        System.arraycopy(h.array(), 4, aad, 0, 14);
        byte[] ct = gcm(true, key, iv, aad, payload); // шифртекст + тег
        ByteBuffer o = ByteBuffer.allocate(18 + 12 + ct.length + 4);
        o.put(h.array()).put(iv).put(ct).putInt(0x00009966);
        return o.array();
    }

    private Frame recv() throws Exception {
        byte[] h4 = readN(4);
        byte[] rest;
        Frame f = new Frame();
        int prefix = ByteBuffer.wrap(h4).getInt();
        if (prefix == 0x000055AA) {
            byte[] h = readN(12);
            ByteBuffer hb = ByteBuffer.wrap(h);
            hb.getInt(); f.cmd = hb.getInt(); int len = hb.getInt();
            if (len < 8 || len > 8192) throw new IOException("поганий кадр");
            byte[] body = readN(len);
            int endLen = version >= 34 ? 36 : 8;
            int retLen = 4;
            if (len < retLen + endLen) throw new IOException("короткий кадр");
            f.retcode = ByteBuffer.wrap(body, 0, 4).getInt();
            byte[] data = new byte[len - retLen - endLen];
            System.arraycopy(body, retLen, data, 0, data.length);
            f.raw = data;
            f.text = decodePayload55(data, f.cmd);
        } else if (prefix == 0x00006699) {
            byte[] h = readN(14);
            ByteBuffer hb = ByteBuffer.wrap(h);
            hb.getShort(); hb.getInt(); f.cmd = hb.getInt(); int len = hb.getInt();
            if (len < 28 || len > 8192) throw new IOException("поганий кадр 6699");
            byte[] body = readN(len + 4);
            byte[] aad = new byte[14];
            System.arraycopy(h4, 0, new byte[4], 0, 4);
            System.arraycopy(h, 0, aad, 0, 14);
            byte[] iv = new byte[12];
            System.arraycopy(body, 0, iv, 0, 12);
            byte[] ct = new byte[len - 12];
            System.arraycopy(body, 12, ct, 0, ct.length);
            byte[] pl = gcm(false, key, iv, aad, ct);
            int off = 0;
            if (pl.length >= 4 && pl[0] == 0 && pl[1] == 0 && pl[2] == 0 && pl[3] == 0 && (pl.length == 4 || pl.length == 52 || pl[4] == '{' || pl[4] == '3')) off = 4;
            byte[] data = new byte[pl.length - off];
            System.arraycopy(pl, off, data, 0, data.length);
            f.retcode = off == 4 ? 0 : 0;
            f.raw = data;
            f.text = textOf(data);
        } else throw new IOException("невідомий префікс");
        return f;
    }

    private String decodePayload55(byte[] data, int cmd) throws Exception {
        if (data.length == 0) return "";
        byte[] p = data;
        if (cmd == 4 || cmd == 5) { // відповідь узгодження — окремо
            return null;
        }
        if (version >= 34) {
            if (p.length % 16 != 0) return null;
            p = ecb(false, key, p);
        } else {
            if (p.length > 15 && p[0] == '3' && p[1] == '.') p = slice(p, 15);
            if (p.length % 16 != 0) return null;
            p = ecb(false, key, p);
        }
        return textOf(p);
    }

    private static String textOf(byte[] p) {
        if (p.length > 15 && p[0] == '3' && p[1] == '.') p = slice(p, 15);
        return new String(p, StandardCharsets.UTF_8);
    }

    private static byte[] slice(byte[] a, int from) { byte[] r = new byte[a.length - from]; System.arraycopy(a, from, r, 0, r.length); return r; }

    private byte[] readN(int n) throws IOException {
        byte[] b = new byte[n];
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) throw new IOException("з'єднання закрито");
            got += r;
        }
        return b;
    }

    // ---------------- узгодження сесії 3.4 / 3.5 ----------------

    private void negotiate() throws Exception {
        byte[] localNonce = new byte[16];
        RND.nextBytes(localNonce);
        key = realKey;
        send(3, localNonce);
        byte[] resp = readNegotiation();
        if (resp.length < 48) throw new IOException("узгодження: коротка відповідь");
        byte[] remoteNonce = new byte[16];
        System.arraycopy(resp, 0, remoteNonce, 0, 16);
        byte[] want = hmac(realKey, localNonce);
        for (int i = 0; i < 32; i++) if (want[i] != resp[16 + i]) throw new IOException("узгодження: невірний ключ");
        send(5, hmac(realKey, remoteNonce));
        key = sessionKey(realKey, localNonce, remoteNonce, version);
    }

    static byte[] sessionKey(byte[] realKey, byte[] localNonce, byte[] remoteNonce, int version) throws Exception {
        byte[] x = new byte[16];
        for (int i = 0; i < 16; i++) x[i] = (byte) (localNonce[i] ^ remoteNonce[i]);
        if (version == 34) return ecbNoPad(realKey, x);
        byte[] iv = new byte[12];
        System.arraycopy(localNonce, 0, iv, 0, 12);
        byte[] ct = gcm(true, realKey, iv, null, x);
        byte[] k = new byte[16];
        System.arraycopy(ct, 0, k, 0, 16);
        return k;
    }

    private byte[] readNegotiation() throws Exception {
        byte[] h4 = readN(4);
        int prefix = ByteBuffer.wrap(h4).getInt();
        if (prefix == 0x000055AA) {
            byte[] h = readN(12);
            ByteBuffer hb = ByteBuffer.wrap(h);
            hb.getInt(); int cmd = hb.getInt(); int len = hb.getInt();
            byte[] body = readN(len);
            if (cmd != 4) throw new IOException("узгодження: cmd " + cmd);
            int endLen = 36;
            byte[] data = new byte[len - 4 - endLen];
            System.arraycopy(body, 4, data, 0, data.length);
            return ecb(false, realKey, data);
        } else if (prefix == 0x00006699) {
            byte[] h = readN(14);
            ByteBuffer hb = ByteBuffer.wrap(h);
            hb.getShort(); hb.getInt(); int cmd = hb.getInt(); int len = hb.getInt();
            byte[] body = readN(len + 4);
            if (cmd != 4) throw new IOException("узгодження: cmd " + cmd);
            byte[] iv = new byte[12];
            System.arraycopy(body, 0, iv, 0, 12);
            byte[] ct = new byte[len - 12];
            System.arraycopy(body, 12, ct, 0, ct.length);
            byte[] pl = gcm(false, realKey, iv, h, ct);
            if (pl.length == 52) pl = slice(pl, 4);
            return pl;
        }
        throw new IOException("узгодження: невідомий префікс");
    }

    // ---------------- криптографія ----------------

    static byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }

    static byte[] ecb(boolean enc, byte[] key, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
        c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
        return c.doFinal(data);
    }

    static byte[] ecbNoPad(byte[] key, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
        return c.doFinal(data);
    }

    /** enc: повертає шифртекст+тег; dec: приймає шифртекст+тег. */
    static byte[] gcm(boolean enc, byte[] key, byte[] iv, byte[] aad, byte[] data) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
        if (aad != null) c.updateAAD(aad);
        return c.doFinal(data);
    }


    // ---------------- широкомовні пакети пристроїв (UDP 6666/6667) ----------------

    /** Розшифровує UDP-оголошення пристрою; повертає JSON або null. */
    public static String decryptBroadcast(byte[] d, int n) {
        try {
            byte[] udpKey = java.security.MessageDigest.getInstance("MD5").digest("yGAdlopoPVldABfn".getBytes(StandardCharsets.UTF_8));
            ByteBuffer b = ByteBuffer.wrap(d, 0, n);
            int prefix = b.getInt();
            if (prefix == 0x000055AA) {
                b.getInt(); b.getInt(); int len = b.getInt();
                if (len < 12 || 16 + len > n) return null;
                int off = 16, end = 16 + len - 8;
                if (end - off >= 4 && d[off] == 0 && d[off + 1] == 0 && d[off + 2] == 0 && d[off + 3] == 0) off += 4;
                byte[] mid = new byte[end - off];
                System.arraycopy(d, off, mid, 0, mid.length);
                if (mid.length > 0 && mid[0] == '{') return new String(mid, StandardCharsets.UTF_8);
                if (mid.length % 16 != 0) return null;
                return new String(ecb(false, udpKey, mid), StandardCharsets.UTF_8);
            } else if (prefix == 0x00006699) {
                b.getShort(); b.getInt(); b.getInt(); int len = b.getInt();
                if (18 + len + 4 > n || len < 28) return null;
                byte[] aad = new byte[14];
                System.arraycopy(d, 4, aad, 0, 14);
                byte[] iv = new byte[12];
                System.arraycopy(d, 18, iv, 0, 12);
                byte[] ct = new byte[len - 12];
                System.arraycopy(d, 30, ct, 0, ct.length);
                byte[] pl = gcm(false, udpKey, iv, aad, ct);
                int st = 0;
                while (st < pl.length && pl[st] != '{') st++;
                int en = pl.length;
                while (en > st && pl[en - 1] != '}') en--;
                if (en <= st) return null;
                return new String(pl, st, en - st, StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {}
        return null;
    }

    static byte[] cat(byte[] a, byte[] b) { byte[] r = new byte[a.length + b.length]; System.arraycopy(a, 0, r, 0, a.length); System.arraycopy(b, 0, r, a.length, b.length); return r; }
}
