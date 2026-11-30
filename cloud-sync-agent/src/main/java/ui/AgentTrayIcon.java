package ui;

import ui.ServerDiscoveryDialog;
import config.AgentConfig;
import service.AgentEngine;

import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;

public class AgentTrayIcon {

    private final AgentEngine engine;
    private TrayIcon trayIcon;

    // Các mục Menu cần cập nhật nội dung động
    private MenuItem statusItem;
    private MenuItem serverInfoItem;
    private MenuItem pauseResumeItem;

    public AgentTrayIcon(AgentEngine engine) {
        this.engine = engine;
    }

    public void show() {
        if (!SystemTray.isSupported()) {
            System.err.println("[AgentTrayIcon] Hệ điều hành không hỗ trợ System Tray.");
            return;
        }

        try {
            SystemTray tray = SystemTray.getSystemTray();
            PopupMenu popup = buildPopupMenu();

            trayIcon = new TrayIcon(createTrayImage(AgentEngine.SyncState.IDLE), "Private Cloud Agent", popup);
            trayIcon.setImageAutoSize(true);

            // Nhấp đúp chuột trái vào Tray Icon -> Mở ngay thư mục đồng bộ trong File Explorer
            trayIcon.addActionListener(e -> openSyncFolderInExplorer());

            // Lắng nghe thay đổi trạng thái từ AgentEngine để cập nhật Menu & Icon
            engine.setStatusListener((state, detailMessage) -> SwingUtilities.invokeLater(() -> {
                statusItem.setLabel("Trạng thái: " + detailMessage);
                trayIcon.setToolTip("Private Cloud - " + state.getDisplayText());
                trayIcon.setImage(createTrayImage(state));

                if (state == AgentEngine.SyncState.ERROR) {
                    trayIcon.displayMessage("Lỗi đồng bộ Private Cloud", detailMessage, TrayIcon.MessageType.ERROR);
                }
            }));

            tray.add(trayIcon);
        } catch (AWTException e) {
            throw new RuntimeException("Không thể hiển thị biểu tượng System Tray", e);
        }
    }

    private PopupMenu buildPopupMenu() {
        AgentConfig config = engine.getConfig();
        PopupMenu popup = new PopupMenu();

        // 1. Nhóm thông tin trạng thái (Chỉ đọc)
        statusItem = new MenuItem("Trạng thái: Đang khởi tạo...");
        statusItem.setEnabled(false);

        String endpoint = config.getMasterEndpoint().isEmpty() ? "Chưa cấu hình" : config.getMasterEndpoint();
        serverInfoItem = new MenuItem("Server: " + endpoint + " (" + config.getDeviceName() + ")");
        serverInfoItem.setEnabled(false);

        popup.add(statusItem);
        popup.add(serverInfoItem);
        popup.addSeparator();

        // 2. Nhóm thao tác nhanh với thư mục & đồng bộ
        MenuItem openFolderItem = new MenuItem("Mở thư mục đồng bộ (Explorer)");
        openFolderItem.addActionListener(e -> openSyncFolderInExplorer());

        pauseResumeItem = new MenuItem("Tạm dừng đồng bộ");
        pauseResumeItem.addActionListener(e -> {
            engine.togglePause();
            pauseResumeItem.setLabel(engine.isPaused() ? "Tiếp tục đồng bộ" : "Tạm dừng đồng bộ");
        });

        MenuItem resyncItem = new MenuItem("Kết nối & Đồng bộ lại ngay");
        resyncItem.addActionListener(e -> engine.restartWatcher());

        popup.add(openFolderItem);
        popup.add(pauseResumeItem);
        popup.add(resyncItem);
        popup.addSeparator();

        // 3. Nhóm cài đặt kết nối & thư mục trực tiếp từ Tray
        MenuItem discoverServerItem = new MenuItem("Quét & Đổi Master Server (LAN)...");
        discoverServerItem.addActionListener(e -> openServerDiscovery());

        MenuItem changeFolderItem = new MenuItem("Đổi thư mục đồng bộ...");
        changeFolderItem.addActionListener(e -> changeSyncDirectory());

        popup.add(discoverServerItem);
        popup.add(changeFolderItem);
        popup.addSeparator();

        // 4. Nhóm tài khoản & thoát ứng dụng
        MenuItem logoutItem = new MenuItem("Đăng xuất thiết bị...");
        logoutItem.addActionListener(e -> handleLogout());

        MenuItem exitItem = new MenuItem("Thoát Private Cloud");
        exitItem.addActionListener(e -> {
            engine.close();
            SystemTray.getSystemTray().remove(trayIcon);
            System.exit(0);
        });

        popup.add(logoutItem);
        popup.add(exitItem);

        return popup;
    }

    private void openSyncFolderInExplorer() {
        try {
            File folder = engine.getConfig().getSyncDirectory().toFile();
            if (!folder.exists()) {
                folder.mkdirs();
            }
            Desktop.getDesktop().open(folder);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(null,
                    "Không thể mở thư mục: " + ex.getMessage(),
                    "Lỗi", JOptionPane.ERROR_MESSAGE);
        }
    }

        private void openServerDiscovery() {
        SwingUtilities.invokeLater(() -> {
            AgentConfig config = engine.getConfig();
            // Truyền thêm engine.getNetworkClient() vào constructor
            ServerDiscoveryDialog dialog = new ServerDiscoveryDialog(null, config, engine.getNetworkClient());
            dialog.setVisible(true);

            if (dialog.isConnectedSuccessfully()) {
                serverInfoItem.setLabel("Server: " + config.getMasterEndpoint() + " (" + config.getDeviceName() + ")");
                engine.restartWatcher();
                trayIcon.displayMessage("Đã cập nhật Server",
                        "Đang kết nối tới " + config.getMasterEndpoint(),
                        TrayIcon.MessageType.INFO);
            }
        });
    }


    private void changeSyncDirectory() {
        SwingUtilities.invokeLater(() -> {
            AgentConfig config = engine.getConfig();
            JFileChooser chooser = new JFileChooser(config.getSyncDirectory().toFile());
            chooser.setDialogTitle("Chọn thư mục đồng bộ mới");
            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);

            if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                Path newDir = chooser.getSelectedFile().toPath();
                config.saveSettings(newDir, config.getMasterEndpoint(), config.getAuthToken());
                engine.restartWatcher();
                trayIcon.displayMessage("Đã đổi thư mục đồng bộ",
                        "Thư mục mới: " + newDir,
                        TrayIcon.MessageType.INFO);
            }
        });
    }

    private void handleLogout() {
        SwingUtilities.invokeLater(() -> {
            int confirm = JOptionPane.showConfirmDialog(null,
                    "Bạn có chắc chắn muốn đăng xuất và hủy liên kết máy tính này?",
                    "Đăng xuất Private Cloud",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE);

            if (confirm == JOptionPane.YES_OPTION) {
                AgentConfig config = engine.getConfig();
                // Xóa token nhưng giữ lại thư mục sync và IP server
                config.saveSettings(config.getSyncDirectory(), config.getMasterEndpoint(), "");

                // Mở lại hộp thoại đăng nhập / cấu hình ban đầu
                AgentConfigDialog setupDialog = new AgentConfigDialog(config, engine.getNetworkClient());
                setupDialog.setVisible(true);

                if (setupDialog.isSaved()) {
                    serverInfoItem.setLabel("Server: " + config.getMasterEndpoint() + " (" + config.getDeviceName() + ")");
                    engine.restartWatcher();
                } else {
                    engine.close();
                    SystemTray.getSystemTray().remove(trayIcon);
                    System.exit(0);
                }
            }
        });
    }

    // Vẽ icon đám mây đổi màu theo trạng thái (Xanh dương = Sẵn sàng, Xanh lá = Đang sync, Vàng = Tạm dừng, Đỏ = Lỗi)
    private Image createTrayImage(AgentEngine.SyncState state) {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        Color badgeColor = switch (state) {
            case IDLE -> new Color(45, 115, 220);     // Xanh dương
            case SYNCING -> new Color(40, 167, 69);   // Xanh lá
            case PAUSED -> new Color(240, 173, 78);   // Vàng cam
            case ERROR -> new Color(220, 53, 69);     // Đỏ
        };

        g2.setColor(badgeColor);
        g2.fillRoundRect(1, 3, 14, 10, 6, 6);
        g2.setColor(Color.WHITE);
        g2.fillOval(4, 6, 3, 3);
        g2.fillOval(9, 6, 3, 3);
        g2.dispose();
        return img;
    }
}
