import config.NodeConfig;
import service.NodeEngine;
import ui.NodeSetupDialog;
import ui.ServerDashboardFrame;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;

public class Main {
    public static void main(String[] args) {
        String baseDir = "./cloud-node-data";
        boolean isFirstRun = !Files.exists(Paths.get(baseDir, "node.properties"));
        NodeConfig config = NodeConfig.loadOrCreate(baseDir);
        NodeEngine engine = new NodeEngine(config);

        if (Arrays.asList(args).contains("--headless")) {
            engine.startAsync().join();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> engine.stopAsync().join()));
        } else {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {}

            SwingUtilities.invokeLater(() -> {
                if (isFirstRun) {
                    NodeSetupDialog setupDialog = new NodeSetupDialog(null, engine);
                    setupDialog.setVisible(true);
                    if (!setupDialog.isSetupCompleted()) {
                        System.exit(0);
                        return;
                    }
                }
                ServerDashboardFrame frame = new ServerDashboardFrame(engine);
                frame.setVisible(true);
            });
        }
    }
}
