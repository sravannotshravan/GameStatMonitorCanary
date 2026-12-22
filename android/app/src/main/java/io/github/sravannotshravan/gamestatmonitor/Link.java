package io.github.sravannotshravan.gamestatmonitor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The connection to the PC. Reconnects by itself until closed. The protocol is described in
 * src/phone.rs. Uses no Android classes, so it also runs on a PC for testing.
 */
final class Link implements Runnable {
    static final int VERSION = 1;
    static final int DEFAULT_PORT = 47810;
    private static final String LETTERS = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    /** The PC sends 4 messages a second, so this much silence means it is gone. */
    private static final int SILENCE_MS = 4000;
    private static final int MAX_LINE = 256 * 1024;

    enum State { CONNECTING, CONNECTED, LOST, WRONG_CODE }

    /** Called on the link's own thread. */
    interface Listener {
        void onState(State state, String why);

        void onMessage(String json);
    }

    private final String host;
    private final int port;
    private final String code;
    private final Listener listener;
    private volatile boolean closed;
    private Socket socket;

    Link(String address, String code, Listener listener) {
        int colon = address.indexOf(':');
        this.host = colon < 0 ? address : address.substring(0, colon);
        this.port = colon < 0 ? DEFAULT_PORT : Integer.parseInt(address.substring(colon + 1));
        this.code = code;
        this.listener = listener;
    }

    void start() {
        Thread t = new Thread(this, "pc-link");
        t.setDaemon(true);
        t.start();
    }

    void close() {
        synchronized (this) {
            closed = true;
            quietly(socket);
            notifyAll();
        }
    }

    @Override
    public void run() {
        int wait = 1000;
        listener.onState(State.CONNECTING, "");
        while (!closed) {
            String why;
            Socket s = new Socket();
            synchronized (this) {
                if (closed) return;
                socket = s;
            }
            boolean paired = false;
            try {
                s.connect(new InetSocketAddress(host, port), 4000);
                s.setSoTimeout(SILENCE_MS);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                String answer = pair(s, in);
                switch (answer) {
                    case "OK":
                        paired = true;
                        listener.onState(State.CONNECTED, "");
                        why = receive(in);
                        break;
                    case "NO code":
                        if (!closed) listener.onState(State.WRONG_CODE, "");
                        return; // asking again would get the same answer
                    case "NO version":
                        why = "The PC and this app have different versions. Update both";
                        break;
                    case "NO busy":
                        why = "Too many phones are connected to the PC";
                        break;
                    default:
                        why = "That address isn't Game Stat Monitor";
                }
            } catch (SocketTimeoutException e) {
                why = paired ? "The PC went quiet" : "No answer from the PC";
            } catch (IOException e) {
                why = paired ? "The connection dropped" : "Can't reach the PC";
            } catch (GeneralSecurityException e) {
                why = "This phone can't check the code";
            } finally {
                quietly(s);
            }
            if (closed) return;
            listener.onState(State.LOST, why);
            wait = paired ? 1000 : Math.min(wait * 2, 5000);
            synchronized (this) {
                try {
                    if (!closed) wait(wait);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    private String pair(Socket s, BufferedReader in) throws IOException, GeneralSecurityException {
        String hello = readLine(in);
        if (hello == null || !hello.startsWith("GSM")) return "";
        if (!hello.startsWith("GSM" + VERSION + " ")) return "NO version";
        String line = "GSM" + VERSION + " " + proof(code, hello.substring(hello.indexOf(' ') + 1)) + "\n";
        s.getOutputStream().write(line.getBytes(StandardCharsets.UTF_8));
        String answer = readLine(in);
        return answer == null ? "" : answer;
    }

    private String receive(BufferedReader in) throws IOException {
        for (String line; (line = readLine(in)) != null; ) {
            if (closed) break;
            listener.onMessage(line);
        }
        return "Game Stat Monitor closed or stopped sending";
    }

    /** Like BufferedReader.readLine, but gives up on endless lines. */
    private static String readLine(BufferedReader in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) >= 0; ) {
            if (c == '\n') return b.toString();
            if (b.length() >= MAX_LINE) throw new IOException("line too long");
            b.append((char) c);
        }
        return null;
    }

    private static void quietly(Socket s) {
        try {
            if (s != null) s.close();
        } catch (IOException ignored) {
            // It is gone either way.
        }
    }

    static String proof(String code, String nonce) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(code.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        StringBuilder hex = new StringBuilder();
        for (byte b : mac.doFinal(nonce.getBytes(StandardCharsets.UTF_8))) hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    /** The code without spaces, dashes or case, or null if it can't be one. */
    static String cleanCode(String typed) {
        String c = typed.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
        if (c.length() != 8) return null;
        for (int i = 0; i < c.length(); i++) if (LETTERS.indexOf(c.charAt(i)) < 0) return null;
        return c;
    }

    /** Address and code from the PC's QR code, or null if it is some other code. */
    static String[] fromQr(String text) {
        String[] p = text.split(":");
        if (p.length != 4 || !p[0].equals("GSM" + VERSION)) return null;
        String address = cleanAddress(p[1] + ":" + p[2]), code = cleanCode(p[3]);
        return address == null || code == null ? null : new String[] {address, code};
    }

    /** An IPv4 address, with an optional port, or null. */
    static String cleanAddress(String typed) {
        String a = typed.trim();
        if (!a.matches("\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?")) return null;
        String[] parts = a.split("[.:]");
        for (int i = 0; i < parts.length; i++) {
            int n = Integer.parseInt(parts[i]);
            if (n > (i < 4 ? 255 : 65535) || (i == 4 && n == 0)) return null;
        }
        return a;
    }
}
