package ui;

import config.AgentConfig;
import network.AgentNetworkClient;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.nio.file.Path;
import java.nio.file.Paths;

public class AgentConfigDialog extends JDialog {

    private final AgentConfig config;
    private final AgentNetworkClient networkClient;

    private JLabel serverEndpointLabel;
    private JTextField usernameField;
    private JPasswordField passwordField;
    private JTextField syncDirField;
    private JButton loginAndSaveButton;

    private boolean saved = false;

    public AgentConfigDialog(AgentConfig config, AgentNetworkClient networkClient) {
        super((Frame) null, "Private Cloud - Đăng nhập & Thiết lập Agent", true);
        this.config = config;
        this.networkClient = networkClient;

        setSize(490, 450);
        setLocationRelativeTo(null);
        setResizable(false);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);

        Color navy = new Color(25, 45, 75);
        Color blue = new Color(45, 115, 220);
        Color lightBg = new Color(245, 247, 250);

        JPanel rootPanel = new JPanel(new BorderLayout());
        rootPanel.setBackground(lightBg);

        // 1. Header
        JPanel headerPanel = new JPanel(new BorderLayout(12, 0));
        headerPanel.setBackground(navy);
        headerPanel.setBorder(new EmptyBorder(16, 20, 16, 20));

        JLabel iconLabel = new JLabel("☁️");
        iconLabel.setFont(new Font("Segoe UI Emoji", Font.PLAIN, 28));
        iconLabel.setForeground(Color.WHITE);
        
        JPanel titleBox = new JPanel();
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        titleBox.setOpaque(false);

        JLabel titleLabel = new JLabel("PRIVATE CLOUD AGENT");
        titleLabel.setFont(new Font("Segoe UI", Font.BOLD, 17));
        titleLabel.setForeground(Color.WHITE);

        JLabel subLabel = new JLabel("Thiết lập lần đầu cho máy: " + config.getDeviceName());
        subLabel.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        subLabel.setForeground(new Color(200, 215, 235));

        titleBox.add(titleLabel);
        titleBox.add(subLabel);

        headerPanel.add(iconLabel, BorderLayout.WEST);
        headerPanel.add(titleBox, BorderLayout.CENTER);
        rootPanel.add(headerPanel, BorderLayout.NORTH);

        // 2. Form nội dung chính
        JPanel formPanel = new JPanel(new GridBagLayout());
        formPanel.setBackground(Color.WHITE);
        formPanel.setBorder(new EmptyBorder(18, 22, 18, 22));

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.insets = new Insets(5, 0, 5, 0);
        gbc.weightx = 1.0;
        gbc.gridx = 0;

        // --- Bước 1: Chọn Master Server ---
        gbc.gridy = 0;
        JLabel serverTitle = new JLabel("1. Máy chủ lưu trữ (Master Node)");
        serverTitle.setFont(new Font("Segoe UI", Font.BOLD, 13));
        serverTitle.setForeground(navy);
        formPanel.add(serverTitle, gbc);

        gbc.gridy = 1;
        JPanel serverRow = new JPanel(new BorderLayout(8, 0));
        serverRow.setBackground(lightBg);
        serverRow.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(220, 225, 232), 1, true),
                new EmptyBorder(6, 10, 6, 8)
        ));

        String currentEndpoint = config.getMasterEndpoint().isEmpty() ? "Chưa chọn Server" : config.getMasterEndpoint();
        serverEndpointLabel = new JLabel("● " + currentEndpoint);
        serverEndpointLabel.setFont(new Font("Segoe UI", Font.BOLD, 12));
        serverEndpointLabel.setForeground(config.getMasterEndpoint().isEmpty() ? Color.GRAY : new Color(40, 167, 69));

        JButton discoverBtn = new JButton("🔍 Quét LAN / Đổi IP");
        discoverBtn.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        discoverBtn.setFocusPainted(false);
        discoverBtn.setCursor(new Cursor(Cursor.HAND_CURSOR));
        discoverBtn.addActionListener(e -> openServerDiscovery());

        serverRow.add(serverEndpointLabel, BorderLayout.CENTER);
        serverRow.add(discoverBtn, BorderLayout.EAST);
        formPanel.add(serverRow, gbc);

        // --- Bước 2: Đăng nhập lấy Token ---
        gbc.gridy = 2;
        gbc.insets = new Insets(12, 0, 4, 0);
        JLabel authTitle = new JLabel("2. Đăng nhập tài khoản Cloud");
        authTitle.setFont(new Font("Segoe UI", Font.BOLD, 13));
        authTitle.setForeground(navy);
        formPanel.add(authTitle, gbc);

        gbc.gridy = 3;
        gbc.insets = new Insets(4, 0, 4, 0);
        JPanel credPanel = new JPanel(new GridLayout(2, 2, 8, 8));
        credPanel.setBackground(Color.WHITE);

        credPanel.add(new JLabel("Tên đăng nhập:"));
        usernameField = new JTextField();
        usernameField.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        credPanel.add(usernameField);

        credPanel.add(new JLabel("Mật khẩu:"));
        passwordField = new JPasswordField();
        passwordField.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        credPanel.add(passwordField);

        formPanel.add(credPanel, gbc);

        // --- Bước 3: Thư mục đồng bộ ---
        gbc.gridy = 4;
        gbc.insets = new Insets(12, 0, 4, 0);
        JLabel folderTitle = new JLabel("3. Thư mục đồng bộ trên máy tính");
        folderTitle.setFont(new Font("Segoe UI", Font.BOLD, 13));
        folderTitle.setForeground(navy);
        formPanel.add(folderTitle, gbc);

        gbc.gridy = 5;
        gbc.insets = new Insets(4, 0, 4, 0);
        JPanel folderRow = new JPanel(new BorderLayout(6, 0));
        folderRow.setBackground(Color.WHITE);

        syncDirField = new JTextField(config.getSyncDirectory().toString());
        syncDirField.setFont(new Font("Segoe UI", Font.PLAIN, 12));
        syncDirField.setEditable(false);

        JButton browseBtn = new JButton("Chọn...");
        browseBtn.setFocusPainted(false);
        browseBtn.addActionListener(e -> chooseSyncFolder());

        folderRow.add(syncDirField, BorderLayout.CENTER);
        folderRow.add(browseBtn, BorderLayout.EAST);
        formPanel.add(folderRow, gbc);

        rootPanel.add(formPanel, BorderLayout.CENTER);

        // 3. Footer chứa nút hành động
        JPanel footerPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 10));
        footerPanel.setBackground(lightBg);
        footerPanel.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(225, 230, 238)));

        JButton cancelButton = new JButton("Đóng");
        cancelButton.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        cancelButton.addActionListener(e -> dispose());

        loginAndSaveButton = new JButton("Đăng nhập & Lưu thiết lập");
        loginAndSaveButton.setFont(new Font("Segoe UI", Font.BOLD, 13));
        loginAndSaveButton.setForeground(Color.WHITE);
        loginAndSaveButton.setBackground(blue);
        loginAndSaveButton.setFocusPainted(false);
        loginAndSaveButton.setBorder(new EmptyBorder(8, 16, 8, 16));
        loginAndSaveButton.setCursor(new Cursor(Cursor.HAND_CURSOR));
        loginAndSaveButton.addActionListener(e -> performLoginAndSave());

        footerPanel.add(cancelButton);
        footerPanel.add(loginAndSaveButton);
        rootPanel.add(footerPanel, BorderLayout.SOUTH);

        setContentPane(rootPanel);
        getRootPane().setDefaultButton(loginAndSaveButton);
    }

    private void openServerDiscovery() {
        // Truyền cả config và networkClient vào ServerDiscoveryDialog
        ServerDiscoveryDialog dialog = new ServerDiscoveryDialog(null, config, networkClient);
        dialog.setVisible(true);
        if (dialog.isConnectedSuccessfully()) {
            serverEndpointLabel.setText("● " + config.getMasterEndpoint());
            serverEndpointLabel.setForeground(new Color(40, 167, 69));
        }
    }

    private void chooseSyncFolder() {
        JFileChooser chooser = new JFileChooser(syncDirField.getText());
        chooser.setDialogTitle("Chọn thư mục đồng bộ Private Cloud");
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            syncDirField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void performLoginAndSave() {
        String endpoint = config.getMasterEndpoint();
        String username = usernameField.getText().trim();
        String password = new String(passwordField.getPassword());
        Path selectedDir = Paths.get(syncDirField.getText());

        if (endpoint == null || endpoint.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Vui lòng quét tìm hoặc nhập địa chỉ Master Server trước!",
                    "Thiếu cấu hình Server", JOptionPane.WARNING_MESSAGE);
            openServerDiscovery();
            return;
        }

        if (username.isEmpty() || password.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "Vui lòng nhập đầy đủ tên đăng nhập và mật khẩu!",
                    "Thiếu thông tin", JOptionPane.WARNING_MESSAGE);
            return;
        }

        loginAndSaveButton.setEnabled(false);
        loginAndSaveButton.setText("Đang đăng nhập...");

        new SwingWorker<String, Void>() {
            private String errorMessage = null;

            @Override
            protected String doInBackground() {
                try {
                    // Gọi hàm xác thực trong AgentNetworkClient để lấy Device Token
                    return networkClient.loginAndGetToken(
                            username,
                            password,
                            config.getDeviceId(),
                            config.getDeviceName()
                    );
                } catch (Exception ex) {
                    errorMessage = ex.getMessage();
                    return null;
                }
            }

            @Override
            protected void done() {
                loginAndSaveButton.setEnabled(true);
                loginAndSaveButton.setText("Đăng nhập & Lưu thiết lập");
                try {
                    String token = get();
                    if (token != null && !token.isEmpty()) {
// Lưu toàn bộ cấu hình (thư mục, IP Master, Token) và tạo thư mục sync
                        config.saveSettings(selectedDir, endpoint, token);
                        saved = true;
                        dispose();
                    } else {
                        JOptionPane.showMessageDialog(AgentConfigDialog.this,
                                "Đăng nhập thất bại: " + (errorMessage != null ? errorMessage : "Sai tài khoản hoặc mật khẩu"),
                                "Lỗi xác thực", JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception ex) {
                    ex.printStackTrace();
                }
            }
        }.execute();
    }

    public boolean isSaved() {
        return saved;
    }
}
