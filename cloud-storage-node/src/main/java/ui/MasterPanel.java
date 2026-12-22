package ui;

import config.NodeConfig;
import dto.auth.UserProfileResponse;
import model.AccountTier;
import model.NodeInfo;
import model.UserRole;
import repository.FirewallRepository;
import repository.UserRepository;
import service.NodeEngine;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

public class MasterPanel extends JPanel {

    private final Color navy = new Color(25, 45, 75);
    private final Color blue = new Color(45, 115, 220);
    private final Color lightBg = new Color(245, 247, 250);
    private final Color successGreen = new Color(40, 167, 69);

    private final Frame parentFrame;
    private final NodeEngine engine;
    private final List<String> sharedLogs;

    private JLabel activeNodesStatLabel;
    private JLabel clusterStorageStatLabel;
    private JLabel userCountStatLabel;
    private JLabel shareUrlStatLabel;

    private DefaultTableModel nodeTableModel;
    private JTable nodeTable;

    private DefaultTableModel userTableModel;
    private JTable userTable;

    private DefaultTableModel firewallTableModel;
    private JTable firewallTable;

    private DefaultListModel<String> logListModel;

    public MasterPanel(Frame parentFrame, NodeEngine engine, List<String> sharedLogs) {
        this.parentFrame = parentFrame;
        this.engine = engine;
        this.sharedLogs = sharedLogs;

        setLayout(new BorderLayout(0, 12));
        setBackground(lightBg);
        setBorder(new EmptyBorder(15, 20, 15, 20));

        add(createStatsBar(), BorderLayout.NORTH);
        add(createMainTabs(), BorderLayout.CENTER);
    }

    private JPanel createStatsBar() {
        JPanel grid = new JPanel(new GridLayout(1, 4, 14, 0));
        grid.setOpaque(false);

        activeNodesStatLabel = new JLabel("0 / 0 Online");
        clusterStorageStatLabel = new JLabel("0 GB");
        userCountStatLabel = new JLabel("0 tài khoản");
        shareUrlStatLabel = new JLabel("Đang khởi tạo...");

        grid.add(createStatCard("Storage Nodes trong cụm", activeNodesStatLabel, blue));
        grid.add(createStatCard("Dung lượng khả dụng Cluster", clusterStorageStatLabel, successGreen));
        grid.add(createStatCard("Tài khoản người dùng (SQLite)", userCountStatLabel, navy));
        grid.add(createStatCard("Base URL Chia sẻ / Tunnel", shareUrlStatLabel, new Color(111, 66, 193)));

        return grid;
    }

    private JPanel createStatCard(String title, JLabel valueLabel, Color accent) {
        JPanel card = new JPanel(new BorderLayout(0, 6));
        card.setBackground(Color.WHITE);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 4, 0, 0, accent),
                new EmptyBorder(12, 14, 12, 14)
        ));

        JLabel titleLbl = new JLabel(title);
        titleLbl.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        titleLbl.setForeground(new Color(100, 110, 125));

        valueLabel.setFont(new Font("Segoe UI", Font.BOLD, 15));
        valueLabel.setForeground(navy);

        card.add(titleLbl, BorderLayout.NORTH);
        card.add(valueLabel, BorderLayout.CENTER);
        return card;
    }

    private JTabbedPane createMainTabs() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(new Font("Segoe UI", Font.BOLD, 13));

        addEmojiTab(tabs, "🖥 Cụm Storage Nodes", createNodesTab());
        addEmojiTab(tabs, "🛡 Tường lửa IP", createFirewallTab());
        addEmojiTab(tabs, "👥 Quản lý Tài khoản & Quota", createUsersTab());
        addEmojiTab(tabs, "📜 Nhật ký hệ thống", createLogsTab());

        return tabs;
    }

    private JPanel createNodesTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 12, 12, 12));

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        toolbar.setBackground(Color.WHITE);

        JButton refreshBtn = styledButton("🔄 Làm mới trạng thái cụm", blue);
        JButton tunnelBtn = styledButton("🌐 Cấu hình Public Tunnel (Ngrok / Cloudflare)", new Color(111, 66, 193));
        JButton copySecretBtn = styledButton("🔑 Copy Cluster Secret", navy);

        toolbar.add(refreshBtn);
        toolbar.add(tunnelBtn);
        toolbar.add(copySecretBtn);
        panel.add(toolbar, BorderLayout.NORTH);

        String[] cols = {"Vai trò", "Tên Node", "IP LAN", "Public Endpoint", "Port", "Còn trống / Tổng", "Trạng thái", "Heartbeat cuối"};
        nodeTableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        nodeTable = new JTable(nodeTableModel);
        nodeTable.setRowHeight(28);
        nodeTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        nodeTable.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 12));

        DefaultTableCellRenderer center = new DefaultTableCellRenderer();
        center.setHorizontalAlignment(JLabel.CENTER);
        nodeTable.getColumnModel().getColumn(0).setCellRenderer(center);
        nodeTable.getColumnModel().getColumn(2).setCellRenderer(center);
        nodeTable.getColumnModel().getColumn(4).setCellRenderer(center);
        nodeTable.getColumnModel().getColumn(6).setCellRenderer(center);

        panel.add(new JScrollPane(nodeTable), BorderLayout.CENTER);

        refreshBtn.addActionListener(e -> refreshAll());

        tunnelBtn.addActionListener(e -> {
            NodeConfig cfg = engine.getConfig();
            TunnelDialog dialog = new TunnelDialog(parentFrame, cfg.getNodeName(), cfg.getTunnelWebUrl(), cfg.getTunnelTcpEndpoint());
            dialog.setVisible(true);
            if (dialog.isConfirmed()) {
                cfg.saveTunnelConfig(dialog.getTunnelWebUrl(), dialog.getTunnelTcpEndpoint());
                refreshAll();
                JOptionPane.showMessageDialog(this, "Đã lưu cấu hình Tunnel Endpoint thành công!");
            }
        });

        copySecretBtn.addActionListener(e -> {
            String secret = engine.getConfig().getClusterSecret();
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(secret), null);
            JOptionPane.showMessageDialog(this, "Đã sao chép Cluster Secret: " + secret);
        });

        return panel;
    }

    private JPanel createFirewallTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 12, 12, 12));

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        toolbar.setBackground(Color.WHITE);
        JButton blockBtn = styledButton("⛔ Chặn IP", new Color(180, 45, 55));
        JButton unblockBtn = styledButton("✅ Bỏ chặn IP đã chọn", successGreen);
        JButton refreshBtn = styledButton("🔄 Làm mới", blue);
        toolbar.add(blockBtn);
        toolbar.add(unblockBtn);
        toolbar.add(refreshBtn);
        JPanel heading = new JPanel(new BorderLayout(0, 6));
        heading.setBackground(Color.WHITE);
        JLabel note = new JLabel("Danh sách này chặn IP truy cập TCP vào ứng dụng Private Cloud; không thay đổi Windows Defender Firewall.");
        note.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        note.setForeground(new Color(100, 110, 125));
        heading.add(toolbar, BorderLayout.NORTH);
        heading.add(note, BorderLayout.SOUTH);
        panel.add(heading, BorderLayout.NORTH);

        firewallTableModel = new DefaultTableModel(
                new String[]{"IP bị chặn", "Lý do", "Thời điểm"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        firewallTable = new JTable(firewallTableModel);
        firewallTable.setRowHeight(28);
        firewallTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        panel.add(new JScrollPane(firewallTable), BorderLayout.CENTER);

        blockBtn.addActionListener(e -> {
            String ip = JOptionPane.showInputDialog(this, "Địa chỉ IP cần chặn:", "Chặn IP",
                    JOptionPane.QUESTION_MESSAGE);
            if (ip == null || ip.isBlank()) {
                return;
            }
            String reason = JOptionPane.showInputDialog(this, "Lý do (không bắt buộc):", "Chặn IP",
                    JOptionPane.QUESTION_MESSAGE);
            try {
                engine.getMasterCoordinator().getFirewallRepository().blockIp(
                        ip.trim(), reason == null ? "" : reason.trim());
                refreshAll();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Không thể chặn IP", JOptionPane.ERROR_MESSAGE);
            }
        });
        unblockBtn.addActionListener(e -> {
            int row = firewallTable.getSelectedRow();
            if (row < 0) {
                JOptionPane.showMessageDialog(this, "Vui lòng chọn một IP trong bảng.");
                return;
            }
            String ip = firewallTableModel.getValueAt(row, 0).toString();
            try {
                engine.getMasterCoordinator().getFirewallRepository().unblockIp(ip);
                refreshAll();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Không thể bỏ chặn IP", JOptionPane.ERROR_MESSAGE);
            }
        });
        refreshBtn.addActionListener(e -> refreshAll());
        return panel;
    }

    private JPanel createUsersTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 12, 12, 12));

        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        toolbar.setBackground(Color.WHITE);

        JButton addUserBtn = styledButton("➕ Thêm người dùng mới", successGreen);
        JButton editPermBtn = styledButton("✏ Sửa quyền & Hạn mức (Quota)", blue);
        JButton toggleUserBtn = styledButton("⏸ Vô hiệu hóa / Kích hoạt", new Color(111, 66, 193));
        JButton refreshUserBtn = styledButton("🔄 Làm mới", navy);

        toolbar.add(addUserBtn);
        toolbar.add(editPermBtn);
        toolbar.add(toggleUserBtn);
        toolbar.add(refreshUserBtn);
        panel.add(toolbar, BorderLayout.NORTH);

        String[] cols = {"User ID", "Tên đăng nhập", "Email", "Vai trò", "Gói tài khoản", "Đã dùng", "Hạn mức (Quota)", "Trạng thái"};
        userTableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        userTable = new JTable(userTableModel);
        userTable.setRowHeight(28);
        userTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        userTable.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 12));
        userTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        panel.add(new JScrollPane(userTable), BorderLayout.CENTER);

        addUserBtn.addActionListener(e -> showCreateUserDialog());

        editPermBtn.addActionListener(e -> {
            int row = userTable.getSelectedRow();
            if (row < 0) {
                JOptionPane.showMessageDialog(this, "Vui lòng chọn một tài khoản trong bảng.");
                return;
            }
            String userId = userTableModel.getValueAt(row, 0).toString();
            UserRepository userRepo = engine.getMasterCoordinator().getUserRepository();
            UserProfileResponse target = userRepo.findAllUsersForAdmin().stream()
                    .map(UserRepository.AdminUserProfile::profile)
                    .filter(u -> u.userId().equals(userId))
                    .findFirst().orElse(null);
            if (target == null) {
                return;
            }

            UserPermissionDialog dialog = new UserPermissionDialog(parentFrame, target);
            dialog.setVisible(true);
            if (dialog.isConfirmed()) {
                userRepo.updateUserQuotaAndRole(userId, dialog.getSelectedRole(), dialog.getSelectedTier(), dialog.getSelectedQuotaBytes());
                refreshAll();
            }
        });

        toggleUserBtn.addActionListener(e -> {
            int row = userTable.getSelectedRow();
            if (row < 0) {
                JOptionPane.showMessageDialog(this, "Vui lòng chọn một tài khoản trong bảng.");
                return;
            }
            String userId = userTableModel.getValueAt(row, 0).toString();
            boolean enabled = "Đang hoạt động".equals(userTableModel.getValueAt(row, 7));
            boolean nextEnabled = !enabled;
            String action = nextEnabled ? "kích hoạt" : "vô hiệu hóa";
            if (JOptionPane.showConfirmDialog(this,
                    "Bạn có chắc muốn " + action + " tài khoản này?",
                    "Xác nhận trạng thái tài khoản", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
                return;
            }
            try {
                engine.getMasterCoordinator().getUserRepository().setUserEnabled(userId, nextEnabled);
                refreshAll();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Không thể cập nhật tài khoản", JOptionPane.ERROR_MESSAGE);
            }
        });

        refreshUserBtn.addActionListener(e -> refreshAll());

        return panel;
    }

    private void showCreateUserDialog() {
        JTextField userField = new JTextField();
        JTextField emailField = new JTextField();
        JPasswordField passField = new JPasswordField();
        JComboBox<UserRole> roleBox = new JComboBox<>(UserRole.values());
        JComboBox<AccountTier> tierBox = new JComboBox<>(AccountTier.values());

        JPanel form = new JPanel(new GridLayout(5, 2, 8, 8));
        form.add(new JLabel("Tên đăng nhập:"));
        form.add(userField);
        form.add(new JLabel("Email:"));
        form.add(emailField);
        form.add(new JLabel("Mật khẩu:"));
        form.add(passField);
        form.add(new JLabel("Vai trò:"));
        form.add(roleBox);
        form.add(new JLabel("Gói dung lượng:"));
        form.add(tierBox);

        int res = JOptionPane.showConfirmDialog(this, form, "Tạo tài khoản người dùng mới", JOptionPane.OK_CANCEL_OPTION);
        if (res == JOptionPane.OK_OPTION) {
            try {
                UserRepository userRepo = engine.getMasterCoordinator().getUserRepository();
                AccountTier tier = (AccountTier) tierBox.getSelectedItem();
                userRepo.createUser(
                        userField.getText(),
                        emailField.getText(),
                        new String(passField.getPassword()),
                        (UserRole) roleBox.getSelectedItem(),
                        tier,
                        tier.getDefaultQuotaBytes()
                );
                refreshAll();
            } catch (Exception ex) {
                JOptionPane.showMessageDialog(this, ex.getMessage(), "Lỗi tạo tài khoản", JOptionPane.ERROR_MESSAGE);
            }
        }
    }

    private JPanel createLogsTab() {
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setBackground(Color.WHITE);
        panel.setBorder(new EmptyBorder(12, 12, 12, 12));
        logListModel = new DefaultListModel<>();
        for (String s : sharedLogs) {
            logListModel.addElement(s);
        }
        JList logList = new JList<>(logListModel);
        logList.setFont(new Font("Consolas", Font.PLAIN, 12));
        logList.setBackground(new Color(248, 250, 252));
        panel.add(new JScrollPane(logList), BorderLayout.CENTER);
        return panel;
    }

    public void appendLog(String msg) {
        if (logListModel != null) {
            if (logListModel.size() > 300) {
                logListModel.remove(0);
            }
            logListModel.addElement(msg);
        }
    }

    private JButton styledButton(String text, Color bg) {

        String displayText = text;
        int spaceIdx = text.indexOf(' ');
        if (spaceIdx > 0 && text.codePointAt(0) > 0x2000) {
            String icon = text.substring(0, spaceIdx);
            String label = text.substring(spaceIdx + 1);
            displayText = "<html><span style='font-family:\"Segoe UI Emoji\";'>" + icon + "</span> "
                    + "<span style='font-family:\"Segoe UI\";'>" + label + "</span></html>";
        }

        JButton btn = new JButton(displayText);
        btn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        btn.setForeground(Color.WHITE);
        btn.setBackground(bg);
        btn.setFocusPainted(false);
        btn.setBorder(new EmptyBorder(7, 12, 7, 12));
        btn.setCursor(new Cursor(Cursor.HAND_CURSOR));
        return btn;
    }

    private void addEmojiTab(JTabbedPane tabs, String title, Component component) {
        String displayTitle = title;
        int spaceIdx = title.indexOf(' ');
        if (spaceIdx > 0 && title.codePointAt(0) > 0x2000) {
            String icon = title.substring(0, spaceIdx);
            String label = title.substring(spaceIdx + 1);
            displayTitle = "<html><span style='font-family:\"Segoe UI Emoji\";'>" + icon + "</span> "
                    + "<span style='font-family:\"Segoe UI\";'>" + label + "</span></html>";
        }
        tabs.addTab(displayTitle, component);
    }

    public void refreshAll() {
        if (engine.getMasterCoordinator() == null) {
            return;
        }
        List<NodeInfo> nodes = engine.getClusterNodes();
        long onlineCount = nodes.stream().filter(n -> n.status() == NodeInfo.NodeStatus.ONLINE).count();
        long totalFree = nodes.stream().filter(n -> n.status() == NodeInfo.NodeStatus.ONLINE).mapToLong(NodeInfo::freeSpace).sum();
        long totalCap = nodes.stream().mapToLong(NodeInfo::totalCapacity).sum();
        activeNodesStatLabel.setText(onlineCount + " / " + nodes.size() + " Online");
        clusterStorageStatLabel.setText(formatBytes(totalFree) + " trống / " + formatBytes(totalCap));
        shareUrlStatLabel.setText(engine.getShareBaseUrl());
        SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss dd/MM");
        nodeTableModel.setRowCount(0);
        for (NodeInfo n : nodes) {
            String capStr = formatBytes(n.freeSpace()) + " / " + formatBytes(n.totalCapacity());
            String statusStr = (n.status() == NodeInfo.NodeStatus.ONLINE) ? "● ONLINE" : "○ OFFLINE";
            String pubEp = (n.publicEndpoint() != null && !n.publicEndpoint().isBlank()) ? n.publicEndpoint() : "--";
            nodeTableModel.addRow(new Object[]{
                n.role().name(),
                n.nodeName(),
                n.lanIpAddress(),
                pubEp,
                n.port(),
                capStr,
                statusStr,
                sdf.format(new Date(n.lastHeartbeat()))
            });
        }
        UserRepository userRepo = engine.getMasterCoordinator().getUserRepository();
        if (userRepo != null) {
            List<UserRepository.AdminUserProfile> users = userRepo.findAllUsersForAdmin();
            userCountStatLabel.setText(users.size() + " tài khoản");
            userTableModel.setRowCount(0);
            for (UserRepository.AdminUserProfile adminUser : users) {
                UserProfileResponse u = adminUser.profile();
                userTableModel.addRow(new Object[]{
                    u.userId(),
                    u.username(),
                    u.email(),
                    u.role().name(),
                    u.tier().name(),
                    formatBytes(u.usedStorage()),
                    formatBytes(u.storageQuota()),
                    adminUser.enabled() ? "Đang hoạt động" : "Đã vô hiệu hóa"
                });
            }
        }
        if (engine.getMasterCoordinator().getFirewallRepository() != null) {
            List<FirewallRepository.FirewallRule> rules
                    = engine.getMasterCoordinator().getFirewallRepository().findBlockedIps();
            firewallTableModel.setRowCount(0);
            SimpleDateFormat firewallDateFormat = new SimpleDateFormat("HH:mm:ss dd/MM/yyyy");
            for (FirewallRepository.FirewallRule rule : rules) {
                firewallTableModel.addRow(new Object[]{
                    rule.ipAddress(),
                    rule.reason(),
                    firewallDateFormat.format(new Date(rule.createdAt()))
                });
            }
        }
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format("%.1f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format("%.2f GB", gb);
    }
}
