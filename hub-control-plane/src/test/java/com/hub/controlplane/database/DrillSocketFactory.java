package com.hub.controlplane.database;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.util.HashSet;
import java.util.Set;
import javax.net.SocketFactory;

/** 仅在显式演练时装配给控制面测试池，断开已建立的 TCP 连接并拒绝新建连接，不操作系统网络。 */
public final class DrillSocketFactory extends SocketFactory {

    /** 由本测试 JVM 内的演练数据源创建，关闭时移除。 */
    private static final Set<Socket> SOCKETS = new HashSet<>();

    /** 仅在持有集合监视器时访问。 */
    private static boolean disconnected;

    /**
     * 在应用侧断开套接字，不影响用于核对服务器状态的独立 JDBC 连接。
     *
     * @return 实际关闭的连接数。
     * @throws IOException 套接字关闭失败。
     */
    static int disconnect() throws IOException {
        synchronized (SOCKETS) {
            disconnected = true;
            int closed = 0;
            for (var socket : Set.copyOf(SOCKETS)) {
                if (socket.isConnected() && !socket.isClosed()) {
                    closed++;
                }
                socket.close();
            }
            return closed;
        }
    }

    /** 允许连接池重新建立连接，不替应用主动填充池。 */
    static void reconnect() {
        synchronized (SOCKETS) {
            disconnected = false;
        }
    }

    /**
     * PostgreSQL 驱动先创建空套接字，再按原始配置连接。
     *
     * @return 仅在本轮演练中跟踪的 TCP 套接字。
     * @throws IOException 在断链窗口拒绝连接。
     */
    @Override
    public Socket createSocket() throws IOException {
        synchronized (SOCKETS) {
            if (disconnected) {
                throw new ConnectException("演练期间应用连接中断");
            }
            Socket socket = new Socket() {
                /** 释放已关闭连接的引用。 */
                @Override
                public void close() throws IOException {
                    synchronized (SOCKETS) {
                        SOCKETS.remove(this);
                    }
                    super.close();
                }
            };
            SOCKETS.add(socket);
            return socket;
        }
    }

    /**
     * 仅支持 PostgreSQL 驱动的无参创建入口。
     *
     * @param host 目标主机名。
     * @param port 目标端口。
     * @return 不返回连接。
     * @throws SocketException 禁止绕过演练套接字登记。
     */
    @Override
    public Socket createSocket(String host, int port) throws IOException {
        throw new SocketException("仅允许 JDBC 无参入口");
    }

    /**
     * 仅支持 PostgreSQL 驱动的无参创建入口。
     *
     * @param host 目标主机名。
     * @param port 目标端口。
     * @param local 本地地址。
     * @param localPort 本地端口。
     * @return 不返回连接。
     * @throws SocketException 禁止绕过演练套接字登记。
     */
    @Override
    public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
        throw new SocketException("仅允许 JDBC 无参入口");
    }

    /**
     * 仅支持 PostgreSQL 驱动的无参创建入口。
     *
     * @param host 目标地址。
     * @param port 目标端口。
     * @return 不返回连接。
     * @throws SocketException 禁止绕过演练套接字登记。
     */
    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        throw new SocketException("仅允许 JDBC 无参入口");
    }

    /**
     * 仅支持 PostgreSQL 驱动的无参创建入口。
     *
     * @param host 目标地址。
     * @param port 目标端口。
     * @param local 本地地址。
     * @param localPort 本地端口。
     * @return 不返回连接。
     * @throws SocketException 禁止绕过演练套接字登记。
     */
    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress local, int localPort) throws IOException {
        throw new SocketException("仅允许 JDBC 无参入口");
    }
}
