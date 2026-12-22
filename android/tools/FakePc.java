import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Stands in for the PC while working on the app, with made-up numbers for a game called
 * "Example Game". Listens on this computer only: java android/tools/FakePc.java [game|blocked|idle]
 * Then connect the emulator to 10.0.2.2 with the code ABCD-2345.
 */
public class FakePc {
    static final String CODE = "ABCD2345";

    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "game";
        try (ServerSocket server = new ServerSocket(47810, 4, InetAddress.getLoopbackAddress())) {
            System.out.println("Ready: " + mode);
            while (true) {
                Socket s = server.accept();
                Thread t = new Thread(() -> {
                    try (s) {
                        serve(s, mode);
                    } catch (Exception e) {
                        System.out.println("Phone left: " + e.getMessage());
                    }
                });
                t.setDaemon(true);
                t.start();
            }
        }
    }

    static void serve(Socket s, String mode) throws Exception {
        byte[] random = new byte[16];
        new java.security.SecureRandom().nextBytes(random);
        String nonce = HexFormat.of().formatHex(random);
        OutputStream out = s.getOutputStream();
        send(out, "GSM1 " + nonce);
        String answer = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(CODE.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        boolean ok = ("GSM1 " + HexFormat.of().formatHex(mac.doFinal(nonce.getBytes(StandardCharsets.UTF_8)))).equals(answer);
        send(out, ok ? "OK" : "NO code");
        System.out.println(ok ? "Phone paired" : "Wrong code");
        if (ok) send(out, icon());
        for (int i = 0; ok; i++) {
            send(out, message(mode, i));
            Thread.sleep(250);
        }
    }

    static void send(OutputStream out, String line) throws IOException {
        out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
    }

    /** A plain orange circle. */
    static String icon() {
        int size = 96;
        byte[] px = new byte[size * size * 4];
        for (int i = 0; i < size * size; i++) {
            double x = i % size - 47.5, y = i / size - 47.5;
            if (x * x + y * y < 44 * 44) System.arraycopy(new byte[] {(byte) 255, (byte) 138, 61, (byte) 255}, 0, px, i * 4, 4);
        }
        return "{\"v\":1,\"icon\":{\"game\":\"Example Game\",\"size\":" + size + ",\"rgba\":\"" + java.util.Base64.getEncoder().encodeToString(px) + "\"}}";
    }

    static String message(String mode, int i) {
        boolean game = !mode.equals("idle"), frames = mode.equals("game");
        double wave = Math.sin(i / 14.0), fps = 118 + 9 * wave;
        StringBuilder f = new StringBuilder();
        for (int k = 0; frames && k < fps / 4; k++) {
            double ms = 1000 / fps + Math.random() * 1.4 - 0.7 + (Math.random() < 0.004 ? 9 : 0);
            f.append(k > 0 ? "," : "").append(n(ms));
        }
        String none = game ? "FPS capture blocked. Anti-cheat: Example" : "No game running";
        return "{\"v\":1,\"time\":\"20:45\",\"game\":" + (game ? "{\"title\":\"Example Game\",\"seconds\":" + (i / 4 + 754) + "}" : "null") + ",\"readings\":{"
                + (frames ? r("fps", fps, 0, "PresentMon") + r("low1", fps * 0.78, 0, "") + r("low01", fps * 0.61, 0, "") + r("frame_time", 1000 / fps, 0, "") + r("latency", 21 + 2 * wave, 0, "")
                        : none("fps", none) + none("low1", none) + none("low01", none) + none("frame_time", none) + none("latency", none))
                + r("gpu_load", game ? 94 + 4 * wave : 6, 100, "In use: Example GPU").replace("\"note\"", "\"brand\":\"nvidia\",\"note\"")
                + (mode.equals("blocked") ? none("gpu_temp", "No sensor for the Example GPU yet") + none("gpu_power", "No sensor for the Example GPU yet")
                        : r("gpu_temp", 68 + 3 * wave, 0, "Fan 52%") + r("gpu_power", 88 + 6 * wave, 115, "of 115 W limit"))
                + r("vram", 6.1 + 0.1 * wave, 8, "of 8 GB")
                + r("cpu_load", 41 + 12 * Math.sin(i / 5.0), 100, "Example CPU").replace("\"note\"", "\"brand\":\"amd\",\"note\"")
                + r("cpu_temp", 74 + 4 * wave, 0, "CPU sensor via LibreHardwareMonitor")
                + r("ram", 17.4 + 0.2 * wave, 32, "of 32 GB").replaceAll(",$", "")
                + "},\"frames\":[" + f + "]}";
    }

    static String r(String id, double v, double max, String note) {
        return "\"" + id + "\":{\"value\":" + n(v) + (max > 0 ? ",\"max\":" + n(max) : "") + ",\"note\":\"" + note + "\"},";
    }

    static String none(String id, String why) {
        return "\"" + id + "\":{\"value\":null,\"note\":\"" + why + "\"},";
    }

    static String n(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
