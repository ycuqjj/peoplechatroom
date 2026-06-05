package server;

import java.io.*;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 多人聊天室 —— 服务端
 *
 * <h3>核心改进（对比原版）</h3>
 * <ol>
 *   <li><b>多线程</b>：每个客户端连接由独立的 {@link ClientHandler} 线程处理，
 *       解决了原版中 {@code talk2All()} 死循环阻塞整个服务器的 bug。</li>
 *   <li><b>消除静态字段遮蔽</b>：原版在 main 方法里用同名局部变量遮蔽了静态字段
 *       （{@code Properties prop} 和 {@code Socket socket}），导致运行时 NPE。
 *       新版不使用静态可变字段，所有状态通过实例或方法参数传递。</li>
 *   <li><b>修复群发 bug</b>：原版 {@code sengMessage(Socket s, String msg)} 内部
 *       错误地使用了静态 {@code socket} 而非参数 {@code s}。新版直接使用参数。</li>
 *   <li><b>实现注册功能</b>：原版注册只打印了一句话，新版真正将用户写入文件。</li>
 *   <li><b>线程安全的客户端列表</b>：使用 {@link CopyOnWriteArraySet} 替代原版的
 *       {@code ArrayList<Socket>}，避免并发修改异常。</li>
 *   <li><b>检测客户端断开</b>：readLine() 返回 null 时自动移除客户端。</li>
 * </ol>
 *
 * <h3>通信协议</h3>
 * <pre>
 *   客户端 → 服务器:
 *     login                   ← 操作类型
 *     username=xxx&amp;password=yyy  ← 凭据
 *
 *   服务器 → 客户端:
 *     1  ← 登录成功
 *     2  ← 密码错误
 *     3  ← 用户不存在
 * </pre>
 */
public class Server {

    // ========== 配置 ==========
    /** 服务器监听端口 */
    private static final int PORT = 10002;

    /**
     * 用户信息文件的路径。
     * 使用相对路径 + File 类，不再硬编码绝对路径，提高可移植性。
     * 文件放在项目根目录下。
     */

    private static final File USER_FILE = new File("user.txt");

    /**
     * 线程安全的客户端 Socket 集合。
     * {@link CopyOnWriteArraySet} 底层是 CopyOnWriteArrayList，
     * 写操作（add / remove）会复制整个数组，因此迭代时不需要加锁，
     * 非常适合"读多写少"的广播场景。
     */

    private static final Set<Socket> clients = new CopyOnWriteArraySet<>();

    // ========== 入口 ==========
    public static void main(String[] args) {
        System.out.println("聊天室服务器启动中...");

        // 1. 加载用户数据
        Properties userProps = loadUserProperties();

        // 2. 启动服务器
        try (ServerSocket serverSocket = new ServerSocket(PORT)) {
            System.out.println("服务器已启动，监听端口: " + PORT);

            while (true) {
                // 阻塞等待客户端连接
                Socket clientSocket = serverSocket.accept();
                String clientIP = clientSocket.getInetAddress().getHostAddress();
                System.out.println("新客户端连接: " + clientIP);

                // 每个客户端分配一个独立线程处理
                // 这样多个客户端可以同时在线，互不阻塞
                new Thread(new ClientHandler(clientSocket, userProps, clientIP)).start();
            }

        } catch (IOException e) {
            System.err.println("服务器异常: " + e.getMessage());
            e.printStackTrace();
        }
    }

    // ========== 用户文件读写 ==========

    /**
     * 加载用户配置文件。
     * 如果文件不存在则自动创建空文件，保证首次运行不报错。
     */

    private static Properties loadUserProperties() {
        Properties props = new Properties();

        // 确保文件存在
        if (!USER_FILE.exists()) {
            try {
                USER_FILE.createNewFile();
                System.out.println("用户文件不存在，已创建: " + USER_FILE.getAbsolutePath());
            } catch (IOException e) {
                System.err.println("无法创建用户文件: " + e.getMessage());
            }
        }

        // 读取文件
        try (FileInputStream fis = new FileInputStream(USER_FILE)) {
            props.load(fis);
            System.out.println("已加载 " + props.size() + " 个用户");
        } catch (IOException e) {
            System.err.println("读取用户文件失败: " + e.getMessage());
        }

        return props;
    }

    /**
     * 将新注册的用户持久化到文件。
     * 采用追加写入的方式（不覆盖已有数据），并使用 try-with-resources 自动关流。
     */

    private static synchronized void saveUser(String username, String password) {
        // 使用 Properties 的 store 方法追加（实际上是重写整个文件）
        // 先加载已有数据，合并后再写入
        Properties props = new Properties();
        try (FileInputStream fis = new FileInputStream(USER_FILE)) {
            props.load(fis);
        } catch (IOException ignored) {
            // 文件为空或不存在
        }

        props.setProperty(username, password);

        try (FileOutputStream fos = new FileOutputStream(USER_FILE)) {
            props.store(fos, "聊天室用户数据");
            System.out.println("用户 " + username + " 已保存");
        } catch (IOException e) {
            System.err.println("保存用户失败: " + e.getMessage());
        }
    }

    // ========== 广播 ==========

    /**
     * 向所有在线客户端广播消息。
     * 遍历 clients 集合，向每个 Socket 写入消息。
     * 如果某个客户端已断开（写入失败），自动从集合中移除。
     *
     * @param message 要广播的消息
     * @param sender  发送者（不会被排除，自己也能看到自己发的消息）
     */
    static void broadcast(String message, Socket sender) {
        for (Socket client : clients) {
            try {
                // 检查 Socket 是否仍然有效
                if (!client.isClosed()) {
                    BufferedWriter bw = new BufferedWriter(
                            new OutputStreamWriter(client.getOutputStream()));
                    bw.write(message);
                    bw.newLine();
                    bw.flush();
                }
            } catch (IOException e) {
                // 该客户端已断开，移出集合
                clients.remove(client);
                System.out.println("客户端断开，当前在线: " + clients.size());
            }
        }
    }

    /**
     * 获取当前在线人数。
     */

    static int getOnlineCount() {
        return clients.size();
    }


    // ========== 客户端处理线程 ==========


    /**
     * 负责与单个客户端通信的 Runnable。
     * 每个客户端连接创建一个此对象，运行在独立线程中。
     * 这样多个客户端可以同时与服务器交互，互不干扰。
     */
    static class ClientHandler implements Runnable {

        private final Socket socket;
        private final Properties userProps;
        private final String clientIP;
        private String username; // 登录成功后记录用户名

        ClientHandler(Socket socket, Properties userProps, String clientIP) {
            this.socket = socket;
            this.userProps = userProps;
            this.clientIP = clientIP;
        }


        @Override
        public void run() {
            // try-with-resources: 无论是否异常，流和 Socket 都会被自动关闭
            try (
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(socket.getInputStream()));
                    BufferedWriter writer = new BufferedWriter(
                            new OutputStreamWriter(socket.getOutputStream()))
            ) {
                // 1. 读取操作类型: "login" 或 "register"
                String action = reader.readLine();
                if (action == null) {
                    System.out.println("客户端 " + clientIP + " 在发送操作类型前断开");
                    return;
                }

                // 2. 读取凭据行: "username=xxx&password=yyy"
                String credential = reader.readLine();
                if (credential == null) {
                    System.out.println("客户端 " + clientIP + " 在发送凭据前断开");
                    return;
                }

                // 3. 根据操作类型分发
                switch (action) {
                    case "login"    -> handleLogin(credential, reader, writer);
                    case "register" -> handleRegister(credential, writer);
                    default -> System.out.println("未知操作: " + action);
                }

            } catch (IOException e) {
                System.err.println("客户端 " + clientIP + " 通信异常: " + e.getMessage());
            } finally {
                // 客户端断开，清理资源
                clients.remove(socket);
                System.out.println("客户端 " + clientIP + " 已断开，当前在线: " + clients.size());
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
            }
        }

        /**
         * 处理登录请求.
         * 协议: 客户端发送两行 → 操作类型 + 凭据
         * 服务器回复一行 → 1(成功) / 2(密码错) / 3(用户不存在)
         * 登录成功后进入消息收发循环。
         */
        private void handleLogin(String credential, BufferedReader reader,
                                  BufferedWriter writer) throws IOException {
            // 解析 "username=xxx&password=yyy"
            String[] parts = credential.split("&");
            if (parts.length != 2) {
                sendResponse(writer, "3"); // 格式错误，视为用户不存在
                return;
            }

            String inputUser = parts[0].split("=")[1];
            String inputPass = parts[1].split("=")[1];

            // 验证用户
            if (!userProps.containsKey(inputUser)) {
                // 用户不存在
                sendResponse(writer, "3");
                System.out.println("用户 " + inputUser + " 不存在，登录拒绝");
                return;
            }

            if (!inputPass.equals(userProps.getProperty(inputUser))) {
                // 密码错误
                sendResponse(writer, "2");
                System.out.println("用户 " + inputUser + " 密码错误");
                return;
            }

            // === 登录成功 ===
            this.username = inputUser;
            clients.add(socket);  // 加入在线列表
            sendResponse(writer, "1");
            System.out.println("用户 " + username + " 登录成功，当前在线: " + clients.size());

            // 通知所有人新用户上线
            broadcast("[系统] " + username + " 加入了聊天室", socket);

            // === 进入消息收发循环 ===
            // 不断读取该客户端发来的消息并广播
            String message;
            while ((message = reader.readLine()) != null) {
                System.out.println(username + " 发送: " + message);
                broadcast(username + " 说: " + message, socket);
            }

            // reader.readLine() 返回 null → 客户端断开
            broadcast("[系统] " + username + " 离开了聊天室", socket);
        }

        /**
         * 处理注册请求。
         * 将新用户写入 user.txt 并同步到内存中的 Properties。
         */
        private void handleRegister(String credential, BufferedWriter writer)
                throws IOException {
            String[] parts = credential.split("&");
            if (parts.length != 2) {
                sendResponse(writer, "0"); // 格式错误
                return;
            }

            String newUser = parts[0].split("=")[1];
            String newPass = parts[1].split("=")[1];

            // 检查是否已存在
            if (userProps.containsKey(newUser)) {
                sendResponse(writer, "4"); // 用户名已存在
                System.out.println("注册失败: 用户名 " + newUser + " 已存在");
                return;
            }

            // 保存到文件和内存
            saveUser(newUser, newPass);
            userProps.setProperty(newUser, newPass);
            sendResponse(writer, "0"); // 注册成功
            System.out.println("用户 " + newUser + " 注册成功");
        }

        /**
         * 向客户端发送一行响应。
         * 关键: 必须先 newLine() 再 flush()。
         * 原版的 bug 是 flush() 在 newLine() 之前，导致数据粘包。
         */
        private void sendResponse(BufferedWriter writer, String response)
                throws IOException {
            writer.write(response);
            writer.newLine();  // ← 先写换行
            writer.flush();    // ← 再冲刷缓冲区
        }
    }
}
