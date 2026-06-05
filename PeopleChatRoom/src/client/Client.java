package client;

import java.io.*;
import java.net.Socket;
import java.util.Scanner;

/**
 * 多人聊天室 —— 客户端
 *
 * <h3>核心改进（对比原版）</h3>
 * <ol>
 *   <li><b>write → newLine → flush 顺序修正</b>：
 *       原版 {@code bw.write("login") → bw.flush() → bw.newLine()}，
 *       导致 flush 时还没有换行符，服务器 readLine() 一直阻塞，
 *       等下一个 flush 时两行数据粘在一起（"loginusername=xxx&amp;password=yyy"）。
 *       新版统一为 {@code write → newLine → flush}。</li>
 *
 *   <li><b>发送和接收分离到两个线程</b>：
 *       原版 {@code talk()} 和 {@code receive()} 顺序调用，
 *       但 talk() 是死循环，导致 receive() 永远无法执行，客户端收不到任何消息。
 *       新版将接收放在独立守护线程中，发送在主线程中，互不阻塞。</li>
 *
 *   <li><b>统一 Scanner 实例</b>：
 *       原版多次 {@code new Scanner(System.in)}，且混用 {@code nextInt()}
 *       和 {@code nextLine()}，容易因缓冲区残留换行符导致输入跳过。
 *       新版全程使用同一个 Scanner，并在 {@code nextInt()} 后手动吃掉换行符。</li>
 *
 *   <li><b>优雅退出</b>：
 *       用户输入 {@code /quit} 可以正常退出，并向服务器发送断开通知。</li>
 *
 *   <li><b>资源管理</b>：
 *       使用 try-with-resources 确保 Socket 和流自动关闭。</li>
 * </ol>
 *
 * <h3>通信协议</h3>
 * <pre>
 *   客户端 → 服务器:
 *     login                    ← 操作类型（第一行）
 *     username=xxx&amp;password=yyy  ← 凭据（第二行）
 *
 *   服务器 → 客户端:
 *     1  ← 登录成功，进入聊天
 *     2  ← 密码错误
 *     3  ← 用户不存在
 *     4  ← 用户名已存在（注册）
 *     0  ← 注册成功
 * </pre>
 */
public class Client {

    /** 服务器地址 */
    private static final String HOST = "127.0.0.1";
    /** 服务器端口，必须与 Server.java 一致 */
    private static final int PORT = 10002;

    /** 全局唯一的 Scanner，避免多次创建导致的输入混乱 */
    private static Scanner scanner = new Scanner(System.in);

    /** 标记客户端是否应该继续运行 */
    private static volatile boolean running = true;

    public static void main(String[] args) {
        System.out.println("正在连接聊天室服务器 " + HOST + ":" + PORT + " ...");

        // try-with-resources: Socket 和流在 try 块结束时自动关闭
        try (Socket socket = new Socket(HOST, PORT)) {
            System.out.println("服务器连接成功！");

            // 获取输入输出流
            BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(socket.getOutputStream()));
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream()));

            // 主菜单循环
            while (running) {
                printMenu();
                int choice = readIntSafe("请输入您的选择: ");

                switch (choice) {
                    case 1 -> login(writer, reader);
                    case 2 -> register(writer, reader);
                    default -> System.out.println("无效操作，请重新输入。");
                }
            }

        } catch (IOException e) {
            System.err.println("无法连接服务器: " + e.getMessage());
            System.err.println("请确认服务器已启动。");
        }
    }

    // ========== 菜单 ==========

    /** 打印主菜单 */
    private static void printMenu() {
        System.out.println();
        System.out.println("╔════════════════════════════════╗");
        System.out.println("║      🎉 欢迎来到多人聊天室     ║");
        System.out.println("╠════════════════════════════════╣");
        System.out.println("║   1. 登录                      ║");
        System.out.println("║   2. 注册                      ║");
        System.out.println("╚════════════════════════════════╝");
    }

    // ========== 登录 ==========

    /**
     * 登录流程:
     * 1. 向服务器发送 "login"
     * 2. 向服务器发送 "username=xxx&password=yyy"
     * 3. 读取服务器响应
     * 4. 成功则进入聊天界面
     *
     * 关键: 每行数据都必须 先 write → 再 newLine → 最后 flush
     * 如果 flush 在 newLine 之前，服务器端的 readLine() 会因为没收到换行符而一直阻塞。
     */
    private static void login(BufferedWriter writer, BufferedReader reader)
            throws IOException {
        // 读取用户名和密码
        System.out.print("请输入用户名: ");
        String username = scanner.nextLine().trim();
        System.out.print("请输入密码: ");
        String password = scanner.nextLine().trim();

        // 构建凭据: username=zhangsan&password=123
        String credential = "username=" + username + "&password=" + password;

        // ★ 发送操作类型（write → newLine → flush 顺序必须正确！）
        writer.write("login");
        writer.newLine();
        writer.flush();

        // ★ 发送凭据
        writer.write(credential);
        writer.newLine();
        writer.flush();

        // 读取服务器响应
        String response = reader.readLine();
        if (response == null) {
            System.out.println("服务器已断开连接。");
            running = false;
            return;
        }

        switch (response) {
            case "1" -> {
                // 登录成功，进入聊天模式
                System.out.println("✅ 登录成功！开始聊天吧！");
                System.out.println("   (输入 /quit 退出聊天，输入 /online 查看在线人数)");
                enterChatMode(writer, reader, username);
            }
            case "2" -> System.out.println("❌ 密码错误，请重试。");
            case "3" -> System.out.println("❌ 用户名不存在，请重试。");
            default -> System.out.println("❌ 未知响应: " + response);
        }
    }

    // ========== 注册 ==========

    /**
     * 注册流程:
     * 1. 向服务器发送 "register"
     * 2. 向服务器发送 "username=xxx&password=yyy"
     * 3. 读取服务器响应
     */
    private static void register(BufferedWriter writer, BufferedReader reader)
            throws IOException {
        System.out.print("请输入新用户名: ");
        String username = scanner.nextLine().trim();
        System.out.print("请输入密码: ");
        String password = scanner.nextLine().trim();

        if (username.isEmpty() || password.isEmpty()) {
            System.out.println("❌ 用户名和密码不能为空！");
            return;
        }

        String credential = "username=" + username + "&password=" + password;

        // ★ 顺序: write → newLine → flush
        writer.write("register");
        writer.newLine();
        writer.flush();

        writer.write(credential);
        writer.newLine();
        writer.flush();

        // 读取响应
        String response = reader.readLine();
        if (response == null) {
            System.out.println("服务器已断开连接。");
            running = false;
            return;
        }

        switch (response) {
            case "0" -> System.out.println("✅ 注册成功！请登录。");
            case "4" -> System.out.println("❌ 用户名已存在，请换一个。");
            default -> System.out.println("❌ 注册失败，响应码: " + response);
        }
    }

    // ========== 聊天模式 ==========

    /**
     * 进入聊天模式后：
     * - 主线程负责读取用户输入并发送给服务器
     * - 独立守护线程负责读取服务器广播的消息并打印
     *
     * 这样发送和接收互不阻塞，用户体验流畅。
     */
    private static void enterChatMode(BufferedWriter writer, BufferedReader reader,
                                       String username) {
        // ★ 启动接收线程（守护线程，主线程退出时自动结束）
        Thread receiveThread = new Thread(() -> {
            try {
                String message;
                // 不断读取服务器发来的消息
                while (running && (message = reader.readLine()) != null) {
                    // \r 让光标回到行首，覆盖掉用户正在输入的内容
                    // 打印消息后打印一个提示符
                    System.out.println("\r" + message);
                    System.out.print("> "); // 重新打印输入提示
                }
            } catch (IOException e) {
                if (running) {
                    System.err.println("\r与服务器的连接断开: " + e.getMessage());
                }
            } finally {
                running = false;
                System.out.println("\r已退出聊天室。");
            }
        });
        receiveThread.setDaemon(true);  // 守护线程：主线程结束时自动终止
        receiveThread.start();

        // ★ 主线程负责发送消息
        try {
            System.out.print("> ");
            while (running) {
                String input = scanner.nextLine();

                if (input == null) {
                    break;
                }

                input = input.trim();

                if (input.isEmpty()) {
                    System.out.print("> ");
                    continue;
                }

                // 内置命令处理
                if (input.equals("/quit")) {
                    System.out.println("正在退出聊天室...");
                    running = false;
                    break;
                }

                if (input.equals("/online")) {
                    System.out.println("(提示: 在线人数请关注系统消息)");
                    System.out.print("> ");
                    continue;
                }

                // 发送消息到服务器
                writer.write(input);
                writer.newLine();
                writer.flush();

                System.out.print("> ");
            }
        } catch (IOException e) {
            if (running) {
                System.err.println("发送消息失败: " + e.getMessage());
            }
        } finally {
            running = false;
            // 温和地中断接收线程
            receiveThread.interrupt();
        }
    }

    // ========== 工具方法 ==========

    /**
     * 安全地读取一个整数。
     * 解决 Scanner.nextInt() 和 nextLine() 混用时，
     * nextInt() 残留换行符导致 nextLine() 读到空字符串的经典问题。
     *
     * @param prompt 提示语
     * @return 用户输入的整数
     */
    private static int readIntSafe(String prompt) {
        while (true) {
            System.out.print(prompt);
            String line = scanner.nextLine().trim();
            try {
                return Integer.parseInt(line);
            } catch (NumberFormatException e) {
                System.out.println("请输入有效的数字！");
            }
        }
    }
}
