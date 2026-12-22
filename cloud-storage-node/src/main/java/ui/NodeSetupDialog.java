package ui;

import config.NodeConfig;
import model.NodeInfo;
import network.tunnel.EndpointParser;
import network.udp.LanDiscoveryService;
import protocol.binary.BinarySerializer;
import service.NodeEngine;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;

public class NodeSetupDialog extends JDialog {

    private record DiscoveredMaster(String nodeId, String nodeName, String ip, int port) {

    }

    private final Color navy = new Color(25, 45, 75);
    private final Color blue = new Color(45, 115, 100);
    private final Color lightBg = new Color(245, 247, 250);
    private final Color successGreen = new Color(40, 167, 69);

    private final NodeEngine engine;
    private final NodeConfig config;

    private final JTextField nodeNameField;
    private final JSpinner maxStorageGbSpinner;
    private final JCheckBox upnpCheck;
    private final JCheckBox masterAllowStorageCheck;

    private final JRadioButton masterRadio;
    private final JRadioButton slaveRadio;

    private final JTable lanNodeTable;
    private final DefaultTableModel lanTableModel;
    private final JLabel scanStatusLabel;
    private final JButton rescanButton;

    private final JPanel slaveAuthPanel;
    private final JTextField masterEndpointField;
    private final JTextField adminUserField;
    private final JPasswordField adminPassField;
    private final JCheckBox reuseMasterBindingCheck;
    private final JLabel savedBindingHint;

    private final List<DiscoveredMaster> discoveredMasters = new ArrayList<>();
    private boolean setupCompleted = false;

    public NodeSetupDialog(Frame owner, NodeEngine engine) {
        super(owner, "Thiết lập Storage Node (Master / Slave)", true);
        this.engine = engine;
        this.config = engine.getConfig();

        setSize(740, 660);
        setLocationRelativeTo(owner);
        setResizable(false);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        JPanel root = new JPanel(new BorderLayout(0, 12));
        root.setBackground(Color.WHITE);
        root.setBorder(new EmptyBorder(18, 22, 18, 22));

        // 1. Header
        JPanel headerPanel = new JPanel(new BorderLayout(0, 4));
        headerPanel.setBackground(Color.WHITE);
        JLabel titleLabel = new JLabel("Cấu hình Storage Node — Kiến trúc Phân tán");
        titleLabel.setFont(new Font("Segoe UI", Font.BOLD, 19));
        titleLabel.setForeground(navy);

        JLabel subtitleLabel = new JLabel("Đặt tên Node, giới hạn dung lượng và chọn vai trò Master điều phối hoặc Slave lưu trữ.");
        subtitleLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        subtitleLabel.setForeground(new Color(100, 110, 125));

        headerPanel.add(titleLabel, BorderLayout.NORTH);
        headerPanel.add(subtitleLabel, BorderLayout.SOUTH);
        root.add(headerPanel, BorderLayout.NORTH);

        // 2. Center
        JPanel centerPanel = new JPanel();
        centerPanel.setLayout(new BoxLayout(centerPanel, BoxLayout.Y_AXIS));
        centerPanel.setBackground(Color.WHITE);

        // 2A. Thông tin định danh & Dung lượng Node
        JPanel identityPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 6));
        identityPanel.setBackground(lightBg);
        identityPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(220, 226, 235)),
                new EmptyBorder(4, 8, 4, 8)
        ));
        identityPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));
        identityPanel.setAlignmentX(Component.LEFT_ALIGNMENT);

        nodeNameField = new JTextField(config.getNodeName(), 16);
        long currentGb = Math.max(1, config.getMaxCapacityBytes() / (1024L * 1024L * 1024L));
        maxStorageGbSpinner = new JSpinner(new SpinnerNumberModel((int) currentGb, 1, 10000, 10));
        upnpCheck = new JCheckBox("Tự mở Port (UPnP)", config.isEnableUpnp());
        upnpCheck.setOpaque(false);

        identityPanel.add(new JLabel("Tên Node:"));
        identityPanel.add(nodeNameField);
        identityPanel.add(new JLabel("Giới hạn (GB):"));
        identityPanel.add(maxStorageGbSpinner);
        identityPanel.add(upnpCheck);

        centerPanel.add(identityPanel);
        centerPanel.add(Box.createVerticalStrut(10));

        // 2B. Quét LAN UDP Auto-Discovery
        JPanel lanPanel = new JPanel(new BorderLayout(6, 6));
        lanPanel.setBackground(Color.WHITE);
        lanPanel.setBorder(BorderFactory.createTitledBorder("1. Quét Master Node trong mạng LAN (UDP Port " + config.getUdpDiscoveryPort() + ")"));
        lanPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        lanPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 195));

        JPanel scanTopBar = new JPanel(new BorderLayout(8, 0));
        scanTopBar.setBackground(Color.WHITE);

        rescanButton = new JButton("🔍 Quét lại LAN");
        rescanButton.setFont(new Font("Segoe UI", Font.BOLD, 12));
        rescanButton.setForeground(Color.WHITE);
        rescanButton.setBackground(blue);
        rescanButton.setFocusPainted(false);
        rescanButton.setOpaque(true);

        scanStatusLabel = new JLabel("Sẵn sàng quét...");
        scanStatusLabel.setFont(new Font("Segoe UI ", Font.ITALIC, 12));

        scanTopBar.add(rescanButton, BorderLayout.WEST);
        scanTopBar.add(scanStatusLabel, BorderLayout.EAST);
        lanPanel.add(scanTopBar, BorderLayout.NORTH);

        String[] cols = {"Tên Master Node", "Địa chỉ IP LAN", "Cổng TCP", "Node ID"};
        lanTableModel = new DefaultTableModel(cols, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        lanNodeTable = new JTable(lanTableModel);
        lanNodeTable.setRowHeight(24);
        DefaultTableCellRenderer centerRenderer = new DefaultTableCellRenderer();
        centerRenderer.setHorizontalAlignment(JLabel.CENTER);
        lanNodeTable.getColumnModel().getColumn(1).setCellRenderer(centerRenderer);
        lanNodeTable.getColumnModel().getColumn(2).setCellRenderer(centerRenderer);

        JScrollPane tableScroll = new JScrollPane(lanNodeTable);
        tableScroll.setPreferredSize(new Dimension(660, 110));
        lanPanel.add(tableScroll, BorderLayout.CENTER);

        centerPanel.add(lanPanel);
        centerPanel.add(Box.createVerticalStrut(10));

        // 2C. Chọn vai trò Master / Slave
        JPanel rolePanel = new JPanel(new GridLayout(1, 2, 12, 0));
        rolePanel.setBackground(Color.WHITE);
        rolePanel.setBorder(BorderFactory.createTitledBorder("2. Chọn vai trò vận hành"));
        rolePanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        rolePanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 105));

        JPanel masterBox = new JPanel(new BorderLayout());
        masterBox.setBackground(lightBg);
        masterBox.setBorder(new EmptyBorder(6, 8, 6, 8));
        masterRadio = new JRadioButton("<html><b>MASTER NODE</b><br><font color='#555555'>Chạy SQLite DB, Web Server & Điều phối cụm</font></html>", config.isMaster());
        masterRadio.setOpaque(false);
        masterAllowStorageCheck = new JCheckBox(
                "Cho phép Master lưu trữ Chunk File", config.isMasterFileStorageEnabled());
        masterAllowStorageCheck.setOpaque(false);
        masterAllowStorageCheck.setFont(new Font("Segoe UI", Font.PLAIN, 11));
        masterBox.add(masterRadio, BorderLayout.CENTER);
        masterBox.add(masterAllowStorageCheck, BorderLayout.SOUTH);

        slaveRadio = new JRadioButton("<html><b>SLAVE NODE</b><br><font color='#555555'>Lưu trữ Chunk phân tán & Đồng bộ về Master</font></html>", !config.isMaster());
        slaveRadio.setBackground(lightBg);
        slaveRadio.setBorder(new EmptyBorder(6, 10, 6, 10));

        ButtonGroup roleGroup = new ButtonGroup();
        roleGroup.add(masterRadio);
        roleGroup.add(slaveRadio);

        rolePanel.add(masterBox);
        rolePanel.add(slaveRadio);

        centerPanel.add(rolePanel);
        centerPanel.add(Box.createVerticalStrut(10));

        // 2D. Form xác thực liên kết Slave -> Master
        slaveAuthPanel = new JPanel(new GridLayout(4, 2, 10, 8));
        slaveAuthPanel.setBackground(lightBg);
        slaveAuthPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder("3. Xác thực tài khoản Admin trên Master (Dành cho Slave)"),
                new EmptyBorder(6, 10, 8, 10)
        ));
        slaveAuthPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        slaveAuthPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 145));

        String initialMasterEp = config.getMasterHost().isBlank()
                ? "127.0.0.1:9000"
                : config.getMasterHost() + ":" + config.getMasterTcpPort();

        masterEndpointField = new JTextField(initialMasterEp);
        adminUserField = new JTextField("admin");
        adminPassField = new JPasswordField();
        reuseMasterBindingCheck = new JCheckBox("Dùng liên kết Master đã lưu", canReuseMasterBinding(initialMasterEp));
        reuseMasterBindingCheck.setOpaque(false);
        savedBindingHint = new JLabel("Không cần nhập lại mật khẩu nếu địa chỉ Master không đổi.");
        savedBindingHint.setFont(new Font("Segoe UI", Font.ITALIC, 11));
        savedBindingHint.setForeground(Color.GRAY);

        slaveAuthPanel.add(new JLabel("Master (IP:Port):"));
        slaveAuthPanel.add(masterEndpointField);
        slaveAuthPanel.add(reuseMasterBindingCheck);
        slaveAuthPanel.add(savedBindingHint);
        slaveAuthPanel.add(new JLabel("Tài khoản Admin:"));
        slaveAuthPanel.add(adminUserField);
        slaveAuthPanel.add(new JLabel("Mật khẩu Admin:"));
        slaveAuthPanel.add(adminPassField);

        centerPanel.add(slaveAuthPanel);
        root.add(centerPanel, BorderLayout.CENTER);

        // 3. Footer
        JPanel bottomPanel = new JPanel(new BorderLayout());
        bottomPanel.setBackground(Color.WHITE);

        JLabel hintLabel = new JLabel("Mật khẩu admin ban đầu được tạo ngẫu nhiên và in một lần trong console Master.");
        hintLabel.setFont(new Font("Segoe UI", Font.ITALIC, 11));
        hintLabel.setForeground(Color.GRAY);

        JPanel btnRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        btnRight.setBackground(Color.WHITE);
        JButton cancelButton = new JButton("Hủy");
        cancelButton.addActionListener(e -> dispose());
        JButton confirmButton = new JButton("LƯU & KHỞI CHẠY NODE");
        confirmButton.setFont(new Font("Segoe UI", Font.BOLD, 13));
        confirmButton.setForeground(Color.WHITE);
        confirmButton.setBackground(successGreen);
        confirmButton.setFocusPainted(false);
        confirmButton.addActionListener(e -> confirmSetup());
        btnRight.add(cancelButton);
        btnRight.add(confirmButton);
        bottomPanel.add(hintLabel, BorderLayout.WEST);
        bottomPanel.add(btnRight, BorderLayout.EAST);
        root.add(bottomPanel, BorderLayout.SOUTH);
        setContentPane(root);
        masterRadio.addActionListener(e -> updateRoleControls());
        slaveRadio.addActionListener(e -> updateRoleControls());
        rescanButton.addActionListener(e -> performRealLanScan());
        lanNodeTable.getSelectionModel().addListSelectionListener(e -> {
            int row = lanNodeTable.getSelectedRow();
            if (row >= 0 && row < discoveredMasters.size()) {
                DiscoveredMaster m = discoveredMasters.get(row);
                masterEndpointField.setText(m.ip() + ":" + m.port());
            }
        });
        masterEndpointField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) { updateSavedBindingOption(); }
            @Override
            public void removeUpdate(DocumentEvent e) { updateSavedBindingOption(); }
            @Override
            public void changedUpdate(DocumentEvent e) { updateSavedBindingOption(); }
        });
        reuseMasterBindingCheck.addActionListener(e -> updateCredentialControls());
        updateRoleControls();
        updateSavedBindingOption();
        SwingUtilities.invokeLater(this::performRealLanScan);
    }

    private boolean canReuseMasterBinding(String endpoint) {
        EndpointParser.HostPort parsed = EndpointParser.parse(endpoint, 9000);
        return parsed != null && config.hasSavedMasterBinding(parsed.host(), parsed.port());
    }

    private void updateSavedBindingOption() {
        boolean eligible = canReuseMasterBinding(masterEndpointField.getText().trim());
        reuseMasterBindingCheck.setEnabled(slaveRadio.isSelected() && eligible);
        if (!eligible) reuseMasterBindingCheck.setSelected(false);
        updateCredentialControls();
    }

    private void updateCredentialControls() {
        boolean credentialsRequired = slaveRadio.isSelected() && !reuseMasterBindingCheck.isSelected();
        adminUserField.setEnabled(credentialsRequired);
        adminPassField.setEnabled(credentialsRequired);
        savedBindingHint.setEnabled(slaveRadio.isSelected());
    }

    private void updateRoleControls() {
        boolean isSlave = slaveRadio.isSelected();
        masterAllowStorageCheck.setEnabled(!isSlave);
        for (Component c : slaveAuthPanel.getComponents()) {
            c.setEnabled(isSlave);
        }
        updateSavedBindingOption();
    }

    private void performRealLanScan() {
        rescanButton.setEnabled(false);
        scanStatusLabel.setText("Đang phát UDP Broadcast tìm Master...");
        lanTableModel.setRowCount(0);
        discoveredMasters.clear();
        CompletableFuture.runAsync(() -> {
            try (LanDiscoveryService scanner = new LanDiscoveryService(config, (packet, senderIp) -> {
                if (packet.role() == NodeInfo.NodeRole.MASTER) {
                    SwingUtilities.invokeLater(() -> {
                        boolean exists = discoveredMasters.stream().anyMatch(m -> m.nodeId().equals(packet.senderId()));
                        if (!exists) {
                            DiscoveredMaster m = new DiscoveredMaster(packet.senderId(), packet.senderName(), senderIp, packet.servicePort());
                            discoveredMasters.add(m);
                            lanTableModel.addRow(new Object[]{m.nodeName(), m.ip(), m.port(), m.nodeId()});
                            scanStatusLabel.setText("Tìm thấy " + discoveredMasters.size() + " Master Node.");
                        }
                    });
                }
            })) {
                scanner.start();
                scanner.broadcastDiscoverRequest();
                Thread.sleep(1800);
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> scanStatusLabel.setText("Lỗi quét LAN: " + ex.getMessage()));
            } finally {
                SwingUtilities.invokeLater(() -> {
                    rescanButton.setEnabled(true);
                    if (discoveredMasters.isEmpty()) {
                        scanStatusLabel.setText("Không tìm thấy Master Node nào qua UDP Broadcast.");
                    }
                });
            }
        });
    }

    private void confirmSetup() {
        String nodeName = nodeNameField.getText().trim();
        if (nodeName.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập tên Node.", "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            long maxGb = ((Number) maxStorageGbSpinner.getValue()).longValue();
            config.saveGeneralSettings(nodeName, config.getStorageDir(), maxGb, upnpCheck.isSelected());
            if (masterRadio.isSelected()) {
                config.saveNodeBinding(NodeInfo.NodeRole.MASTER, "", 9000, config.getClusterSecret());
                engine.setMasterFileStorageEnabled(masterAllowStorageCheck.isSelected());
                setupCompleted = true;
                dispose();
                return;
            }
// Chế độ SLAVE: Gửi NODE_AUTH_REQ thật tới Master
            String endpoint = masterEndpointField.getText().trim();
            EndpointParser.HostPort hp = EndpointParser.parse(endpoint, 9000);
            if (hp == null) {
                JOptionPane.showMessageDialog(this, "Địa chỉ Master không hợp lệ (VD: 192.168.1.10:9000).", "Lỗi", JOptionPane.ERROR_MESSAGE);
                return;
            }
            if (reuseMasterBindingCheck.isSelected() && canReuseMasterBinding(endpoint)) {
                config.saveNodeBinding(
                        NodeInfo.NodeRole.SLAVE, hp.host(), hp.port(), config.getClusterSecret());
                setupCompleted = true;
                dispose();
                return;
            }
            String user = adminUserField.getText().trim();
            String pass = new String(adminPassField.getPassword());
            BinarySerializer.NodeAuthResponse res = engine.linkToMaster(endpoint, user, pass);
            if (res.success()) {
                JOptionPane.showMessageDialog(this, res.message(), "Liên kết thành công", JOptionPane.INFORMATION_MESSAGE);
                setupCompleted = true;
                dispose();
            } else {
                JOptionPane.showMessageDialog(this, res.message(), "Từ chối liên kết", JOptionPane.ERROR_MESSAGE);
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Lỗi cấu hình Node: " + ex.getMessage(), "Lỗi", JOptionPane.ERROR_MESSAGE);
        }
    }

    public boolean isSetupCompleted() {
        return setupCompleted;
    }
}
