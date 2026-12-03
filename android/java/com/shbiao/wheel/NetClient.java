package com.shbiao.wheel;

import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * UDP 客户端：60Hz 发送输入包，接收 PC 反馈（含力反馈震动与 RTT），
 * 未连接时广播发现包自动找 PC。
 */
public final class NetClient {

    private static final String TAG = "NetClient";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public interface Listener {
        /** 弹出提示（可空实现） */
        void onToast(String msg);

        /** 发现了一台 PC */
        void onPeer(String name, String ip);

        /** 连接状态变化 */
        void onLink(boolean connected);
    }

    // ---- 由 UI 线程写入 ----
    public volatile int steer;      // -32767..32767
    public volatile int throttle;   // 0..1000
    public volatile int brake;      // 0..1000
    public volatile int buttons;
    /** 快捷键位图（对应 Proto.KEY_*） */
    public volatile int keys;
    /** 鼠标相对位移（每帧累计，发送后清零） */
    public volatile int mouseDx;
    public volatile int mouseDy;
    /** 鼠标按键位图（Proto.MOUSE_LEFT / MOUSE_RIGHT） */
    public volatile int mouseButtons;

    // ---- 由网络线程写入，UI 读取 ----
    private volatile int rumbleL;
    private volatile int rumbleR;
    private volatile int rtt;
    private volatile boolean padOk;
    private volatile boolean fallback;
    private volatile boolean connected;
    private volatile String peerName = "";
    private volatile String peerIp = "";
    private volatile int peerPort = Proto.DEFAULT_PORT;
    private volatile long lastFeedbackAt;

    private volatile boolean running;
    private volatile boolean targetAuto;
    private volatile InetAddress target;
    private volatile int sendPort = Proto.DEFAULT_PORT;
    private volatile int sendHz = 60;

    private DatagramSocket socket;
    private Thread senderThread;
    private Thread receiverThread;
    private Listener listener;
    private volatile int seq;
    private volatile int lastEchoMs;

    private List<InetAddress> broadcastCache = new ArrayList<InetAddress>();
    private long broadcastCacheAt;

    // ------------------------------------------------------------------

    public void start(Prefs p, Listener l) {
        stop();
        listener = l;
        sendPort = p.port;
        sendHz = p.sendHz;
        running = true;
        connected = false;
        lastFeedbackAt = 0;
        target = null;
        targetAuto = false;
        peerName = "";
        peerIp = "";
        steer = 0;
        throttle = 0;
        brake = 0;
        buttons = 0;
        seq = 0;

        if (p.host != null && p.host.trim().length() > 0) {
            setTarget(p.host.trim(), p.port, false);
        }

        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            socket.setSoTimeout(200);
        } catch (Exception e) {
            Log.e(TAG, "创建 UDP socket 失败", e);
            running = false;
            if (listener != null) listener.onToast("网络初始化失败：" + e.getMessage());
            return;
        }

        senderThread = new Thread(new Runnable() {
            @Override
            public void run() {
                sendLoop();
            }
        }, "wheel-sender");
        senderThread.setDaemon(true);
        senderThread.start();

        receiverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                recvLoop();
            }
        }, "wheel-recv");
        receiverThread.setDaemon(true);
        receiverThread.start();
    }

    public void stop() {
        running = false;
        DatagramSocket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
        Thread t1 = senderThread;
        Thread t2 = receiverThread;
        senderThread = null;
        receiverThread = null;
        if (t1 != null) {
            try {
                t1.join(400);
            } catch (InterruptedException ignored) {
            }
        }
        if (t2 != null) {
            try {
                t2.join(400);
            } catch (InterruptedException ignored) {
            }
        }
        connected = false;
    }

    /** 全零输入（退出、切后台时补发，避免 PC 端油门卡住） */
    public void zero() {
        steer = 0;
        throttle = 0;
        brake = 0;
        buttons = 0;
    }

    /** 手动指定 PC 地址；ip 为空则回到自动发现 */
    public void setTarget(String ip, int port, boolean auto) {
        targetAuto = auto;
        sendPort = port;
        if (ip == null || ip.trim().length() == 0) {
            target = null;
            peerName = "";
            peerIp = "";
            targetAuto = false;
            return;
        }
        try {
            target = InetAddress.getByName(ip.trim());
            peerIp = ip.trim();
        } catch (UnknownHostException e) {
            target = null;
            if (listener != null) listener.onToast("地址无效：" + ip);
        }
    }

    public boolean isConnected() {
        return connected && SystemClock.elapsedRealtime() - lastFeedbackAt < 2500;
    }

    public int getRtt() {
        return rtt;
    }

    public int getRumble() {
        return Math.max(rumbleL, rumbleR);
    }

    public boolean isPadOk() {
        return padOk;
    }

    public boolean isFallback() {
        return fallback;
    }

    public String getPeerLabel() {
        String name = peerName;
        String ip = peerIp;
        if (ip.length() == 0) return "";
        if (name.length() == 0) return ip + ":" + peerPort;
        return name + " (" + ip + ")";
    }

    public int getPeerPort() {
        return peerPort;
    }

    public String getPeerIp() {
        return peerIp;
    }

    // ------------------------------------------------------------------

    private void sendLoop() {
        long periodNs = 1000000000L / Math.max(10, sendHz);
        long next = System.nanoTime();
        long lastDisc = 0;
        long lastHeard = SystemClock.elapsedRealtime();

        while (running) {
            DatagramSocket s = socket;
            if (s == null) break;
            try {
                InetAddress dst = target;
                if (dst != null) {
                    byte[] pkt = Proto.buildInput(seq++,
                            Proto.clamp(steer, -32767, 32767),
                            Proto.clamp(throttle, 0, 1000),
                            Proto.clamp(brake, 0, 1000),
                            buttons,
                            keys,
                            mouseDx,
                            mouseDy,
                            mouseButtons,
                            (int) SystemClock.elapsedRealtime());
                    s.send(new DatagramPacket(pkt, pkt.length, dst, sendPort));
                }

                long nowMs = SystemClock.elapsedRealtime();
                // 自动发现：没有目标，或自动目标已断开 3 秒
                boolean needDisc = (target == null) || (targetAuto && !isConnected());
                if (needDisc && nowMs - lastDisc > 1200) {
                    lastDisc = nowMs;
                    sendDiscovery(s);
                }
                // 自动发现的目标连续 4 秒无反馈则丢弃，重新搜
                if (targetAuto && dst != null && nowMs - lastHeard > 4000) {
                    target = null;
                    peerName = "";
                }
                if (connected) lastHeard = SystemClock.elapsedRealtime();
            } catch (Exception e) {
                if (!running) break;
                Log.w(TAG, "发送失败: " + e.getMessage());
            }

            next += periodNs;
            long sleep = next - System.nanoTime();
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep / 1000000L, (int) (sleep % 1000000L));
                } catch (InterruptedException e) {
                    break;
                }
            } else if (sleep < -30000000L) {
                next = System.nanoTime();
            }
        }
    }

    private void sendDiscovery(DatagramSocket s) {
        byte[] p = Proto.MAGIC_DISC;
        try {
            s.send(new DatagramPacket(p, p.length, InetAddress.getByName("255.255.255.255"), sendPort));
        } catch (Exception ignored) {
        }
        for (InetAddress b : broadcastAddresses()) {
            try {
                s.send(new DatagramPacket(p, p.length, b, sendPort));
            } catch (Exception ignored) {
            }
        }
    }

    private List<InetAddress> broadcastAddresses() {
        long now = SystemClock.elapsedRealtime();
        if (now - broadcastCacheAt < 15000 && !broadcastCache.isEmpty()) {
            return broadcastCache;
        }
        List<InetAddress> list = new ArrayList<InetAddress>();
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs != null && ifs.hasMoreElements()) {
                NetworkInterface ni = ifs.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    InetAddress b = ia.getBroadcast();
                    if (b != null && b instanceof Inet4Address) list.add(b);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "枚举网卡失败: " + e.getMessage());
        }
        broadcastCache = list;
        broadcastCacheAt = now;
        return list;
    }

    private void recvLoop() {
        byte[] buf = new byte[128];
        DatagramPacket dp = new DatagramPacket(buf, buf.length);
        while (running) {
            DatagramSocket s = socket;
            if (s == null) break;
            try {
                dp.setLength(buf.length);
                s.receive(dp);
                handle(dp);
            } catch (SocketTimeoutException ignored) {
            } catch (IOException e) {
                if (!running) break;
            } catch (Exception e) {
                Log.w(TAG, "收包异常: " + e.getMessage());
            }
        }
    }

    private void handle(DatagramPacket dp) {
        byte[] d = dp.getData();
        int len = dp.getLength();
        if (Proto.matches(d, len, Proto.MAGIC_FB) && len >= Proto.PKT_FB_LEN) {
            int status = d[4] & 0xFF;
            padOk = (status & Proto.ST_PAD_OK) != 0;
            fallback = (status & Proto.ST_FALLBACK) != 0;
            rumbleL = d[5] & 0xFF;
            rumbleR = d[6] & 0xFF;
            int echo = Proto.getInt(d, 8);
            int now = (int) SystemClock.elapsedRealtime();
            int r = now - echo;
            rtt = (r < 0 || r > 3000) ? 0 : r;
            lastEchoMs = echo;

            boolean wasConnected = isConnected();
            lastFeedbackAt = SystemClock.elapsedRealtime();
            if (!connected) {
                connected = true;
                if (listener != null) listener.onLink(true);
            } else if (!wasConnected && listener != null) {
                listener.onLink(true);
            }
        } else if (Proto.matches(d, len, Proto.MAGIC_DISC)) {
            // PC 的发现回复：SWD1 + status + 名字
            int status = len > 4 ? (d[4] & 0xFF) : 0;
            String name = "";
            if (len > 5) {
                name = new String(d, 5, Math.min(len - 5, 24), UTF8).trim();
                // 去掉可能出现的不可见字符
                name = name.replace("\u0000", "").trim();
            }
            String ip = dp.getAddress().getHostAddress();
            int port = dp.getPort();
            peerName = name;
            peerIp = ip;
            peerPort = port;
            padOk = (status & Proto.ST_PAD_OK) != 0;
            fallback = (status & Proto.ST_FALLBACK) != 0;

            if (target == null || targetAuto || !isConnected()) {
                target = dp.getAddress();
                sendPort = port;
                targetAuto = true;
            }
            if (listener != null) listener.onPeer(name, ip);
        }
    }

    public int getLastEchoMs() {
        return lastEchoMs;
    }
}
