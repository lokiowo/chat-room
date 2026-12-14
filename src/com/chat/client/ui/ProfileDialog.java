package com.chat.client.ui;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * 个人资料：昵称、签名、头像。头像文件在这里只读取，上传交给调用方。
 */
public final class ProfileDialog extends JDialog {

    public record Result(String nickname, String signature,
                         byte[] avatarBytes, String avatarName, String avatarMime) {
    }

    private static final long MAX_AVATAR_BYTES = 10L * 1024 * 1024;

    private final JTextField nicknameField;
    private final JTextField signatureField = new JTextField();
    private final JLabel avatarLabel = new JLabel("未选择");

    private byte[] avatarBytes;
    private String avatarName;
    private String avatarMime;
    private Result result;

    private ProfileDialog(JFrame owner, String nickname) {
        super(owner, "我的资料", true);
        nicknameField = new JTextField(nickname);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        setLayout(new BorderLayout(0, 12));

        JPanel form = new JPanel(new GridLayout(3, 2, 8, 10));
        form.setBorder(BorderFactory.createEmptyBorder(18, 20, 4, 20));
        form.add(new JLabel("昵称"));
        form.add(nicknameField);
        form.add(new JLabel("签名"));
        form.add(signatureField);

        form.add(new JLabel("头像"));
        JPanel avatarRow = new JPanel(new BorderLayout(6, 0));
        JButton choose = new JButton("选择图片");
        choose.addActionListener(e -> chooseAvatar());
        avatarRow.add(choose, BorderLayout.WEST);
        avatarRow.add(avatarLabel, BorderLayout.CENTER);
        form.add(avatarRow);
        add(form, BorderLayout.CENTER);

        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        bottom.setBorder(BorderFactory.createEmptyBorder(0, 12, 14, 12));
        JButton cancel = new JButton("取消");
        cancel.addActionListener(e -> dispose());
        JButton save = new JButton("保存");
        save.addActionListener(e -> save());
        bottom.add(cancel);
        bottom.add(save);
        add(bottom, BorderLayout.SOUTH);

        setSize(380, 240);
        setResizable(false);
        setLocationRelativeTo(owner);
    }

    public static Result show(JFrame owner, String nickname) {
        ProfileDialog dialog = new ProfileDialog(owner, nickname);
        dialog.setVisible(true);
        return dialog.result;
    }

    private void chooseAvatar() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("选择头像");
        chooser.setFileFilter(new FileNameExtensionFilter(
                "图片 (png/jpg/gif/webp)", "png", "jpg", "jpeg", "gif", "webp"));
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (file.length() > MAX_AVATAR_BYTES) {
            JOptionPane.showMessageDialog(this, "头像不能超过 10MB", "头像", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String mime = mimeOf(file.getName());
        if (mime == null) {
            JOptionPane.showMessageDialog(this, "只支持 png/jpg/gif/webp", "头像", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            avatarBytes = Files.readAllBytes(file.toPath());
            avatarName = file.getName();
            avatarMime = mime;
            avatarLabel.setText(file.getName());
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "读取失败：" + e.getMessage(),
                    "头像", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void save() {
        String nickname = nicknameField.getText();
        if (nickname != null && !nickname.isBlank() && nickname.trim().length() > 32) {
            JOptionPane.showMessageDialog(this, "昵称不能超过 32 个字符", "资料", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String signature = signatureField.getText();
        if (signature != null && signature.length() > 128) {
            JOptionPane.showMessageDialog(this, "签名不能超过 128 字", "资料", JOptionPane.WARNING_MESSAGE);
            return;
        }
        result = new Result(nickname, signature, avatarBytes, avatarName, avatarMime);
        dispose();
    }

    private static String mimeOf(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return null;
    }
}
