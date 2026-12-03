package com.shbiao.wheel;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/**
 * 用真实的安卓端 Proto.java 构造数据包，发给 PC 端 WheelBridge.exe 做端到端对拍。
 * 只在开发机上跑，不打包进 APK。
 */
public final class ProtoSender {

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02X ", x));
        }
        return sb.toString().trim();
    }

    public static void main(String[] args) throws Exception {
        String host = args.length > 0 ? args[0] : "127.0.0.1";
        int port = args.length > 1 ? Integer.parseInt(args[1]) : 27015;
        int seconds = args.length > 2 ? Integer.parseInt(args[2]) : 4;

        InetAddress addr = InetAddress.getByName(host);
        DatagramSocket sock = new DatagramSocket();
        sock.setSoTimeout(200);

        // ① 先打印一包样例，肉眼核对字节布局
        byte[] sample = Proto.buildInput(7, -32767, 800, 250,
                Proto.BTN_HANDBRAKE | Proto.BTN_SHIFT_UP,
                Proto.KEY_ENGINE | Proto.KEY_LIGHTS, 0x12345678);
        System.out.println("样例包长度 = " + sample.length + "（应为 22）");
        System.out.println("样例包字节 = " + hex(sample));
        System.out.println("  期望: 53 57 49 31 | 07 00 00 00 | 01 80 | 20 03 | FA 00 | 05 00 | 78 56 34 12 | 05 00");
        System.out.println("  offset16~19 必须是完整的 78 56 34 12（timeMs 不能被截断）");
        System.out.println("  offset20~21 是快捷键位图（0x0005 = 发动机 + 车灯）");
        int echoBack = Proto.getInt(sample, 16);
        System.out.println("  回读 timeMs = 0x" + Integer.toHexString(echoBack)
                + (echoBack == 0x12345678 ? "  ✔" : "  ✘"));
        System.out.println();

        // ② 60Hz 发扫掠数据
        long end = System.currentTimeMillis() + seconds * 1000L;
        int seq = 0;
        byte[] buf = new byte[64];
        DatagramPacket in = new DatagramPacket(buf, buf.length);
        int got = 0, badRtt = 0;
        long next = System.nanoTime();
        long period = 1000000000L / 60;

        while (System.currentTimeMillis() < end) {
            double t = (System.currentTimeMillis() % 3000) / 3000.0;   // 3 秒一个来回
            int steer = (int) Math.round(Math.sin(t * 2 * Math.PI) * 32767);
            int throttle = (int) Math.round((1 - Math.abs(t * 2 - 1)) * 1000);
            int brake = (int) Math.round(Math.abs(t * 2 - 1) * 300);
            int buttons = (seq / 30) % 2 == 0 ? Proto.BTN_HANDBRAKE : 0;
            // 每 90 包切换一个快捷键，验证 PC 端能收到并转成按键
            int keys = 1 << ((seq / 90) % 12);
            int now = (int) (System.currentTimeMillis() & 0xFFFFFFFFL);

            byte[] pkt = Proto.buildInput(seq++, steer, throttle, brake, buttons, keys, now);
            sock.send(new DatagramPacket(pkt, pkt.length, addr, port));

            // 收反馈
            try {
                in.setLength(buf.length);
                sock.receive(in);
                if (Proto.matches(buf, in.getLength(), Proto.MAGIC_FB)) {
                    got++;
                    int echo = Proto.getInt(buf, 8);
                    int rtt = (int) (System.currentTimeMillis() & 0xFFFFFFFFL) - echo;
                    if (rtt < 0 || rtt > 3000) {
                        badRtt++;
                        if (badRtt < 4) {
                            System.out.println("  ✘ RTT 异常: echo=0x" + Integer.toHexString(echo)
                                    + " 算出 " + rtt + "ms");
                        }
                    }
                    if (got == 1) {
                        int st = buf[4] & 0xFF;
                        String name = in.getLength() > 5
                                ? new String(buf, 5, Math.min(in.getLength() - 5, 24), "UTF-8") : "";
                        System.out.println("  首包反馈: 长度=" + in.getLength() + " status=0x"
                                + Integer.toHexString(st) + " 名字=\"" + name + "\"");
                    }
                } else if (Proto.matches(buf, in.getLength(), Proto.MAGIC_DISC)) {
                    System.out.println("  收到发现回复: " + in.getLength() + " 字节");
                }
            } catch (java.net.SocketTimeoutException ignored) {
            }

            next += period;
            long sleep = next - System.nanoTime();
            if (sleep > 0) {
                Thread.sleep(sleep / 1000000L, (int) (sleep % 1000000L));
            } else {
                next = System.nanoTime();
            }
        }

        System.out.println();
        System.out.println("共收到反馈包 " + got + " 个，RTT 异常 " + badRtt + " 个");
        System.out.println(got > 0 && badRtt == 0 ? "结论: 协议对拍通过 ✔" : "结论: 有问题 ✘");

        // ③ 发发现包，看 PC 是否单播回复（忽略其间可能穿插的 SWR1 心跳）
        sock.setSoTimeout(250);
        byte[] disc = Proto.MAGIC_DISC;
        sock.send(new DatagramPacket(disc, disc.length, addr, port));
        boolean gotDisc = false;
        long until = System.currentTimeMillis() + 2500;
        while (System.currentTimeMillis() < until && !gotDisc) {
            try {
                in.setLength(buf.length);
                sock.receive(in);
                if (Proto.matches(buf, in.getLength(), Proto.MAGIC_DISC)) {
                    int st = in.getLength() > 4 ? (buf[4] & 0xFF) : 0;
                    String name = in.getLength() > 5
                            ? new String(buf, 5, Math.min(in.getLength() - 5, 24), "UTF-8") : "";
                    System.out.println("发现包: 回复 " + in.getLength() + " 字节, status=0x"
                            + Integer.toHexString(st) + ", 电脑名=\"" + name + "\" ✔");
                    gotDisc = true;
                }
            } catch (java.net.SocketTimeoutException ignored) {
            }
        }
        if (!gotDisc) {
            System.out.println("发现包: 没收到 SWD1 回复 ✘");
        }
        sock.close();
    }
}
