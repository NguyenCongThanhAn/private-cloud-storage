import com.formdev.flatlaf.FlatLightLaf;
import config.NodeConfig;
import config.WindowsFirewallManager;
import service.NodeEngine;
import ui.NodeSetupDialog;
import ui.ServerDashboardFrame;

import javax.swing.SwingUtilities;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

public class Main {
    public static void main(String[] args) {
        // 1. Tự động xin quyền Admin khi chạy từ file .jar (bỏ qua nếu đang chạy trong NetBeans)
        if (AdminElevator.relaunchAsAdminIfNeeded(args)) {
            System.exit(0);
        }

        // 2. Ép chuẩn xuất log tiếng Việt UTF-8 trên mọi máy Windows
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));

        // 3. Đăng ký tự động đóng các cổng Firewall khi tắt app (kể cả headless hay GUI)
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            WindowsFirewallManager.closeAllPorts();
            System.out.println("[Firewall] Đã tự động đóng các cổng của Private Cloud.");
        }));

        String baseDir = "./cloud-node-data";
        boolean isFirstRun = !Files.exists(Paths.get(baseDir, "node.properties"));
        NodeConfig config = NodeConfig.loadOrCreate(baseDir);
        NodeEngine engine = new NodeEngine(config);

        if (Arrays.asList(args).contains("--headless")) {
            WindowsFirewallManager.openPortsForNode(config);
            engine.startAsync().join();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> engine.stopAsync().join()));
        } else {
            FlatLightLaf.setup();

            SwingUtilities.invokeLater(() -> {
                if (isFirstRun) {
                    NodeSetupDialog setupDialog = new NodeSetupDialog(null, engine);
                    setupDialog.setVisible(true);
                    if (!setupDialog.isSetupCompleted()) {
                        System.exit(0); // ShutdownHook sẽ tự dọn dẹp sạch sẽ
                        return;
                    }
                    // Reload lại config sau khi người dùng chọn Role (Master/Slave) & Port trong Dialog
                    NodeConfig updatedConfig = NodeConfig.loadOrCreate(baseDir);
                    WindowsFirewallManager.openPortsForNode(updatedConfig);
                } else {
                    // Các lần chạy sau: mở cổng ngay theo node.properties đã lưu
                    WindowsFirewallManager.openPortsForNode(config);
                }

                ServerDashboardFrame frame = new ServerDashboardFrame(engine);
                frame.setVisible(true);
            });
        }
    }
}
