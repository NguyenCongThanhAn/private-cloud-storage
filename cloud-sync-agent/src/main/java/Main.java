import config.AgentConfig;
import service.AgentEngine;
import ui.AgentConfigDialog;
import ui.AgentTrayIcon;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Comparator;

public class Main {

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
        }

        // Kiểm tra cờ --dev-clean để tự động dọn dẹp dữ liệu chạy thử sau khi tắt app
        boolean isDevClean = Arrays.asList(args).contains("--dev-clean");
        String appDir = isDevClean
                ? "./temp-test-agent"
                : ((args.length > 0 && !args[0].startsWith("--")) ? args[0] : "./cloud-agent-data");

        AgentConfig config = AgentConfig.loadOrCreate(appDir);
        AgentEngine engine = new AgentEngine(config);

        // Đăng ký luồng dọn dẹp tài nguyên và xóa thư mục tạm (nếu bật --dev-clean) khi thoát
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            engine.close();
            if (isDevClean) {
                deleteDirectoryRecursively(Paths.get(appDir));
                System.out.println("[Dev Clean] Đã xóa sạch toàn bộ dữ liệu chạy thử tại: " + appDir);
            }
        }, "agent-shutdown-hook"));

        SwingUtilities.invokeLater(() -> {
            // Nếu mở lần đầu (chưa hoàn tất thiết lập) -> Bật hộp thoại cho người dùng chọn thư mục & Master
            if (!config.isSetupCompleted()) {
                AgentConfigDialog setupDialog = new AgentConfigDialog(config, engine.getNetworkClient());
                setupDialog.setVisible(true);

                // Nếu người dùng bấm "Đóng" mà không lưu thiết lập -> Thoát ứng dụng và kích hoạt dọn dẹp
                if (!setupDialog.isSaved()) {
                    System.exit(0);
                    return;
                }
            }

            // Hiển thị biểu tượng System Tray và bắt đầu theo dõi thư mục đã chọn
            AgentTrayIcon trayIcon = new AgentTrayIcon(engine);
            trayIcon.show();
            engine.start();
        });
    }

    private static void deleteDirectoryRecursively(Path rootPath) {
        if (!Files.exists(rootPath)) return;
        try (var walk = Files.walk(rootPath)) {
            walk.sorted(Comparator.reverseOrder())
                .map(Path::toFile)
                .forEach(File::delete);
        } catch (IOException ignored) {
        }
    }
}
