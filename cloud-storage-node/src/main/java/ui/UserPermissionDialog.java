package ui;

import dto.auth.UserProfileResponse;
import model.AccountTier;
import model.UserRole;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

public class UserPermissionDialog extends JDialog {

    private boolean confirmed = false;
    private UserRole selectedRole;
    private AccountTier selectedTier;
    private long selectedQuotaBytes;

    public UserPermissionDialog(Frame owner, UserProfileResponse account) {
        super(owner, "Phân quyền & Hạn mức - " + account.username(), true);
        setSize(450, 290);
        setLocationRelativeTo(owner);
        setResizable(false);

        Color navy = new Color(25, 45, 75);
        Color blue = new Color(45, 115, 220);

        JPanel root = new JPanel(new BorderLayout(12, 12));
        root.setBackground(Color.WHITE);
        root.setBorder(new EmptyBorder(18, 20, 18, 20));

        JLabel title = new JLabel("Cập nhật tài khoản: " + account.username());
        title.setFont(new Font("Segoe UI", Font.BOLD, 16));
        title.setForeground(navy);
        root.add(title, BorderLayout.NORTH);

        JPanel form = new JPanel(new GridLayout(4, 2, 10, 10));
        form.setBackground(new Color(245, 247, 250));
        form.setBorder(new EmptyBorder(12, 12, 12, 12));

        JLabel emailVal = new JLabel(account.email());
        JComboBox<UserRole> roleBox = new JComboBox<>(UserRole.values());
        roleBox.setSelectedItem(account.role());

        JComboBox<AccountTier> tierBox = new JComboBox<>(AccountTier.values());
        tierBox.setSelectedItem(account.tier());

        long currentQuotaGb = Math.max(1, account.storageQuota() / (1024L * 1024L * 1024L));
        JSpinner quotaSpinner = new JSpinner(new SpinnerNumberModel((int) currentQuotaGb, 1, 10000, 5));

        tierBox.addActionListener(e -> {
            AccountTier chosen = (AccountTier) tierBox.getSelectedItem();
            if (chosen != null) {
                int defaultGb = (int) Math.max(1, chosen.getDefaultQuotaBytes() / (1024L * 1024L * 1024L));
                quotaSpinner.setValue(defaultGb);
            }
        });

        form.add(new JLabel("Email:"));
        form.add(emailVal);
        form.add(new JLabel("Vai trò hệ thống:"));
        form.add(roleBox);
        form.add(new JLabel("Gói tài khoản:"));
        form.add(tierBox);
        form.add(new JLabel("Hạn mức lưu trữ (GB):"));
        form.add(quotaSpinner);

        root.add(form, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setBackground(Color.WHITE);

        JButton cancelBtn = new JButton("Hủy");
        cancelBtn.addActionListener(e -> dispose());

        JButton saveBtn = new JButton("Lưu thay đổi");
        saveBtn.setFont(new Font("Segoe UI", Font.BOLD, 12));
        saveBtn.setForeground(Color.WHITE);
        saveBtn.setBackground(blue);
        saveBtn.setFocusPainted(false);
        saveBtn.addActionListener(e -> {
            selectedRole = (UserRole) roleBox.getSelectedItem();
            selectedTier = (AccountTier) tierBox.getSelectedItem();
            int gb = ((Number) quotaSpinner.getValue()).intValue();
            selectedQuotaBytes = gb * 1024L * 1024L * 1024L;
            confirmed = true;
            dispose();
        });

        buttons.add(cancelBtn);
        buttons.add(saveBtn);
        root.add(buttons, BorderLayout.SOUTH);

        setContentPane(root);
    }

    public boolean isConfirmed() { return confirmed; }
    public UserRole getSelectedRole() { return selectedRole; }
    public AccountTier getSelectedTier() { return selectedTier; }
    public long getSelectedQuotaBytes() { return selectedQuotaBytes; }
}
