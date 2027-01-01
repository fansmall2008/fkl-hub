package com.gamelist.guardian.core;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 端口选择工具：沿用 FK 已有的习惯，在 8080-8085（可配置）中挑第一个空闲端口。
 */
public final class PortFinder {

    private PortFinder() {
    }

    /**
     * 端口是否空闲：既没有程序在监听，也能成功绑定 127.0.0.1。
     */
    public static boolean isPortFree(int port) {
        if (isListening(port)) {
            return false;
        }
        try (ServerSocket serverSocket = new ServerSocket()) {
            serverSocket.setReuseAddress(false);
            serverSocket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean isListening(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 250);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * 在 [min, max] 闭区间内找第一个空闲端口，找不到返回 -1。
     */
    public static int findFreePort(int min, int max) {
        int from = Math.max(1, Math.min(min, max));
        int to = Math.min(65535, Math.max(min, max));
        for (int port = from; port <= to; port++) {
            if (isPortFree(port)) {
                return port;
            }
        }
        return -1;
    }
}
