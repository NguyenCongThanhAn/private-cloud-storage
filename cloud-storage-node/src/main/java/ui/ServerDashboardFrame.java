package ui;

import config.NodeConfig;
import model.NodeInfo;
import service.NodeEngine;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ServerDashboardFrame extends JFrame {

    private final Color navy = new Color(25, 45, 75);
    private final NodeEngine engine;
    private final List<String> activityLogs = Collections.synchronizedList(new ArrayList<>());

    private MasterPanel masterPanel;
    private SlavePanel slavePanel;
    private JLabel statusBadge;

    public ServerDashboardFrame(NodeEngine engine) {
        this.engine = engine;
        NodeConfig config = engine.getConfig();
        NodeInfo.NodeRole role = config.getRole();

        setTitle("Private Cloud Storage Node — " + config.getNodeName() + " [" + role.name() + "]");
        setSize(1100, 720);
        setMinimumSize(new Dimension(920, 580));
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setLocationRelativeTo(null);

        // Đăng ký nhận log từ NodeEngine đẩy lên UI an toàn
        engine.setLogListener(msg -> SwingUtilities.invokeLater(() -> {
            if (activityLogs.size() > 300) {
                activityLogs.remove(0);
            }
            activityLogs.add(msg);
            if (masterPanel != null) masterPanel.appendLog(msg);
            if (slavePanel != null) slavePanel.appendLog(msg);
        }));

        engine.setStateChangeListener(running -> SwingUtilities.invokeLater(() -> {
            updateStatusBadge(running);
            if (running) {
                if (masterPanel != null) masterPanel.refreshAll();
                if (slavePanel != null) slavePanel.refreshStats();
            }
        }));

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                int confirm = JOptionPane.showConfirmDialog(ServerDashboardFrame.this,
                        "Dừng Storage Node và thoát chương trình?",
                        "Xác nhận thoát", JOptionPane.YES_NO_OPTION);
                if (confirm == JOptionPane.YES_OPTION) {
                    engine.stopAsync().whenComplete((v, ex) -> System.exit(0));
                }
            }
        });

        JPanel root = new JPanel(new BorderLayout());
        root.add(createHeader(config), BorderLayout.NORTH);

        if (config.isMaster()) {
            this.masterPanel = new MasterPanel(this, engine, activityLogs);
            root.add(masterPanel, BorderLayout.CENTER);
        } else {
            this.slavePanel = new SlavePanel(engine, activityLogs);
            root.add(slavePanel, BorderLayout.CENTER);
        }

        setContentPane(root);

        // Tự động khởi động NodeEngine khi mở Dashboard
        engine.startAsync().exceptionally(ex -> {
            SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(this,
                    "Lỗi khởi động Node: " + ex.getMessage(),
                    "Lỗi hệ thống", JOptionPane.ERROR_MESSAGE));
            return null;
        });
    }

    private JPanel createHeader(NodeConfig config) {
        JPanel header = new JPanel(new BorderLayout(15, 0));
        header.setBackground(navy);
        header.setBorder(new EmptyBorder(14, 22, 14, 22));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        left.setOpaque(false);

        JLabel icon = new JLabel(config.isMaster() ? "🗄" : "💾");
        icon.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 28));
        icon.setForeground(Color.WHITE);
        JPanel titleGroup = new JPanel();
        titleGroup.setLayout(new BoxLayout(titleGroup, BoxLayout.Y_AXIS));
        titleGroup.setOpaque(false);

        JLabel title = new JLabel("PRIVATE CLOUD STORAGE NODE — " + config.getNodeName());
        title.setFont(new Font("Segoe UI", Font.BOLD, 17));
        title.setForeground(Color.WHITE);

        String modeText = config.isMaster()
                ? "Chế độ: MASTER NODE (SQLite DB + Web Server :" + config.getWebPort() + " + TCP :" + config.getTcpPort() + ")"
                : "Chế độ: SLAVE NODE (Lưu trữ phân tán — Master: " + config.getMasterHost() + ":" + config.getMasterTcpPort() + ")";

        JLabel subtitle = new JLabel(modeText);
        subtitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        subtitle.setForeground(new Color(195, 215, 240));

        titleGroup.add(title);
        titleGroup.add(subtitle);
        left.add(icon);
        left.add(titleGroup);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.setOpaque(false);

        statusBadge = new JLabel(" ĐANG KHỞI ĐỘNG... ");
        statusBadge.setOpaque(true);
        statusBadge.setBackground(new Color(255, 193, 7));
        statusBadge.setForeground(Color.BLACK);
        statusBadge.setFont(new Font("Segoe UI", Font.BOLD, 12));
        statusBadge.setBorder(new EmptyBorder(5, 10, 5, 10));

        JButton resetBtn = new JButton("⚙ Cấu hình lại Node");
        resetBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        resetBtn.setForeground(Color.WHITE);
        resetBtn.setBackground(new Color(45, 75, 120));
        resetBtn.setFocusPainted(false);
        resetBtn.setCursor(new Cursor(Cursor.HAND_CURSOR));
        resetBtn.addActionListener(e -> reconfigureNode());

        right.add(statusBadge);
        right.add(resetBtn);

        header.add(left, BorderLayout.WEST);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private void updateStatusBadge(boolean running) {
        if (running) {
            String roleStr = engine.getConfig().isMaster() ? "MASTER ONLINE" : "SLAVE ONLINE";
            statusBadge.setText(" ● " + roleStr + " (" + engine.getLocalLanIp() + ") ");
            statusBadge.setBackground(new Color(40, 167, 69));
            statusBadge.setForeground(Color.WHITE);
        } else {
            statusBadge.setText(" ○ OFFLINE ");
            statusBadge.setBackground(new Color(220, 53, 69));
            statusBadge.setForeground(Color.WHITE);
        }
    }

    private void reconfigureNode() {
        int confirm = JOptionPane.showConfirmDialog(this,
                "Hệ thống sẽ tạm dừng Node hiện tại để cấu hình lại vai trò Master/Slave. Tiếp tục?",
                "Cấu hình lại Node", JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        engine.stopAsync().thenRun(() -> SwingUtilities.invokeLater(() -> {
            NodeSetupDialog setupDialog = new NodeSetupDialog(this, engine);
            setupDialog.setVisible(true);
            if (setupDialog.isSetupCompleted()) {
                dispose();
                new ServerDashboardFrame(engine).setVisible(true);
            } else {
                engine.startAsync();
            }
        }));
    }
}
