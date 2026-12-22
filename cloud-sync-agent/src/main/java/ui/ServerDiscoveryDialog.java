package ui;

import config.AgentConfig;
import network.AgentNetworkClient;
import network.AgentNetworkClient.HostPort;
import protocol.CloudConstants;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.net.InetSocketAddress;
import java.net.Socket;

public class ServerDiscoveryDialog extends JDialog {

    private final AgentConfig agentConfig;
    private final AgentNetworkClient networkClient;

    private final JTextField hostField;
    private final JTextField portField;
    private final JButton scanButton;
    private final JButton connectButton;
    private final JLabel statusLabel;
    private final JTable serverTable;
    private final DefaultTableModel tableModel;

    private boolean connectedSuccessfully = false;

    public ServerDiscoveryDialog(Frame owner, AgentConfig agentConfig, AgentNetworkClient networkClient) {
        super(owner, "Kết nối & Quét tìm Master Server", true);
        this.agentConfig = agentConfig;
        this.networkClient = networkClient;

        setSize(540, 440);
        setLocationRelativeTo(owner);
        setResizable(false);

        Color navy = new Color(25, 45, 75);
        Color blue = new Color(45, 115, 220);
        Color lightGray = new Color(245, 247, 250);

        JPanel mainPanel = new JPanel(new BorderLayout(15, 15));
        mainPanel.setBackground(Color.WHITE);
        mainPanel.setBorder(new EmptyBorder(20, 20, 20, 20));

        // 1. Header
        JPanel headerPanel = new JPanel(new BorderLayout(0, 4));
        headerPanel.setBackground(Color.WHITE);

        JLabel titleLabel = new JLabel("Cấu hình & Dò tìm Master Node (UDP/TCP)");
        titleLabel.setFont(new Font("Segoe UI", Font.BOLD, 17));
        titleLabel.setForeground(navy);

        JLabel descLabel = new JLabel("<html>Bấm quét UDP Broadcast để tìm Master Node trong mạng LAN hoặc nhập IP/Tunnel thủ công.</html>");
        descLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        descLabel.setForeground(Color.GRAY);

        headerPanel.add(titleLabel, BorderLayout.NORTH);
        headerPanel.add(descLabel, BorderLayout.SOUTH);
        mainPanel.add(headerPanel, BorderLayout.NORTH);

        // 2. Center: Nút quét UDP + Bảng kết quả + Nhập tay
        JPanel centerPanel = new JPanel(new BorderLayout(8, 8));
        centerPanel.setBackground(Color.WHITE);

        JPanel scanActionPanel = new JPanel(new BorderLayout());
        scanActionPanel.setBackground(Color.WHITE);

        scanButton = new JButton("🔍 Quét LAN (UDP Port " + CloudConstants.LAN_DISCOVERY_PORT + ")");
        scanButton.setFont(new Font("Segoe UI", Font.BOLD, 13));
        scanButton.setForeground(Color.WHITE);
        scanButton.setBackground(blue);
        scanButton.setFocusPainted(false);
        scanButton.setCursor(new Cursor(Cursor.HAND_CURSOR));

        statusLabel = new JLabel("Sẵn sàng quét mạng LAN...");
        statusLabel.setFont(new Font("Segoe UI", Font.ITALIC, 12));
        statusLabel.setForeground(new Color(100, 110, 120));

        scanActionPanel.add(scanButton, BorderLayout.WEST);
        scanActionPanel.add(statusLabel, BorderLayout.EAST);
        centerPanel.add(scanActionPanel, BorderLayout.NORTH);

        // Bảng hiển thị Master tìm được
        String[] columnNames = {"Loại Node", "Địa chỉ IP", "Service Port", "Thời gian phản hồi"};
        tableModel = new DefaultTableModel(columnNames, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };

        serverTable = new JTable(tableModel);
        serverTable.setRowHeight(28);
        serverTable.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        serverTable.getTableHeader().setFont(new Font("Segoe UI", Font.BOLD, 12));
        serverTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        DefaultTableCellRenderer centerRenderer = new DefaultTableCellRenderer();
        centerRenderer.setHorizontalAlignment(JLabel.CENTER);
        for (int i = 0; i < columnNames.length; i++) {
            serverTable.getColumnModel().getColumn(i).setCellRenderer(centerRenderer);
        }

        JScrollPane scrollPane = new JScrollPane(serverTable);
        scrollPane.setPreferredSize(new Dimension(480, 140));
        centerPanel.add(scrollPane, BorderLayout.CENTER);

        // Form nhập tay (Tự nạp từ agent.properties nếu đã có)
        String initialHost = "127.0.0.1";
        String initialPort = String.valueOf(CloudConstants.DEFAULT_TCP_PORT);
        String savedEndpoint = agentConfig.getMasterEndpoint();
        if (savedEndpoint != null && savedEndpoint.contains(":")) {
            String[] parts = savedEndpoint.split(":");
            initialHost = parts[0];
            initialPort = parts[1];
        }

        JPanel manualPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 5));
        manualPanel.setBackground(lightGray);
        manualPanel.setBorder(BorderFactory.createTitledBorder("Hoặc nhập IP / Public Endpoint thủ công"));

        manualPanel.add(new JLabel("Host / IP:"));
        hostField = new JTextField(initialHost, 14);
        hostField.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        manualPanel.add(hostField);

        manualPanel.add(new JLabel("TCP Port:"));
        portField = new JTextField(initialPort, 6);
        portField.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        manualPanel.add(portField);

        centerPanel.add(manualPanel, BorderLayout.SOUTH);
        mainPanel.add(centerPanel, BorderLayout.CENTER);

        // 3. Bottom Buttons
        JPanel bottomPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        bottomPanel.setBackground(Color.WHITE);

        connectButton = new JButton("KIỂM TRA & LƯU KẾT NỐI");
        connectButton.setFont(new Font("Segoe UI", Font.BOLD, 13));
        connectButton.setForeground(Color.WHITE);
        connectButton.setBackground(new Color(40, 167, 69));
        connectButton.setFocusPainted(false);
        connectButton.setCursor(new Cursor(Cursor.HAND_CURSOR));

        JButton closeButton = new JButton("Đóng");
        closeButton.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        closeButton.addActionListener(e -> dispose());

        bottomPanel.add(closeButton);
        bottomPanel.add(connectButton);

        mainPanel.add(bottomPanel, BorderLayout.SOUTH);
        setContentPane(mainPanel);

        // Click dòng trên bảng -> điền IP và Port xuống dưới
        serverTable.getSelectionModel().addListSelectionListener(e -> {
            int row = serverTable.getSelectedRow();
            if (row >= 0) {
                hostField.setText(tableModel.getValueAt(row, 1).toString());
                portField.setText(tableModel.getValueAt(row, 2).toString());
            }
        });

        scanButton.addActionListener(e -> performRealUdpScan());
        connectButton.addActionListener(e -> verifyAndSaveEndpoint());
    }

    /**
     * Gọi thẳng hàm discoverMasterInLan() thật của AgentNetworkClient
     */
    private void performRealUdpScan() {
        scanButton.setEnabled(false);
        statusLabel.setText("Đang quét tất cả Master trong LAN...");
        tableModel.setRowCount(0);

        new SwingWorker<java.util.List<AgentNetworkClient.DiscoveredMaster>, Void>() {
            @Override
            protected java.util.List<AgentNetworkClient.DiscoveredMaster> doInBackground() {
                return networkClient.discoverAllMastersInLan(2000);
            }

            @Override
            protected void done() {
                scanButton.setEnabled(true);
                try {
                    java.util.List<AgentNetworkClient.DiscoveredMaster> masters = get();
                    if (!masters.isEmpty()) {
                        statusLabel.setText("Tìm thấy " + masters.size() + " Master Node!");
                        for (int i = 0; i < masters.size(); i++) {
                            AgentNetworkClient.DiscoveredMaster m = masters.get(i);
                            tableModel.addRow(new Object[]{
                                "MASTER #" + (i + 1),
                                m.host(),
                                m.port(),
                                m.pingMs() + " ms"
                            });
                        }
                        serverTable.setRowSelectionInterval(0, 0);
                    } else {
                        statusLabel.setText("Không thấy phản hồi UDP trong LAN.");
                        JOptionPane.showMessageDialog(ServerDiscoveryDialog.this,
                                "Không tìm thấy Master Node nào trong mạng LAN.\nVui lòng nhập IP và Port thủ công bên dưới.",
                                "Kết quả dò tìm", JOptionPane.INFORMATION_MESSAGE);
                    }
                } catch (Exception ex) {
                    statusLabel.setText("Lỗi quét UDP: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void verifyAndSaveEndpoint() {
        String host = hostField.getText().trim();
        String portStr = portField.getText().trim();

        if (host.isEmpty() || portStr.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Vui lòng nhập Host/IP và Port!", "Lỗi", JOptionPane.ERROR_MESSAGE);
            return;
        }

        int port;
        try {
            port = Integer.parseInt(portStr);
        } catch (NumberFormatException e) {
            JOptionPane.showMessageDialog(this, "Port phải là số nguyên hợp lệ!", "Lỗi", JOptionPane.ERROR_MESSAGE);
            return;
        }

        connectButton.setEnabled(false);
        connectButton.setText("Đang kiểm tra TCP...");

        new SwingWorker<Boolean, Void>() {
            private String error = null;

            @Override
            protected Boolean doInBackground() {
                try (Socket socket = new Socket()) {
                    socket.connect(new InetSocketAddress(host, port), 3000);
                    return true;
                } catch (Exception e) {
                    error = e.getMessage();
                    return false;
                }
            }

            @Override
            protected void done() {
                connectButton.setEnabled(true);
                connectButton.setText("KIỂM TRA & LƯU KẾT NỐI");
                try {
                    if (get()) {
                        String newEndpoint = host + ":" + port;
                        agentConfig.saveSettings(
                                agentConfig.getSyncDirectory(),
                                newEndpoint,
                                agentConfig.getAuthToken()
                        );
                        networkClient.setResolvedMaster(new HostPort(host, port));
                        connectedSuccessfully = true;
                        JOptionPane.showMessageDialog(ServerDiscoveryDialog.this,
                                "Kết nối thành công tới Master Node: " + newEndpoint,
                                "Thành công", JOptionPane.INFORMATION_MESSAGE);
                        dispose();
                    } else {
                        JOptionPane.showMessageDialog(ServerDiscoveryDialog.this,
                                "Không thể kết nối TCP tới " + host + ":" + port + "\nLỗi: " + error,
                                "Lỗi kết nối", JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception ex) {
                    ex.printStackTrace();
                }
            }
        }.execute();
    }

    public boolean isConnectedSuccessfully() {
        return connectedSuccessfully;
    }
}
